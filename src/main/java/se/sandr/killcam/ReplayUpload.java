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
  private byte[] bytes;
  private byte[] pendingView, pendingScene, fallback;
  private ReplayDetails details;
  private Capabilities negotiated;
  private boolean waitingForRelay, reduced;
  private long deadline;
  private int retries;

  static ReplayUpload prepare(ReplayClip clip, long mode, long session, Capabilities known, UUID id)
      throws IOException {
    var upload = new ReplayUpload(mode, session, id, clip.archiveTotalLevel, clip.kind);
    upload.encode(clip, known);
    return upload;
  }

  private void encode(ReplayClip clip, Capabilities known) throws IOException {
    if (known != null && clip.pkVictim != null && !known.pk) throw new IOException("Relay lacks PK support");
    boolean wait = known == null && (clip.rich || clip.pkVictim != null || clip.availableFrom > 0 || clip.items != null);
    waitingForRelay = wait;
    int limit = known != null ? known.limit : wait ? LIMIT : LEGACY_RELAY_LIMIT;
    if (clip.kind != ReplayDetails.HCW && known != null && !known.details)
      throw new IOException("Relay lacks Ironman support");
    boolean pvp = wait || known != null && known.pvp, named = clip.rich && (known == null || known.names);
    Map<String, Integer> slots = named && pvp ? pvpFighters(clip) : Map.of();
    ReplayNames names = named ? ReplayNames.fighters(clip, slots) : null;
    int budget = limit - (named ? names.bytes() : 0);
    if (known != null && !known.details) clip = previousWindow(clip);
    if (named && (known == null || known.details)) {
      details = new ReplayDetails(clip, names);
      bytes = encodeRich(clip, slots, budget, details);
    } else bytes = encodeForRelay(clip, pvp, budget, wait || known != null && known.rich);
    if (known != null && !known.items) bytes = withoutItems(bytes);

    PovTrack view = details != null && clip.isOwnRecording() ? clip.pov : null;
    if (wait && view != null) {
      try {
        pendingView = RealViewPacket.forDisplay(view).encode(bytes);
      } catch (IOException | RuntimeException unavailable) {}
    }
    if (details != null && (wait || known.scene)) {
      try {
        byte[] wire = RealViewPacket.encodeScene(fullPublic(clip, slots, names), clip);
        if (RealViewPacket.expanded(wire)) pendingScene = wire;
      } catch (IOException | RuntimeException unavailable) {}
    }
    if (known != null) finish(known, names, view);
  }

  private void finish(Capabilities known, ReplayNames names, PovTrack view) throws IOException {
    if (known.details && details != null) {
      if (!known.precision) details.omitPrecision();
      bytes = details.encode(bytes, names, known.limit, false);
      if (!known.playerBars) bytes = ReplayPrecision.withoutBars(bytes);
    } else if (names != null) bytes = names.share(bytes, known.limit);
    if (view != null && known.realView && ReplayDetails.week(bytes))
      bytes = RealViewPacket.encode(bytes, view, known.limit);
    check(bytes.length <= known.limit, "Replay exceeds the relay budget");
    if (known.scene && pendingScene != null) {
      fallback = bytes;
      bytes = pendingScene;
    }
    details = null;
    pendingView = pendingScene = null;
    negotiated = known;
    waitingForRelay = false;
  }

  void begin(long now) {
    retries = 0;
    deadline = now + NEGOTIATION_MS;
  }

  Action next(Capabilities known, long now) {
    if (!waitingForRelay) return Action.SEND;
    if (now >= deadline) return Action.FAILED;
    if (known == null) return Action.WAIT;
    try {
      if (kind != ReplayDetails.HCW && !known.details) return Action.REJECTED;
      ReplayNames names = null;
      PovTrack view = null;
      if (pendingView != null && known.realView) {
        try {
          view = PovTrack.playable(pendingView, bytes);
        } catch (IOException | RuntimeException unavailable) {}
      }
      if (details != null) {
        if (details.isPk() && !known.pk) return Action.REJECTED;
        if (known.names) names = known.pvp ? details.publicNames : new ReplayNames();
        int reserve = names == null ? 0 : names.bytes();
        if (!known.details || !known.pvp || details.exceedsStandard(bytes.length + reserve, known.limit)) {
          bytes = details.projectFiltered(known.limit - reserve, known.pvp, known.rich, known.details);
          if (!known.items) bytes = withoutItems(bytes);
        }
      } else {
        if (!known.details) bytes = previousTrack(bytes);
        bytes = adaptUpload(known.items ? bytes : withoutItems(bytes),
            known.limit, known.rich, known.pvp, known.pk);
      }
      finish(known, names, view);
      return Action.SEND;
    } catch (IOException incompatible) {
      return Action.REJECTED;
    }
  }

  private static byte[] smaller(byte[] packet, int budget) throws IOException {
    if (packet.length > STANDARD_LIMIT || ReplayPrecision.hasBars(packet))
      return standardCopy(decode(packet), packet.length > STANDARD_LIMIT ? STANDARD_LIMIT : budget);
    if (!ReplayDetails.week(packet)) return reduceUpload(packet, budget);

    var clip = decode(packet);
    ReplayDetails retained = null;
    if (packet[0] == ReplayDetails.SHARED) {
      trimLegacyShots(clip);
      retained = new ReplayDetails(clip);
    }
    int room = retained == null ? budget : budget - retained.reserve();
    var named = ReplayDetails.inner(packet);
    if (named.length > room) {
      ReplayNames names = clip.sharedNames;
      named = names.share(reduceUpload(ReplayNames.withoutNames(named), room - names.bytes()), room);
    }
    return retained == null ? named : retained.wrap(named, true, budget);
  }

  private void useFallback() {
    if (fallback == null) return;
    bytes = fallback;
    fallback = null;
  }

  boolean publish(ReplayRelay relay, IntConsumer result) {
    if (waitingForRelay) return false;
    var latest = relay.capabilities();
    if (negotiated != null && negotiated.scene && latest != null && !latest.scene && latest.realView && latest.pk) {
      useFallback();
      negotiated = latest;
    }
    return relay.publish(bytes, total, id, negotiated, result);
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
      useFallback();
      return Action.SEND;
    }
    if (status != 413 || reduced || bytes.length <= 2) return Action.REJECTED;
    try {
      if (RealViewPacket.hasCamera(bytes)) {
        bytes = RealViewPacket.read(bytes).base;
      } else {
        bytes = smaller(bytes, bytes.length > LEGACY_RELAY_LIMIT ? LEGACY_RELAY_LIMIT : bytes.length / 2);
        reduced = true;
      }
      return Action.SEND;
    } catch (IOException tooLarge) {
      return Action.REJECTED;
    }
  }
}
