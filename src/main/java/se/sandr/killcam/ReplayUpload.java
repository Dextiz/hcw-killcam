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
    boolean wait = known == null && (clip.pkVictim != null || clip.availableFrom > 0 || clip.items != null);
    int limit = known != null ? known.limit : wait ? ReplayCodec.LIMIT : ReplayCodec.LEGACY_RELAY_LIMIT;
    byte[] filtered = ReplayCodec.encodeForRelay(clip, wait || known != null && known.pvp, limit,
        wait || known != null && known.rich);
    if (known != null && !known.items) filtered = ReplayCodec.withoutItems(filtered);
    return new ReplayUpload(mode, session, clip.archiveTotalLevel, filtered, wait, id);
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
      bytes = ReplayCodec.adaptUpload(known.items ? bytes : ReplayCodec.withoutItems(bytes),
          known.limit, known.rich, known.pvp, known.pk);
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
        bytes = ReplayCodec.reduceUpload(bytes, budget);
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
