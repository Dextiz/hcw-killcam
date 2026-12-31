package se.sandr.killcam;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import lombok.RequiredArgsConstructor;
import net.runelite.api.events.ChatMessage;
import okhttp3.*;
import lombok.extern.slf4j.Slf4j;
import se.sandr.killcam.ReplayArchiveClient.TemporaryFailure;
import static se.sandr.killcam.ReplayNetwork.*;
import static se.sandr.killcam.ReplayCodec.*;
import static se.sandr.killcam.RealViewPacket.*;

@Slf4j
final class ReplayRelay implements AutoCloseable {
  private static final MediaType EVENTS = MediaType.parse("application/octet-stream");
  private static final String CURSOR = "HCW-Cursor", PVP = "HCW-PvP", PK = "HCW-PK";
  static final String RICH = "HCW-Rich", ITEMS = "HCW-Items", MAX_PAYLOAD = "HCW-Max-Payload";
  static final int SCENE_ROLLBACK = -400;
  static final String IMPACTS = "HCW-Impacts";
  private static final long TEMPORARY_ERROR_DELAY_MS = 5_000;
  private static final int MAX_UPLOADS = 8;
  private final OkHttpClient http, reads;
  private final HttpUrl endpoint;
  final ReplayArchiveClient archive;
  private static final int MAX_PACKETS = 64, MAX_BROADCASTS = 128;
  private final Deque<Event> events = new ArrayDeque<>();
  private int packets, pendingBytes;

  static final class Event {
    final byte[] data;
    final DeathBroadcast.Death death;
    final HcwNotice notice;
    final int messageTime;
    final long time = KillCamRuntime.now();
    final long receivedAt, archiveId;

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
      receivedAt = publishedAt <= 0 || publishedAt > now + 60000 ? now : publishedAt;
      this.data = data;
      this.death = death;
      this.messageTime = messageTime;
    }
  }

  synchronized void announce(DeathBroadcast.Death death, int messageTime) {
    if (closed) return;
    if (events.size() - packets >= MAX_BROADCASTS) {
      var oldest = events.iterator();
      while (oldest.hasNext()) if (oldest.next().data == null) {
        oldest.remove();
        break;
      }
    }
    events.addLast(new Event(null, death, messageTime));
  }

  synchronized Event nextEvent() {
    Event event = events.pollFirst();
    if (event != null && event.data != null) {
      packets--;
      pendingBytes -= event.data.length;
    }
    return event;
  }

  private void cancelPoll() {
    if (listening != null) listening.cancel();
    listening = null;
    retryAt = 0;
  }

  synchronized void resetSubscription() {
    archive.reset(sources);
    if (publisher != null) publisher.clear();
    cancelCheck();
    cancelPoll();
    capabilities = null;
    cursor = -1;
    events.clear();
    packets = pendingBytes = 0;
  }
  private int sources = ReplayDetails.HCW;
  private boolean notices;
  private HcwNoticePublisher publisher;

  synchronized void contributing(boolean eligible) {
    if (closed || eligible == (publisher != null)) return;
    if (publisher != null) publisher.clear();
    publisher = eligible ? new HcwNoticePublisher(http, endpoint) : null;
    cancelPoll();
  }

  synchronized void forwardAnnouncement(ChatMessage event) {
    if (!closed && !notices && publisher != null) publisher.offer(event, System.currentTimeMillis());
  }

  synchronized void notices(boolean enabled) {
    if (enabled == notices) return;
    notices = enabled;
    if (!enabled) events.removeIf(event -> event.notice != null);
    cancelPoll();
  }

  synchronized void sources(int mask) {
    if (mask == sources) return;
    sources = mask;
    resetSubscription();
  }

  private final boolean loopback;
  private final String session = UUID.randomUUID().toString();
  private Call listening, sending, checking;
  private long cursor = -1, retryAt, retryDelay = 1500;
  private boolean closed, reportedFailure, connected;
  private volatile Capabilities capabilities;
  volatile String removed;
  private final Deque<Upload> uploads = new ArrayDeque<>();

  static final class Capabilities {
    final boolean pk, details, precision, playerBars, realView, scene, impacts;
    final int limit;

    private static boolean advertised(Response response, String header) {
      return "1".equals(response.header(header));
    }

    Capabilities(Response response) {
      pk = advertised(response, PK);
      details = advertised(response, RICH) && advertised(response, ITEMS)
          && ReplayNames.WEEK.equals(response.header(ReplayNames.HEADER)) && "7".equals(response.header(ReplayDetails.HEADER));
      precision = details && advertised(response, ReplayPrecision.HEADER);
      playerBars = precision && advertised(response, ReplayPrecision.BARS_HEADER);
      limit = details && Integer.toString(ReplayCodec.LIMIT).equals(response.header(BATTLE_HEADER))
          ? ReplayCodec.LIMIT : Integer.toString(STANDARD_LIMIT).equals(response.header(MAX_PAYLOAD))
          ? STANDARD_LIMIT : LEGACY_RELAY_LIMIT;
      realView = playerBars && limit == ReplayCodec.LIMIT && advertised(response, HEADER);
      scene = realView && pk && advertised(response, SCENE_HEADER);
      impacts = scene && advertised(response, IMPACTS);
    }

    int wireLimit() { return scene ? MAX_PACKET : limit; }

    // The relay produces the variants required by older viewers.
    boolean uploads() { return playerBars && pk && limit == ReplayCodec.LIMIT; }

    boolean accepts(byte[] packet) {
      return uploads() && packet.length <= wireLimit() && (!expanded(packet) || scene)
          && (!hasCamera(packet) || realView);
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
    this.http = direct(http)
        .readTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false).build();
    this.endpoint = endpoint;
    reads = this.http.newBuilder().retryOnConnectionFailure(true).build();
    archive = new ReplayArchiveClient(reads, endpoint);
    loopback = "127.0.0.1".equals(endpoint.host());
  }

  private static final Headers ACCEPTED = Headers.of(
      "Cache-Control", "no-store",
      ReplayPrecision.HEADER, "1",
      ReplayPrecision.BARS_HEADER, "1",
      HEADER, "1",
      SCENE_HEADER, "1",
      IMPACTS, "1",
      RICH, "1",
      ITEMS, "1",
      ReplayNames.HEADER, ReplayNames.WEEK,
      MAX_PAYLOAD, Integer.toString(STANDARD_LIMIT),
      BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));

  static Request.Builder request(HttpUrl url, int mask) {
    var request = new Request.Builder().url(url).headers(ACCEPTED)
        .header(ReplayDetails.HEADER, Integer.toString(mask));
    if ("127.0.0.1".equals(url.host())) request.header("Connection", "close");
    return request;
  }

  Capabilities capabilities() { return capabilities; }

  private Request.Builder subscription(String id, long after) {
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", id)
        .addQueryParameter("after", Long.toString(after)).build();
    return request(url, sources).header(PVP, "1").header(PK, "1");
  }

  synchronized void poll(long now) {
    if (!closed && publisher != null) publisher.tick(System.currentTimeMillis());
    if (closed || listening != null || packets >= MAX_PACKETS || pendingBytes >= MAX_PACKETS * ReplayCodec.LIMIT
        || now < retryAt
        || sources == 0 && !notices && publisher == null && capabilities != null) return;
    var reader = subscription(session, cursor);
    if (notices) reader.header(HcwNotice.HEADER, "1");
    else if (publisher != null) reader.header(HcwNotice.HEADER, HcwNotice.OFFER);
    Call call = listening = reads.newCall(reader.build());
    response(call, value -> {
      receive(call, value);
      return null;
    }, TemporaryFailure::new).whenComplete((unused, failure) -> {
      if (failure != null) failed(call, failure);
    });
  }

  private void receive(Call call, Response value) throws IOException {
    if (!endpoint.equals(value.request().url().newBuilder().query(null).build()))
      throw new IOException("Unexpected relay redirect");
    int status = value.code();
    if (temporary(status)) throw new TemporaryFailure(value);
    String header = value.header(CURSOR);
    if (header == null || !value.isSuccessful()) throw new IOException("Unexpected relay response: HTTP " + status
        + (header == null ? " lacks the replay cursor" : ""));
    long next = Long.parseLong(header);
    if (next < 0) throw new IOException("Invalid relay cursor");
    boolean announcement = HcwNotice.TYPE.equalsIgnoreCase(value.header("Content-Type"));
    var caps = new Capabilities(value);
    byte[] bytes = null;
    if (status == 200) {
      ResponseBody body = value.body();
      if (body == null) throw new IOException("Missing replay response body");
      int limit = announcement ? HcwNotice.LIMIT : caps.wireLimit();
      bytes = read(body, limit);
      if (!announcement && (bytes.length == 0 || bytes.length > limit
          || (expanded(bytes) ? !caps.scene : bytes.length > caps.limit)))
        throw new IOException("Invalid relay payload");
    } else if (status != 204) throw new IOException("Unexpected replay response");
    synchronized (this) {
      if (!active(call)) return;
      removed = value.header("HCW-Removed");
      if (announcement && bytes != null) {
        HcwNotice notice = HcwNotice.read(bytes, System.currentTimeMillis(), 45);
        if (notices && notice != null && events.size() - packets < MAX_BROADCASTS)
          events.addLast(new Event(null, null, notice.timestamp, 0, notice.timestamp * 1000L, notice));
      } else {
        capabilities = caps;
        if (!notices && publisher != null) publisher.assignment(value.header(HcwNotice.HEADER), System.currentTimeMillis());
        String published = value.header("HCW-Published");
        long at = published == null ? 0 : Long.parseLong(published);
        if (bytes != null) {
          events.addLast(new Event(bytes, null, 0, next, at));
          packets++;
          pendingBytes += bytes.length;
        }
      }
      if (loopback && !connected) log.debug("HCW local relay subscription acknowledged");
      listening = null;
      connected = true;
      reportedFailure = false;
      cursor = next;
      retryDelay = 1500;
      retryAt = KillCamRuntime.now() + 50;
    }
  }

  private boolean active(Call call) { return !closed && listening == call; }

  private synchronized void failed(Call call, Throwable failure) {
    if (!active(call)) return;
    if (loopback && !reportedFailure) {
      log.debug("HCW local relay subscription failed: {}",
          failure instanceof NumberFormatException ? "Invalid replay cursor" : failure.getMessage());
      reportedFailure = true;
    }
    listening = null;
    connected = false;
    long next = KillCamRuntime.now() + ThreadLocalRandom.current().nextLong(500);
    if (failure instanceof TemporaryFailure) {
      retryAt = next + Math.max(TEMPORARY_ERROR_DELAY_MS, ((TemporaryFailure) failure).minimumDelay);
    } else {
      retryAt = next + retryDelay;
      retryDelay = Math.min(60_000, retryDelay * 2);
    }
  }

  synchronized void cancelUploads() {
    uploads.clear();
    cancelCheck();
    if (sending != null) sending.cancel();
    sending = null;
  }

  synchronized boolean cancelQueued(IntConsumer receipt) {
    return uploads.removeIf(upload -> upload.result == receipt);
  }

  synchronized boolean publish(byte[] bytes, int totalLevel, UUID id, IntConsumer result) {
    if (closed || uploads.size() >= MAX_UPLOADS || capabilities == null || !capabilities.accepts(bytes)) return false;
    uploads.addLast(new Upload(bytes, totalLevel, id, result));
    sendNext();
    return true;
  }

  private void sendNext() {
    while (sending == null && !uploads.isEmpty()) {
      Upload upload = uploads.removeFirst();
      if (capabilities == null || !capabilities.accepts(upload.bytes))
        upload.result.accept(0);
      else dispatch(upload);
    }
  }

  private void dispatch(Upload upload) {
    var url = endpoint.newBuilder().addQueryParameter("session", session).build();
    Request.Builder request = request(url, 7).header(ReplayArchiveClient.HEADER, "1")
        .header("HCW-Upload-Id", upload.id.toString());
    if (upload.totalLevel > 0) request.header("HCW-Total-Level", Integer.toString(upload.totalLevel));
    sending = http.newCall(request.post(RequestBody.create(EVENTS, upload.bytes)).build());
    Call call = sending;
    response(call, value -> {
      if (!url.equals(value.request().url())) return 0;
      if (value.code() == 400 && expanded(upload.bytes)
          && (value.header(SCENE_HEADER) == null || value.header(IMPACTS) == null)
          && "1".equals(value.header(HEADER))
          && "invalid_replay".equals(value.header("X-HCW-Upload-Result", "invalid_replay"))) return SCENE_ROLLBACK;
      return value.code();
    })
        .whenComplete((status, failure) -> sent(call, failure == null ? status : 0, upload));
  }

  private synchronized void sent(Call call, int status, Upload upload) {
    if (!closed && sending == call) {
      sending = null;
      if (status == 0 && upload.bytes.length > ReplayCodec.LIMIT && expanded(upload.bytes))
        checkSceneSupport();
      sendNext();
      upload.result.accept(status);
    }
  }

  // An older server can close a large POST before its 413 arrives. Keep the existing feed and cursor.
  private void checkSceneSupport() {
    Capabilities prior = capabilities;
    if (checking != null || prior == null || !prior.scene) return;
    var query = subscription(UUID.randomUUID().toString(), -1).build();
    var call = reads.newCall(query);
    call.timeout().timeout(3, TimeUnit.SECONDS);
    checking = call;
    response(call, response -> {
      if (response.code() != 204 || !query.url().equals(response.request().url())
          || Long.parseLong(response.header(CURSOR, "-1")) < 0) return null;
      return new Capabilities(response);
    }).whenComplete((offer, failure) -> {
      synchronized (ReplayRelay.this) {
        if (checking != call) return;
        checking = null;
        if (!closed && capabilities == prior && offer != null && offer.realView && offer.pk) capabilities = offer;
      }
    });
  }

  private void cancelCheck() {
    if (checking != null) checking.cancel();
    checking = null;
  }

  @Override public synchronized void close() {
    closed = true;
    connected = false;
    cancelUploads();
    archive.close();
    resetSubscription();
  }
}
