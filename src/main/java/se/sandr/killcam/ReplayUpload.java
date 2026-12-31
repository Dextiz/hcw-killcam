package se.sandr.killcam;

import java.io.IOException;
import static se.sandr.killcam.ReplayCodec.*;
import se.sandr.killcam.ReplayRelay.Capabilities;
import java.util.*;
import java.util.function.IntConsumer;

@lombok.RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
final class ReplayUpload {
  enum Action { WAIT, SEND, RETRY_LATER, SENT, FAILED, REJECTED }
  static final long POLL_MS = 250, RETRY_MS = 5000;
  private static final long NEGOTIATION_MS = 30_000;
  private static final int MAX_RETRIES = 2;

  final long mode, session;
  private final UUID id;
  private final int total, kind;
  private byte[] bytes, fallback;
  private boolean extended;
  private long deadline;
  private int retries;

  static ReplayUpload prepare(ReplayClip clip, long mode, long session, Capabilities known, UUID id)
      throws IOException {
    var upload = new ReplayUpload(mode, session, id, clip.archiveTotalLevel, clip.kind);
    var slots = pvpFighters(clip);
    byte[] base = clip.project(slots, ReplayClip.Format.COMPACT);
    upload.bytes = known == null || known.realView ? RealViewPacket.encode(base, clip.pov, LIMIT) : base;
    if (known == null || known.scene) {
      try {
        upload.extended = known != null && known.impacts && clip.arena.extended();
        byte[] scene = RealViewPacket.encodeScene(clip, slots, upload.extended);
        if (scene != null) {
          upload.fallback = upload.bytes;
          upload.bytes = scene;
        }
      } catch (IOException | RuntimeException unavailable) {
        // Keep the compact public track if the expanded scene cannot be encoded.
      }
    }
    return upload;
  }

  void begin(long now) {
    retries = 0;
    deadline = now + NEGOTIATION_MS;
  }

  Action next(Capabilities known, long now) {
    if (now >= deadline) return Action.FAILED;
    if (known == null) return Action.WAIT;
    return select(known) ? Action.SEND : Action.REJECTED;
  }

  private boolean select(Capabilities known) {
    if (known == null || !known.uploads()) return false;
    if (fallback != null && (!known.scene || extended && !known.impacts)) compact();
    return known.realView || !RealViewPacket.hasCamera(bytes) || stripCamera();
  }

  private void compact() {
    bytes = fallback;
    fallback = null;
  }

  private boolean stripCamera() {
    try {
      bytes = RealViewPacket.read(bytes).base;
      return true;
    } catch (IOException invalid) {
      return false;
    }
  }

  boolean publish(ReplayRelay relay, IntConsumer result) {
    return select(relay.capabilities()) && relay.publish(bytes, total, id, result);
  }

  RecentDeaths.Death sharedView(RecentDeaths.Death local) throws IOException {
    if (!RealViewPacket.hasCamera(bytes) || kind != ReplayDetails.HCW || !id.equals(local.id) || local.fromRelay) return null;
    var packet = RealViewPacket.received(bytes);
    var copy = packet.entry(id, ReplayArchiveClient.decodePublic(packet), local.receivedAt, local.expiresAt, true);
    if (copy.pk != local.pk || !copy.player.equals(local.player) || copy.revision != local.revision
        || copy.marker != local.marker || !java.util.Objects.equals(copy.pkKiller, local.pkKiller)) return null;
    copy.filterTotal = local.filterTotal;
    copy.broadcastOpponent = local.broadcastOpponent;
    return copy;
  }

  Action response(int status) {
    if (status == 204) return Action.SENT;
    if (ReplayNetwork.temporary(status)) {
      if (retries >= MAX_RETRIES) return Action.FAILED;
      retries++;
      return Action.RETRY_LATER;
    }
    if (fallback != null && (status == 413 || status == ReplayRelay.SCENE_ROLLBACK)) {
      compact();
      return Action.SEND;
    }
    return status == 413 && RealViewPacket.hasCamera(bytes) && stripCamera() ? Action.SEND : Action.REJECTED;
  }
}
