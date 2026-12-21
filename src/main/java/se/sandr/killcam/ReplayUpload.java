package se.sandr.killcam;

import java.io.IOException;
import java.util.UUID;
import java.util.function.IntConsumer;

/** One filtered payload, bound to the login and consent that created it. Worker thread only. */
final class ReplayUpload {
  enum Action { WAIT, SEND, RETRY_LATER, SENT, FAILED, REJECTED }
  static final long POLL_MS = 250, RETRY_MS = 5000;
  private static final long NEGOTIATION_MS = 30_000;
  private static final int MAX_RETRIES = 2;

  final long mode, session;
  private final UUID id;
  private final int total;
  private byte[] bytes;
  private ReplayNames pendingNames;
  private int kind = ReplayDetails.HCW;
  private ReplayDetails details;
  private boolean waitingForRelay, reduced;
  private long deadline;
  private int retries;

  static ReplayUpload prepare(ReplayClip clip, long mode, long session, ReplayRelay.Capabilities known)
      throws IOException {
    return prepare(clip, mode, session, known, UUID.randomUUID());
  }

  static ReplayUpload prepare(ReplayClip clip, long mode, long session, ReplayRelay.Capabilities known, UUID id)
      throws IOException {
    if (known != null && clip.pkVictim != null && !known.pk) throw new IOException("Relay lacks PK support");
    // Let the relay negotiate optional snapshots before falling back to an older format.
    boolean wait = known == null && (clip.rich || clip.pkVictim != null || clip.availableFrom > 0 || clip.items != null);
    int limit = known != null ? known.limit : wait ? ReplayCodec.LIMIT : ReplayCodec.LEGACY_RELAY_LIMIT;
    ReplayNames names = clip.rich && (wait || known != null && known.names) ? ReplayNames.fighters(clip) : null;
    if (clip.kind != ReplayDetails.HCW && known != null && !known.details)
      throw new IOException("Relay lacks Ironman support");
    if (known != null && !known.details) clip = ReplayCodec.previousWindow(clip);
    ReplayDetails details = clip.rich && (wait || known != null && known.details) ? new ReplayDetails(clip) : null;
    int budget = limit - (names == null ? 0 : names.bytes());
    byte[] filtered = ReplayCodec.encodeForRelay(clip, wait || known != null && known.pvp, budget,
        wait || known != null && known.rich, details);
    if (known != null && !known.items) filtered = ReplayCodec.withoutItems(filtered);
    if (names != null && !wait) filtered = names.share(filtered,limit);
    ReplayUpload result = new ReplayUpload(mode, session, clip.archiveTotalLevel, filtered, wait, id);
    result.kind = clip.kind;
    result.details = details;
    if (wait) result.pendingNames = names;
    else if (details != null) {
      if (!known.precision) details.omitPrecision();
      result.addDetails(limit);
    }
    return result;
  }

  private void addDetails(int limit) throws IOException {
    if (bytes[0] != ReplayNames.SHARED) throw new IOException("Missing seven-day agreement");
    bytes = details.wrap(bytes,true,limit);
    details = null;
  }

  private ReplayUpload(long mode, long session, int total, byte[] bytes, boolean wait, UUID id) {
    this.id = id;
    this.mode = mode;
    this.session = session;
    this.total = total;
    this.bytes = bytes;
    waitingForRelay = wait;
  }

  // Only an explicit retry can renew an expired handshake. Keep the same id and filtered bytes.
  void begin(long now) {
    retries = 0;
    deadline = now + NEGOTIATION_MS;
  }

  Action next(ReplayRelay.Capabilities known, long now) {
    if (!waitingForRelay) return Action.SEND;
    // A reply may have arrived after the deadline but before this worker tick.
    if (now >= deadline) return Action.FAILED;
    if (known == null) return Action.WAIT;
    try {
      if (kind != ReplayDetails.HCW && !known.details) return Action.REJECTED;
      // The first death can precede the relay handshake. Narrow the already filtered copy only.
      if (known.limit <= ReplayCodec.STANDARD_LIMIT && details != null
          && details.needsBattle(bytes.length + pendingNames.bytes())) {
        ReplayClip full = ReplayCodec.decode(details.wrap(pendingNames.share(bytes, ReplayCodec.LIMIT),
            true, ReplayCodec.LIMIT));
        if (full.pkVictim != null && !known.pk) return Action.REJECTED;
        bytes = ReplayCodec.standardCopy(full);
        if (!known.details) {
          bytes = ReplayCodec.previousTrack(bytes);
          if (!known.names) bytes = ReplayNames.withoutNames(bytes);
          if (!known.items) bytes = ReplayCodec.withoutItems(bytes);
          if (!known.names)
            bytes = ReplayCodec.adaptUpload(bytes, known.limit, known.rich, known.pvp, known.pk);
        }
        details = null;
        pendingNames = null;
        waitingForRelay = false;
        return bytes.length <= known.limit ? Action.SEND : Action.REJECTED;
      }
      boolean named = known.names && pendingNames != null;
      if (!known.details) bytes = ReplayCodec.previousTrack(bytes);
      int reserve = known.details && details != null ? details.reserve() : 0;
      byte[] adapted = ReplayCodec.adaptUpload(known.items ? bytes : ReplayCodec.withoutItems(bytes),
          known.limit - (named ? pendingNames.bytes() : 0) - reserve, known.rich, known.pvp, known.pk);
      bytes = named ? pendingNames.share(adapted,known.limit) : adapted;
      if (known.details && details != null) {
        if (!known.precision) details.omitPrecision();
        addDetails(known.limit);
      }
      details = null;
      pendingNames = null;
      waitingForRelay = false;
      return Action.SEND;
    } catch (IOException incompatible) {
      return Action.REJECTED;
    }
  }

  boolean publish(ReplayRelay relay, IntConsumer result) {
    return relay.publish(bytes, total, id, result);
  }

  Action response(int status) {
    if (status == 204) return Action.SENT;
    if (status == 413 && !reduced && bytes.length > 2) {
      int budget = bytes.length > ReplayCodec.LEGACY_RELAY_LIMIT
          ? ReplayCodec.LEGACY_RELAY_LIMIT : bytes.length / 2;
      try {
        if (bytes.length > ReplayCodec.STANDARD_LIMIT) {
          bytes = ReplayCodec.standardCopy(ReplayCodec.decode(bytes));
          reduced = true;
          return Action.SEND;
        }
        if (bytes[0] == ReplayDetails.SHARED) {
          byte[] inner = ReplayDetails.inner(bytes);
          ReplayClip original = ReplayCodec.decode(bytes);
          // The smaller retry still contains every target from the compatible inner track.
          if (original.crowd.shots.size() > ReplayCrowd.LEGACY_SHOTS)
            original.crowd.shots.subList(ReplayCrowd.LEGACY_SHOTS,original.crowd.shots.size()).clear();
          ReplayDetails retained = new ReplayDetails(original);
          int room = budget - retained.reserve();
          ReplayNames names = original.sharedNames;
          if (inner.length > room)
            inner = names.share(ReplayCodec.reduceUpload(ReplayNames.withoutNames(inner),room-names.bytes()),room);
          bytes = retained.wrap(inner,true,budget);
        } else if (bytes[0] == ReplayNames.SHARED) {
          ReplayNames names = ReplayCodec.decode(bytes).sharedNames;
          byte[] reducedTrack = ReplayCodec.reduceUpload(ReplayNames.withoutNames(bytes), budget - names.bytes());
          bytes = names.share(reducedTrack, budget);
        } else bytes = ReplayCodec.reduceUpload(bytes, budget);
        reduced = true;
        return Action.SEND;
      } catch (IOException tooLarge) {
        return Action.REJECTED;
      }
    }
    if (status == 0 || status == 408 || status == 429 || status >= 500 && status < 600) {
      if (retries >= MAX_RETRIES) return Action.FAILED;
      retries++;
      return Action.RETRY_LATER;
    }
    return Action.REJECTED;
  }
}
