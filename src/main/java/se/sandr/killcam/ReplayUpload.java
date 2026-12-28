package se.sandr.killcam;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;

final class ReplayUpload {
  enum Action { WAIT, SEND, RETRY_LATER, SENT, FAILED, REJECTED }
  static final long POLL_MS = 250, RETRY_MS = 5000;
  private static final long NEGOTIATION_MS = 30_000;
  private static final int MAX_RETRIES = 2;

  final long mode, session;
  boolean explicit;
  private final UUID id;
  private final int total;
  private byte[] bytes;
  private byte[] pendingView, pendingScene, fallback;
  private boolean withView, fallbackView;
  private int kind = ReplayDetails.HCW;
  private ReplayDetails details;
  private ReplayRelay.Capabilities negotiated;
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
    boolean wait = known == null && (clip.rich || clip.pkVictim != null || clip.availableFrom > 0 || clip.items != null);
    int limit = known != null ? known.limit : wait ? ReplayCodec.LIMIT : ReplayCodec.LEGACY_RELAY_LIMIT;
    if (clip.kind != ReplayDetails.HCW && known != null && !known.details)
      throw new IOException("Relay lacks Ironman support");
    boolean pvp = wait || known != null && known.pvp;
    boolean named = clip.rich && (known == null || known.names);
    Map<String, Integer> slots = named && pvp ? ReplayCodec.pvpFighters(clip) : Map.of();
    ReplayNames names = named ? ReplayNames.fighters(clip, slots) : null;
    int budget = limit - (named ? names.bytes() : 0);
    if (known != null && !known.details) clip = ReplayCodec.previousWindow(clip);
    ReplayDetails details = named && (known == null || known.details) ? new ReplayDetails(clip, names) : null;
    byte[] filtered = details != null
        ? ReplayCodec.encodeRich(clip, slots, budget, details)
        : ReplayCodec.encodeForRelay(clip, pvp, budget, wait || known != null && known.rich);
    if (known != null && !known.items) filtered = ReplayCodec.withoutItems(filtered);

    ReplayUpload result = new ReplayUpload(mode, session, clip.archiveTotalLevel, filtered, wait, id);
    result.negotiated = known;
    result.kind = clip.kind;
    result.details = details;
    if (!wait && names != null) result.seal(known, names);
    if (details != null && clip.pov != null && clip.isOwnRecording()) {
      if (wait) {
        try {
          result.pendingView = RealViewPacket.forDisplay(clip.pov).encode(filtered);
        } catch (IOException | RuntimeException unavailable) {
        }
      } else result.addView(known, clip.pov);
    }
    if (details != null && (wait || known.scene)) {
      try {
        byte[] base = ReplayCodec.fullPublic(clip, slots, names);
        byte[] wire = RealViewPacket.encodeScene(base, clip);
        if (RealViewPacket.expanded(wire)) result.pendingScene = wire;
      } catch (IOException | RuntimeException unavailable) {
      }
      if (!wait) result.selectScene(known);
    }
    return result;
  }

  private void selectScene(ReplayRelay.Capabilities known) {
    if (known.scene && pendingScene != null) {
      fallback = bytes;
      fallbackView = withView;
      bytes = pendingScene;
      withView = RealViewPacket.hasSceneCamera(bytes);
    }
    pendingScene = null;
  }

  private void addView(ReplayRelay.Capabilities known, PovTrack view) {
    if (!known.realView || !ReplayDetails.week(bytes)) return;
    byte[] packet = RealViewPacket.encode(bytes, view, known.limit);
    withView = packet != bytes;
    bytes = packet;
  }

  private void seal(ReplayRelay.Capabilities known, ReplayNames names) throws IOException {
    if (names != null) bytes = names.share(bytes, known.limit);
    if (known.details && details != null) {
      if (bytes[0] != ReplayNames.SHARED) throw new IOException("Missing seven-day agreement");
      if (!known.precision) details.omitPrecision();
      bytes = details.wrap(bytes, true, known.limit);
      if (!known.playerBars) bytes = ReplayPrecision.withoutBars(bytes);
      details = null;
    }
  }

  private ReplayUpload(long mode, long session, int total, byte[] bytes, boolean wait, UUID id) {
    this.id = id;
    this.mode = mode;
    this.session = session;
    this.total = total;
    this.bytes = bytes;
    waitingForRelay = wait;
  }

  void begin(long now) {
    retries = 0;
    deadline = now + NEGOTIATION_MS;
  }

  Action next(ReplayRelay.Capabilities known, long now) {
    if (!waitingForRelay) return Action.SEND;
    if (now >= deadline) return Action.FAILED;
    if (known == null) return Action.WAIT;
    try {
      if (kind != ReplayDetails.HCW && !known.details) return Action.REJECTED;
      byte[] before = bytes;
      ReplayNames names = details == null ? null : details.publicNames;
      if (details != null && details.isPk() && !known.pk) return Action.REJECTED;
      if (details != null && (!known.details || !known.pvp
          || details.exceedsStandard(bytes.length + names.bytes(), known.limit))) {
        ReplayNames allowed = known.pvp ? names : new ReplayNames();
        if (!known.names) allowed = null;
        int budget = known.limit - (allowed == null ? 0 : allowed.bytes());
        bytes = details.projectFiltered(budget, known.pvp, known.rich, known.details);
        if (!known.items) bytes = ReplayCodec.withoutItems(bytes);
        seal(known, allowed);
      } else {
        boolean named = known.names && names != null;
        if (!known.details) bytes = ReplayCodec.previousTrack(bytes);
        int reserve = known.details && details != null ? details.reserve() : 0;
        bytes = ReplayCodec.adaptUpload(known.items ? bytes : ReplayCodec.withoutItems(bytes),
            known.limit - (named ? names.bytes() : 0) - reserve, known.rich, known.pvp, known.pk);
        seal(known, named ? names : null);
      }
      if (pendingView != null && known.realView) {
        try {
          addView(known, PovTrack.playable(pendingView, before));
        } catch (IOException | RuntimeException unavailable) {
        }
      }
      pendingView = null;
      details = null;
      if (bytes.length > known.limit) return Action.REJECTED;
      selectScene(known);
      negotiated = known;
      waitingForRelay = false;
      return Action.SEND;
    } catch (IOException incompatible) {
      return Action.REJECTED;
    }
  }

  private static byte[] shrinkNamed(byte[] bytes, ReplayNames names, int budget) throws IOException {
    return names.share(ReplayCodec.reduceUpload(ReplayNames.withoutNames(bytes), budget - names.bytes()), budget);
  }

  private void useFallback() {
    if (fallback == null) return;
    bytes = fallback;
    fallback = null;
    withView = fallbackView;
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
    if (!withView || kind != ReplayDetails.HCW || !id.equals(local.id) || local.fromRelay) return null;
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
    if (status == ReplayRelay.SCENE_ROLLBACK && fallback != null) {
      useFallback();
      return Action.SEND;
    }
    if (status == 413 && !reduced && bytes.length > 2) {
      int budget = bytes.length > ReplayCodec.LEGACY_RELAY_LIMIT
          ? ReplayCodec.LEGACY_RELAY_LIMIT : bytes.length / 2;
      try {
        if (fallback != null) {
          useFallback();
          return Action.SEND;
        }
        if (withView) {
          bytes = RealViewPacket.read(bytes).base;
          withView = false;
          return Action.SEND;
        }
        if (bytes.length > ReplayCodec.STANDARD_LIMIT || ReplayPrecision.hasBars(bytes)) {
          bytes = ReplayCodec.standardCopy(ReplayCodec.decode(bytes),
              bytes.length > ReplayCodec.STANDARD_LIMIT ? ReplayCodec.STANDARD_LIMIT : budget);
        } else if (bytes[0] == ReplayDetails.SHARED) {
          byte[] inner = ReplayDetails.inner(bytes);
          ReplayClip original = ReplayCodec.decode(bytes);
          ReplayCodec.trimLegacyShots(original);
          ReplayDetails retained = new ReplayDetails(original);
          int room = budget - retained.reserve();
          ReplayNames names = original.sharedNames;
          if (inner.length > room)
            inner = shrinkNamed(inner, names, room);
          bytes = retained.wrap(inner,true,budget);
        } else if (bytes[0] == ReplayNames.SHARED) {
          ReplayNames names = ReplayCodec.decode(bytes).sharedNames;
          bytes = shrinkNamed(bytes, names, budget);
        } else bytes = ReplayCodec.reduceUpload(bytes, budget);
        reduced = true;
        return Action.SEND;
      } catch (IOException tooLarge) {
        return Action.REJECTED;
      }
    }
    if (ReplayNetwork.temporary(status)) {
      if (retries >= MAX_RETRIES) return Action.FAILED;
      retries++;
      return Action.RETRY_LATER;
    }
    return Action.REJECTED;
  }
}
