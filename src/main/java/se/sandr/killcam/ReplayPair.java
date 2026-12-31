package se.sandr.killcam;

import static se.sandr.killcam.PovProjectiles.*;
import java.util.*;
import se.sandr.killcam.RecentDeaths.Death;

final class ReplayPair {
  final Death other;
  final ReplayScene scene;
  private final Partner inPrimary, inAlternate;
  boolean ready, selected, split, played;

  ReplayPair(Death other, ReplayClip clip, ReplayScene primary) {
    this.other = other;
    boolean pk = clip.pkVictim != null;
    int delay = pk ? delay(primary.clip, clip) : delay(clip, primary.clip);
    clip.playbackOffset = delay < 0 ? 0 : pk ? -delay : delay;
    scene = new ReplayScene(clip);
    inPrimary = Partner.link(primary.clip, scene, delay >= 0);
    inAlternate = Partner.link(clip, primary, delay >= 0);
  }

  static int delay(ReplayClip death, ReplayClip pk) {
    int victim = (pk.fromRelay ? pk.sharedNames : pk.names).uniqueSlot(death.name);
    if (victim < 0) return -1;
    var hits = new HashMap<Integer, ArrayDeque<Integer>>();
    for (var f : pk.frames) {
      var s = f.state;
      if (f.time <= pk.eventTime() + 100 && s.hitPlayer == victim && s.hit != null && !ReplayClip.npcHit(s.hit))
        hits.computeIfAbsent(s.hit[1], k -> new ArrayDeque<>()).add(f.time);
    }
    int last = -1, offset = 0;
    for (int i = death.frames.size() - 1; i >= 0; i--) {
      var f = death.frames.get(i);
      var s = f.state;
      if (f.time > death.eventTime() + 100 || s.hitPlayer >= 0 || s.hit == null || s.hit[1] == 0 || ReplayClip.npcHit(s.hit)) continue;
      var times = hits.get(s.hit[1]);
      if (times == null || times.isEmpty()) continue;
      int delta = f.time - times.removeLast();
      if (last < 0) {
        if (death.eventTime() - f.time > 600 || delta < -100) return -1;
        last = f.time;
        offset = delta;
      } else if (last - f.time > 100 && Math.abs(delta - offset) <= 100) return Math.max(0, offset);
    }
    return -1;
  }

  boolean visible() { return selected || split; }

  Partner partner(boolean alternate) {
    return !ready ? null : alternate ? inAlternate : inPrimary;
  }

  @lombok.RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
  static final class Partner {
    final ReplayScene source;
    private final int key;
    final List<ReplayCrowd.Shot> missing = new ArrayList<>();
    final Map<Integer, ReplayCrowd.Shot> measured = new HashMap<>();

    int peerTime(ReplayClip view, int time) { return time - view.playbackOffset + source.clip.playbackOffset; }

    private static Partner link(ReplayClip view, ReplayScene source, boolean aligned) {
      var peer = source.clip;
      if (!view.publicTrack || !peer.publicTrack || !view.fromRelay || !peer.fromRelay
          || (view.pkVictim == null) == (peer.pkVictim == null)) return null;
      int key = view.sharedNames.uniqueSlot(peer.name);
      if (key < 0) return null;
      var link = new Partner(source, key);
      int target = peer.sharedNames.uniqueSlot(view.name);
      if (!aligned || target < 0) return link;
      for (var s : peer.crowd.shots) {
        if (s.target != target || peer.sceneAt(s.time) != 0) continue;
        int launch = s.time + s.delay - link.peerTime(view, 0);
        if (!recorded(view, s, launch)) link.missing.add(s);
      }
      if (peer.pov != null) for (var s : view.crowd.shots) {
        if (s.target != key || view.sceneAt(s.time) != 0) continue;
        int launch = s.time + s.delay;
        int id = path(peer.pov, s, link.peerTime(view, launch), true);
        if (id > 0 && path(view.pov, s, launch, false) == 0)
          link.measured.put(id, link.measured.containsKey(id) ? null : s);
      }
      return link;
    }

    private static boolean recorded(ReplayClip view, ReplayCrowd.Shot shot, int launch) {
      for (var s : view.crowd.shots)
        if (s.target < 0 && s.effect == shot.effect && Math.abs(s.time + s.delay - launch) <= 100) return true;
      return path(view.pov, shot, launch, false) != 0;
    }

    static int path(PovTrack tape, ReplayCrowd.Shot shot, int launch, boolean incoming) {
      if (tape == null) return 0;
      int key = 0, last = -1;
      for (int i = tape.index(PovTrack.PROJECTILE, launch + shot.duration + 100); i >= 0; i--) {
        var row = tape.rows(PovTrack.PROJECTILE).get(i);
        if (row.t < launch - 100) break;
        int[] v = row.v;
        if (v[EFFECT] != shot.effect || Math.abs(row.t - v[AGE]*CYCLE - launch) > 100) continue;
        if (!incoming) return v[KEY];
        if (Math.abs(v[LIFE]*CYCLE - shot.duration) > CYCLE) continue;
        if (key == 0 && (v[AGE] < v[LIFE]-1 || Math.max(Math.abs(v[X]), Math.abs(v[Y])) > 192)) return 0;
        if (key != 0 && (key != v[KEY] || last - row.t > 75)) return 0;
        key = v[KEY];
        last = row.t;
      }
      return last <= launch + 75 ? key : 0;
    }

    ReplayCrowd.Member member(ReplayClip view, int index, int time) {
      var peer = source.clip;
      int at = peerTime(view, time);
      if (index < 0 || time < view.availableFrom || at < peer.availableFrom
          || time > view.availableUntil() || at > peer.availableUntil()
          || view.sceneAt(time) != 0 || peer.sceneAt(at) != 0) return null;
      var frame = peer.frames.get(peer.frameAt(at));
      var roster = view.crowd.frames.get(index);
      if (!frame.state.visible || frame.time > at || at - frame.time > 620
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
    return publicView != null && publicView.visible && publicView.fromRelay && publicView.kind == ReplayDetails.HCW ? publicView : null;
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
