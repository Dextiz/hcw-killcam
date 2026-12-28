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

final class ReplayRelay implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayRelay.class);
  private static final MediaType EVENTS = MediaType.parse("application/octet-stream");
  private static final String CURSOR = "HCW-Cursor";
  private static final String PVP = "HCW-PvP";
  private static final String PK = "HCW-PK";
  static final String RICH = "HCW-Rich";
  static final String ITEMS = "HCW-Items";
  static final String MAX_PAYLOAD = "HCW-Max-Payload";
  static final int SCENE_ROLLBACK = -400;
  private static final long TEMPORARY_ERROR_DELAY_MS = 5_000;
  private static final int MAX_UPLOADS = 8;
  private final OkHttpClient http, reads;
  private final HttpUrl endpoint;
  final ReplayArchiveClient archive;
  private static final int MAX_PACKETS = 64;
  private static final int MAX_BROADCASTS = 128;
  private final Deque<Event> events = new ArrayDeque<>();
  private int packets, pendingBytes;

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
    subscriptionStarted = true;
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
    sources = archive.sources = mask;
    resetSubscription();
  }

  private final boolean loopback;
  private final String session = UUID.randomUUID().toString();
  private Call listening;
  private Call sending;
  private Call checking;
  private long cursor = -1, retryAt;
  private long retryDelay = 1500;
  private boolean closed;
  private boolean reportedFailure;
  private boolean connected;
  private boolean subscriptionStarted;
  private volatile Capabilities capabilities;
  private final Deque<Upload> uploads = new ArrayDeque<>();

  static final class Capabilities {
    final boolean pk, pvp, rich, items, names, details, precision, playerBars, realView, scene;
    final int limit;
    private final HttpUrl standaloneEndpoint;

    Capabilities(Response response) {
      this(response, response.isSuccessful() && response.header(CURSOR) != null
          ? response.request().url().newBuilder().query(null).build() : null);
    }

    private Capabilities(Response response, HttpUrl standaloneEndpoint) {
      this.standaloneEndpoint = standaloneEndpoint;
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
      realView = playerBars && limit == ReplayCodec.LIMIT && "1".equals(response.header(RealViewPacket.HEADER));
      scene = realView && pk && "1".equals(response.header(RealViewPacket.SCENE_HEADER));
    }

    int wireLimit() { return scene ? RealViewPacket.MAX_PACKET : limit; }

    boolean stillSupported(Capabilities current, int length) {
      return current != null && length <= current.wireLimit() && (limit != ReplayCodec.LIMIT || current.limit == limit)
          && (!scene || current.scene)
          && (!pk || current.pk) && (!pvp || current.pvp) && (!rich || current.rich)
          && (!items || current.items) && (!names || current.names) && (!details || current.details)
          && (!precision || current.precision) && (!playerBars || current.playerBars) && (!realView || current.realView);
    }
  }

  @RequiredArgsConstructor
  private static final class Upload {
    final byte[] bytes;
    final int totalLevel;
    final UUID id;
    final Capabilities negotiated;
    final IntConsumer result;
  }

  ReplayRelay(OkHttpClient http, HttpUrl endpoint) {
    this.http = ReplayNetwork.direct(http)
        .readTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false).build();
    this.endpoint = endpoint;
    reads = this.http.newBuilder().retryOnConnectionFailure(true).build();
    archive = new ReplayArchiveClient(reads, endpoint);
    loopback = "127.0.0.1".equals(endpoint.host());
  }

  static Request.Builder request(HttpUrl url, int mask) {
    Request.Builder request = new Request.Builder().url(url).header("Cache-Control", "no-store")
        .header(ReplayPrecision.HEADER, "1").header(ReplayDetails.HEADER, Integer.toString(mask))
        .header(ReplayPrecision.BARS_HEADER, "1").header(RealViewPacket.HEADER, "1")
        .header(RealViewPacket.SCENE_HEADER, "1")
        .header(RICH, "1").header(ITEMS, "1").header(ReplayNames.HEADER, ReplayNames.WEEK)
        .header(MAX_PAYLOAD, Integer.toString(ReplayCodec.STANDARD_LIMIT))
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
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
    if (closed || listening != null || packets >= MAX_PACKETS || pendingBytes >= MAX_PACKETS * ReplayCodec.LIMIT
        || now < retryAt
        || sources == 0 && !notices && publisher == null && capabilities != null) return;
    subscriptionStarted = true;
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session)
        .addQueryParameter("after", Long.toString(cursor)).build();
    Request.Builder reader = request(url, sources).header(PVP, "1").header(PK, "1");
    if (notices) reader.header(HcwNotice.HEADER, "1");
    else if (publisher != null) reader.header(HcwNotice.HEADER, HcwNotice.OFFER);
    Call call = listening = reads.newCall(reader.build());
    ReplayNetwork.response(call, value -> {
      receive(call, value);
      return null;
    }, Temporary::new).whenComplete((unused, failure) -> {
      if (failure != null) failed(call, failure);
    });
  }

  private static final class Temporary extends IOException {
    final int minimumDelay;
    Temporary(IOException cause) {
      super(cause);
      minimumDelay = 0;
    }
    Temporary(Response response) {
      super("HTTP " + response.code());
      minimumDelay = ReplayNetwork.retryAfterMillis(response);
    }
  }

  private void receive(Call call, Response value) throws IOException {
    if (!endpoint.equals(value.request().url().newBuilder().query(null).build()))
      throw new IOException("Unexpected relay redirect");
    int status = value.code();
    if (ReplayNetwork.temporary(status)) throw new Temporary(value);
    String header = value.header(CURSOR);
    if (header == null || !value.isSuccessful()) throw new IOException("Unexpected relay response: HTTP " + status
        + (header == null ? " lacks the replay cursor" : ""));
    long next = Long.parseLong(header);
    if (next < 0) throw new IOException("Invalid relay cursor");
    boolean announcement = HcwNotice.TYPE.equalsIgnoreCase(value.header("Content-Type"));
    Capabilities caps = new Capabilities(value, null);
    byte[] bytes = null;
    if (status == 200) {
      ResponseBody body = value.body();
      if (body == null) throw new IOException("Missing replay response body");
      int limit = announcement ? HcwNotice.LIMIT : caps.wireLimit();
      bytes = body.byteStream().readNBytes(limit + 1);
      if (!announcement && (bytes.length == 0 || bytes.length > limit
          || (RealViewPacket.expanded(bytes) ? !caps.scene : bytes.length > caps.limit)))
        throw new IOException("Invalid relay payload");
    } else if (status != 204) throw new IOException("Unexpected replay response");
    synchronized (this) {
      if (!active(call)) return;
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
      if (loopback && !connected) LOG.debug("HCW local relay subscription acknowledged");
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
      LOG.debug("HCW local relay subscription failed: {}",
          failure instanceof NumberFormatException ? "Invalid replay cursor" : failure.getMessage());
      reportedFailure = true;
    }
    listening = null;
    connected = false;
    long next = KillCamRuntime.now() + ThreadLocalRandom.current().nextLong(500);
    if (failure instanceof Temporary) {
      retryAt = next + Math.max(TEMPORARY_ERROR_DELAY_MS, ((Temporary) failure).minimumDelay);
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
    return publish(bytes, totalLevel, id, capabilities, result);
  }

  synchronized boolean publish(byte[] bytes, int totalLevel, UUID id, Capabilities negotiated, IntConsumer result) {
    if (closed || uploads.size() >= MAX_UPLOADS
        || (RealViewPacket.expanded(bytes)
            ? negotiated == null || !negotiated.scene || bytes.length > RealViewPacket.MAX_PACKET
            : bytes.length > (negotiated == null ? ReplayCodec.LEGACY_RELAY_LIMIT : negotiated.limit))) return false;
    uploads.addLast(new Upload(bytes, totalLevel, id, negotiated, result));
    sendNext();
    return true;
  }

  private void sendNext() {
    while (sending == null && !uploads.isEmpty()) {
      Upload upload = uploads.removeFirst();
      Capabilities latest = capabilities;
      if (!subscriptionStarted && upload.negotiated != null && endpoint.equals(upload.negotiated.standaloneEndpoint))
        latest = upload.negotiated;
      if (upload.negotiated != null && !upload.negotiated.stillSupported(latest, upload.bytes.length))
        upload.result.accept(0);
      else dispatch(upload);
    }
  }

  private void dispatch(Upload upload) {
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session).build();
    Request.Builder request = request(url, 7).header(ReplayArchiveClient.HEADER, "1")
        .header("HCW-Upload-Id", upload.id.toString());
    if (upload.totalLevel > 0) request.header("HCW-Total-Level", Integer.toString(upload.totalLevel));
    sending = http.newCall(request.post(RequestBody.create(EVENTS, upload.bytes)).build());
    Call call = sending;
    ReplayNetwork.response(call, value -> {
      if (!url.equals(value.request().url())) return 0;
      if (value.code() == 400 && RealViewPacket.expanded(upload.bytes)
          && value.header(RealViewPacket.SCENE_HEADER) == null
          && "1".equals(value.header(RealViewPacket.HEADER))
          && "invalid_replay".equals(value.header("X-HCW-Upload-Result", "invalid_replay"))) return SCENE_ROLLBACK;
      return value.code();
    })
        .whenComplete((status, failure) -> sent(call, failure == null ? status : 0, upload));
  }

  private synchronized void sent(Call call, int status, Upload upload) {
    if (!closed && sending == call) {
      sending = null;
      if (status == 0 && upload.bytes.length > ReplayCodec.LIMIT && RealViewPacket.expanded(upload.bytes))
        checkSceneSupport();
      sendNext();
      upload.result.accept(status);
    }
  }

  // An older server can close a large POST before its 413 arrives. Keep the existing feed and cursor.
  private void checkSceneSupport() {
    Capabilities prior = capabilities;
    if (checking != null || prior == null || !prior.scene) return;
    var url = endpoint.newBuilder().addQueryParameter("session", UUID.randomUUID().toString())
        .addQueryParameter("after", "-1").build();
    var call = reads.newCall(request(url, sources).header(PVP, "1").header(PK, "1").build());
    call.timeout().timeout(3, TimeUnit.SECONDS);
    checking = call;
    ReplayNetwork.response(call, response -> {
      if (response.code() != 204 || !url.equals(response.request().url())
          || Long.parseLong(response.header(CURSOR, "-1")) < 0) return null;
      return new Capabilities(response, null);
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
