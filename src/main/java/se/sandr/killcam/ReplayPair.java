package se.sandr.killcam;

import java.util.UUID;
import se.sandr.killcam.RecentDeaths.Death;

final class ReplayPair {
  final Death other;
  final ReplayScene scene;
  private final Partner inPrimary, inAlternate;
  boolean ready, selected, split, played;

  ReplayPair(Death other, ReplayClip clip, ReplayScene primary) {
    this.other = other;
    scene = new ReplayScene(clip);
    inPrimary = Partner.link(primary.clip, scene);
    inAlternate = Partner.link(clip, primary);
  }

  boolean visible() { return selected || split; }

  Partner partner(boolean alternate) {
    return !ready ? null : alternate ? inAlternate : inPrimary;
  }

  @lombok.RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
  static final class Partner {
    final ReplayScene source;
    private final int key;

    private static Partner link(ReplayClip view, ReplayScene source) {
      var peer = source.clip;
      if (!view.publicTrack || !peer.publicTrack || !view.fromRelay || !peer.fromRelay
          || (view.pkVictim == null) == (peer.pkVictim == null)) return null;
      int key = view.sharedNames.uniqueSlot(peer.name);
      if (key < 0) return null;
      if ((view.sharedNames.combat(key) != 0 || peer.levels.empty())
          && peer.overheads.stream().noneMatch(row -> row.icons.player.length > 0)) return null;
      return new Partner(source, key);
    }

    ReplayCrowd.Member member(ReplayClip view, int index, int time) {
      var peer = source.clip;
      if (index < 0 || time < view.availableFrom || time < peer.availableFrom
          || time > view.availableUntil() || time > peer.availableUntil()
          || view.sceneAt(time) != 0 || peer.sceneAt(time) != 0) return null;
      var frame = peer.frames.get(peer.frameAt(time));
      var roster = view.crowd.frames.get(index);
      if (!frame.state.visible || frame.time > time || time - frame.time > 620
          || roster.time > time || time - roster.time > 620) return null;
      ReplayCrowd.Member found = null;
      for (var member : roster.members) {
        if (member.key != key || member.model >= 0) continue;
        if (found != null || Math.abs(member.actor.x - frame.state.actor.x) > 2
            || Math.abs(member.actor.y - frame.state.actor.y) > 2) return null;
        found = member;
      }
      return found;
    }
  }

  static Death shared(Death entry) {
    if (entry == null || !entry.visible) return null;
    if (!entry.fromRelay && !entry.pk && entry.broadcastOpponent == null) return null;
    Death publicView = entry.fromRelay ? entry : entry.shared;
    return publicView != null && publicView.fromRelay && publicView.kind == ReplayDetails.HCW
        && publicView.playbackPov() != null ? publicView : null;
  }

  static boolean possible(Death base, UUID id, long at, String victim, boolean pk) {
    return base.pk != pk && !base.id.equals(id) && victim != null && at > 0 && base.receivedAt > 0
        && Math.abs(base.receivedAt - at) <= RecentDeaths.MAX_CLIP_DELAY_MS
        && base.player.equals(RecentDeaths.playerKey(victim));
  }

  static String killer(Death entry) {
    String opponent = entry.opponent == null ? null : RecentDeaths.playerKey(entry.opponent);
    if (entry.pk) return opponent == null || opponent.equals(entry.player) ? entry.pkKiller : null;
    String broadcast = entry.broadcastOpponent;
    if (broadcast == null) return entry.opponentChecked ? null : opponent;
    String confirmed = RecentDeaths.playerKey(broadcast);
    return opponent == null || opponent.equals(confirmed) ? confirmed : null;
  }

  static boolean sameScene(ReplayClip first, ReplayClip second) {
    var a = first.origin;
    var b = second.origin;
    if (a.plane != b.plane || Math.abs(a.x - b.x) > 24 || Math.abs(a.y - b.y) > 24) return false;
    return ReplayInstance.sameWindow(a.x, a.y, a.chunks, a.instance, b.x, b.y, b.chunks, b.instance);
  }

  static boolean matches(Death base, Death other) {
    return base != null && other != null && shared(base) == base && shared(other) == other && reciprocal(base, other);
  }

  static boolean reciprocal(Death base, Death other) {
    if (!possible(base, other.id, other.receivedAt, other.player, other.pk)
        || base.revision != other.revision || base.marker != other.marker) return false;
    String killer = killer(base);
    return killer != null && !killer.equals(base.player) && killer.equals(killer(other));
  }
}
