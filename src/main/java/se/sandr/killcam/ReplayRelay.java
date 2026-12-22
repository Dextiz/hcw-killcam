package se.sandr.killcam;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import lombok.RequiredArgsConstructor;
import net.runelite.api.events.ChatMessage;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Publishes one compact record and long-polls for new records from other players. */
final class ReplayRelay implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayRelay.class);
  private static final MediaType EVENTS = MediaType.parse("application/octet-stream");
  private static final String CURSOR = "HCW-Cursor";
  private static final String PVP = "HCW-PvP";
  private static final String PK = "HCW-PK";
  static final String RICH = "HCW-Rich";
  static final String ITEMS = "HCW-Items";
  static final String MAX_PAYLOAD = "HCW-Max-Payload";
  private static final long TEMPORARY_ERROR_DELAY_MS = 5_000;
  private static final int MAX_UPLOADS = 8;
  private final OkHttpClient http, reads;
  private final HttpUrl endpoint;
  final ReplayArchiveClient archive;
  // Keep the original arrival order and times while decoding is paused.
  private static final int MAX_PACKETS = 64;
  private static final int MAX_BROADCASTS = 128;
  private final Deque<Event> events = new ArrayDeque<>();
  private int packets;

  static final class Event {
    final byte[] data;
    final DeathBroadcast.Death death;
    final HcwNotice notice;
    final int messageTime;
    final long time = KillCamRuntime.now();
    final long receivedAt, archiveId;
    final boolean estimated;

    Event(byte[] data, DeathBroadcast.Death death, int messageTime) {
      this(data, death, messageTime, 0, 0);
    }

    Event(byte[] data, DeathBroadcast.Death death, int messageTime, long archiveId, long publishedAt) {
      this(data, death, messageTime, archiveId, publishedAt, null);
    }

    Event(byte[] data, DeathBroadcast.Death death, int messageTime, long archiveId, long publishedAt, HcwNotice notice) {
      this.notice = notice;
      this.archiveId = archiveId;
      long now = System.currentTimeMillis();
      estimated = publishedAt <= 0 || publishedAt > now + 60000;
      this.receivedAt = estimated ? now : publishedAt;
      this.data = data;
      this.death = death;
      this.messageTime = messageTime;
    }
  }

  synchronized void announce(DeathBroadcast.Death death, int messageTime) {
    if (closed) return;
    if (events.size() - packets >= MAX_BROADCASTS) {
      var oldest = events.iterator();
      while (oldest.hasNext()) {
        if (oldest.next().data == null) {
          oldest.remove();
          break;
        }
      }
    }
    events.addLast(new Event(null, death, messageTime));
  }

  synchronized Event nextEvent() {
    Event event = events.pollFirst();
    if (event != null && event.data != null) packets--;
    return event;
  }

  private void cancelPoll() {
    if (listening != null) listening.cancel();
    listening = null;
    retryAt = 0;
  }

  synchronized void resetSubscription() {
    if (publisher != null) publisher.clear();
    cancelPoll();
    capabilities = null;
    cursor = -1;
    events.clear();
    packets = 0;
  }
  private int sources = ReplayDetails.HCW;
  private boolean notices;
  private HcwNoticePublisher publisher;

  synchronized void contributing(boolean eligible) {
    if (closed || eligible == (publisher != null)) return;
    if (publisher != null) publisher.clear();
    publisher = eligible ? new HcwNoticePublisher(http, endpoint) : null;
    // Keep the replay cursor, but invalidate any late response for the old world or mode.
    cancelPoll();
  }

  synchronized void forwardAnnouncement(ChatMessage event) {
    if (!closed && !notices && publisher != null) publisher.offer(event, System.currentTimeMillis());
  }

  synchronized void notices(boolean enabled) {
    if (enabled == notices) return;
    notices = enabled;
    if (!enabled) events.removeIf(event -> event.notice != null);
    // Keep the replay cursor and queued packets while renegotiating this one header.
    cancelPoll();
  }

  synchronized void sources(int mask) {
    if (mask == sources) return;
    sources = archive.sources = mask;
    resetSubscription();
  }

  private final boolean loopback;
  private final String session = UUID.randomUUID().toString();
  private Call listening;
  private Call sending;
  private long cursor = -1, retryAt;
  private long retryDelay = 1500;
  private boolean closed;
  private boolean reportedFailure;
  private boolean connected;
  private volatile Capabilities capabilities;
  private final Deque<Upload> uploads = new ArrayDeque<>();

  static final class Capabilities {
    final boolean pk, pvp, rich, items, names, details, precision, playerBars;
    final int limit;

    Capabilities(Response response) {
      pk = "1".equals(response.header(PK));
      pvp = pk || "1".equals(response.header(PVP));
      rich = "1".equals(response.header(RICH));
      items = rich && "1".equals(response.header(ITEMS));
      names = items && ReplayNames.WEEK.equals(response.header(ReplayNames.HEADER));
      details = names && "7".equals(response.header(ReplayDetails.HEADER));
      precision = details && "1".equals(response.header(ReplayPrecision.HEADER));
      playerBars = precision && "1".equals(response.header(ReplayPrecision.BARS_HEADER));
      limit = details && Integer.toString(ReplayCodec.LIMIT).equals(response.header(ReplayCodec.BATTLE_HEADER))
          ? ReplayCodec.LIMIT : Integer.toString(ReplayCodec.STANDARD_LIMIT).equals(response.header(MAX_PAYLOAD))
          ? ReplayCodec.STANDARD_LIMIT : ReplayCodec.LEGACY_RELAY_LIMIT;
    }
  }

  @RequiredArgsConstructor
  private static final class Upload {
    final byte[] bytes;
    final int totalLevel;
    final UUID id;
    final IntConsumer result;
  }

  ReplayRelay(OkHttpClient http, HttpUrl endpoint) {
    this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .readTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false).build();
    this.endpoint = endpoint;
    // Allow OkHttp to replace a stale pooled connection only for idempotent reads.
    reads = this.http.newBuilder().retryOnConnectionFailure(true).build();
    archive = new ReplayArchiveClient(reads, endpoint);
    loopback = "127.0.0.1".equals(endpoint.host());
  }

  static Request.Builder request(HttpUrl url, int mask) {
    Request.Builder request = new Request.Builder().url(url).header("Cache-Control", "no-store")
        .header(ReplayPrecision.HEADER, "1").header(ReplayDetails.HEADER, Integer.toString(mask))
        .header(ReplayPrecision.BARS_HEADER, "1")
        .header(RICH, "1").header(ITEMS, "1").header(ReplayNames.HEADER, ReplayNames.WEEK)
        .header(MAX_PAYLOAD, Integer.toString(ReplayCodec.STANDARD_LIMIT))
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
    // The local JDK relay can close a socket after replying, before OkHttp detects it in its pool.
    if ("127.0.0.1".equals(url.host())) request.header("Connection", "close");
    return request;
  }

  Capabilities capabilities() { return capabilities; }

  int payloadLimit() {
    Capabilities known = capabilities;
    return known == null ? ReplayCodec.LEGACY_RELAY_LIMIT : known.limit;
  }

  synchronized void poll(long now) {
    if (!closed && publisher != null) publisher.tick(System.currentTimeMillis());
    if (closed || listening != null || packets >= MAX_PACKETS || now < retryAt
        || sources == 0 && !notices && publisher == null && capabilities != null) return;
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session)
        .addQueryParameter("after", Long.toString(cursor)).build();
    Request.Builder reader = request(url, sources).header(PVP, "1").header(PK, "1");
    if (notices) reader.header(HcwNotice.HEADER, "1");
    else if (publisher != null) reader.header(HcwNotice.HEADER, HcwNotice.OFFER);
    listening = reads.newCall(reader.build());
    listening.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException e) {
        reportFailure(call, e.getClass().getSimpleName() + ": " + e.getMessage());
        complete(call, -1, null, true);
      }

      @Override public void onResponse(Call call, Response response) {
        try (Response value = response) {
          if (!endpoint.equals(value.request().url().newBuilder().query(null).build()))
            throw new IOException("Unexpected relay redirect");
          int status = value.code();
          if (status == 408 || status == 429 || (status >= 500 && status < 600)) {
            reportFailure(call, "HTTP " + status);
            complete(call, -1, null, true);
            return;
          }
          String header = value.header(CURSOR);
          if (header == null || !value.isSuccessful()) {
            throw new IOException("Unexpected relay response: HTTP " + status
                + (header == null ? " lacks the replay cursor" : ""));
          }
          long next = Long.parseLong(header);
          if (next < 0) throw new IOException("Invalid relay cursor");
          ResponseBody body = value.body();
          byte[] bytes = null;
          boolean announcement = HcwNotice.TYPE.equalsIgnoreCase(value.header("Content-Type"));
          if (status == 200) {
            if (body == null) throw new IOException("Missing replay response body");
            int limit = announcement ? HcwNotice.LIMIT : new Capabilities(value).limit;
            bytes = body.byteStream().readNBytes(limit + 1);
            if (announcement) {
              HcwNotice notice = HcwNotice.read(bytes, System.currentTimeMillis(), 45);
              synchronized (ReplayRelay.this) {
                if (!closed && listening == call && notices && notice != null && events.size() - packets < MAX_BROADCASTS)
                  events.addLast(new Event(null, null, notice.timestamp, 0, notice.timestamp * 1000L, notice));
                complete(call, next, null, false);
              }
              return;
            }
            if (bytes.length == 0 || bytes.length > limit) throw new IOException("Invalid relay payload");
          } else if (status != 204) {
            throw new IOException("Unexpected replay response");
          }
          synchronized (ReplayRelay.this) {
            if (!closed && listening == call) {
              capabilities = new Capabilities(value);
              if (!notices && publisher != null)
                publisher.assignment(value.header(HcwNotice.HEADER), System.currentTimeMillis());
            }
            String published = value.header("HCW-Published");
            complete(call, next, bytes, false, published == null ? 0 : Long.parseLong(published));
          }
        } catch (IOException | NumberFormatException e) {
          reportFailure(call, e instanceof NumberFormatException ? "Invalid replay cursor" : e.getMessage());
          complete(call, -1, null, false);
        }
      }
    });
  }

  private synchronized void reportFailure(Call call, String reason) {
    if (loopback && !closed && listening == call && !reportedFailure) {
      LOG.debug("HCW local relay subscription failed: {}", reason);
      reportedFailure = true;
    }
  }

  private void complete(Call call, long next, byte[] bytes, boolean temporaryFailure) {
    complete(call, next, bytes, temporaryFailure, 0);
  }

  private synchronized void complete(Call call, long next, byte[] bytes, boolean temporaryFailure, long publishedAt) {
    if (closed || listening != call) return;
    listening = null;
    if (loopback && !connected && next >= 0) LOG.debug("HCW local relay subscription acknowledged");
    connected = next >= 0;
    if (connected) {
      reportedFailure = false;
      if (bytes != null) {
        events.addLast(new Event(bytes, null, 0, next, publishedAt));
        packets++;
      }
      cursor = next;
      retryDelay = 1500;
      retryAt = KillCamRuntime.now() + 50;
    } else if (temporaryFailure) {
      retryAt = KillCamRuntime.now() + TEMPORARY_ERROR_DELAY_MS;
    } else {
      retryAt = KillCamRuntime.now() + retryDelay + ThreadLocalRandom.current().nextLong(500);
      retryDelay = Math.min(60_000, retryDelay * 2);
    }
  }

  synchronized void cancelUploads() {
    uploads.clear();
    if (sending != null) sending.cancel();
    sending = null;
  }

  synchronized boolean publish(byte[] bytes, int totalLevel, UUID id, IntConsumer result) {
    if (closed || uploads.size() >= MAX_UPLOADS || bytes.length > ReplayCodec.LIMIT) return false;
    uploads.addLast(new Upload(bytes, totalLevel, id, result));
    sendNext();
    return true;
  }

  private void sendNext() {
    if (sending != null || uploads.isEmpty()) return;
    Upload upload = uploads.removeFirst();
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session).build();
    Request.Builder request = request(url, 7).header(ReplayArchiveClient.HEADER, "1")
        .header("HCW-Upload-Id", upload.id.toString());
    if (upload.totalLevel > 0) request.header("HCW-Total-Level", Integer.toString(upload.totalLevel));
    sending = http.newCall(request.post(RequestBody.create(EVENTS, upload.bytes)).build());
    sending.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException e) {
        sent(call, 0, upload.result);
      }

      @Override public void onResponse(Call call, Response response) {
        try (Response value = response) {
          sent(call, url.equals(value.request().url()) ? value.code() : 0, upload.result);
        }
      }
    });
  }

  private synchronized void sent(Call call, int status, IntConsumer result) {
    if (!closed && sending == call) {
      sending = null;
      sendNext();
      result.accept(status);
    }
  }

  @Override public synchronized void close() {
    closed = true;
    connected = false;
    cancelUploads();
    archive.close();
    resetSubscription();
  }
}
