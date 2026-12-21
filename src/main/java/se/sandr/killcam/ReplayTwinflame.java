package se.sandr.killcam;

import java.util.List;
import net.runelite.api.HitsplatID;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.kit.KitType;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayCasts.Path;

/** Recover a missing Twinflame echo from the caster's gear and the target's recorded hit pair. */
final class ReplayTwinflame {
  private ReplayTwinflame() {}

  private static final int TICK = 600;
  private static final int TICK_TOLERANCE = 120;
  private static final int IMPACT_WINDOW = 360;
  private static final int SHOT_WINDOW = 240;

  // Called only for a recognised casting effect at release, never the outfit at death.
  static boolean equipped(ReplayClip clip, ReplayClip.Frame release) {
    if (release.look < 0 || release.look >= clip.looks.size()) return false;
    int[] slots = clip.looks.get(release.look).slots;
    int weapon = KitType.WEAPON.getIndex();
    return weapon < slots.length && slots[weapon] == PlayerComposition.ITEM_OFFSET + ItemID.TWINFLAME_STAFF;
  }

  static void restore(ReplayClip clip, Impact cast, Path path, boolean observed, List<Path> paths) {
    int[] pair = hits(clip, path);
    if (pair == null) {
      if (!observed) paths.add(path);
      return;
    }
    // Both missiles leave the same cast. The second travels longer, even for a zero hit.
    int recordedIndex = -1;
    if (observed) {
      int arrival = recordedArrival(clip, path);
      if (arrival < 0) return;
      boolean first = Math.abs(arrival - pair[0]) <= SHOT_WINDOW;
      boolean second = Math.abs(arrival - pair[1]) <= SHOT_WINDOW;
      if (first == second) return;
      recordedIndex = first ? 0 : 1;
    }
    for (int i = 0; i < pair.length; i++) {
      if (i == recordedIndex) continue;
      paths.add(new Path(path.start, pair[i], cast, path.npc, path.member, path.impactHeight));
    }
  }

  // The target may show just one impact graphic between the two hitsplats. Use actual
  // hitsplat times, not a synthetic damage event or a fixed delay after the graphic.
  private static int[] hits(ReplayClip clip, Path path) {
    int[] pair = null;
    int previous = 0, amount = -1;
    int scene = clip.sceneAt(path.start);
    for (int i = clip.frameAt(path.start); i < clip.frames.size(); i++) {
      var frame = clip.frames.get(i);
      if (frame.time > path.end + TICK + TICK_TOLERANCE + IMPACT_WINDOW || clip.sceneAt(frame.time) != scene) break;
      var state = frame.state;
      int[] hit = state.hit;
      if (frame.time < path.start + 60 || !state.visible || hit == null || hit[1] < 0) continue;
      if (path.member >= 0) {
        if (state.hitPlayer != path.member || ReplayClip.npcHit(hit)) continue;
      } else if (state.hitPlayer >= 0 || !ReplayClip.npcHit(hit) || state.npc == null
          || ReplayImpacts.identity(state.npc) != path.npc) continue;
      int style = ReplayClip.hitsplatId(hit);
      if (style != HitsplatID.DAMAGE_ME && style != HitsplatID.DAMAGE_MAX_ME && style != HitsplatID.BLOCK_ME) continue;
      if (amount > 0 && hit[1] == amount * 2 / 5 && Math.abs(frame.time - previous - TICK) <= TICK_TOLERANCE
          && Math.min(Math.abs(previous - path.end), Math.abs(frame.time - path.end)) <= IMPACT_WINDOW) {
        if (pair != null) return null;
        pair = new int[] {previous, frame.time};
      }
      previous = frame.time;
      amount = hit[1];
    }
    if (pair == null) return null;
    if (path.member >= 0) {
      if (!samePlayer(clip, path.start, pair[1], path.member)) return null;
    } else if (!ReplayCasts.sameNpc(clip, path.start, pair[1], path.npc)) return null;
    return pair;
  }

  static boolean samePlayer(ReplayClip clip, int start, int end, int key) {
    int last = clip.crowd.frameAt(end);
    for (int i = clip.crowd.frameAt(start); i <= last; i++)
      if (clip.crowd.playerIndex(i, key) < 0) return false;
    return true;
  }

  // With partial recordings fill a gap only if exactly one shot is accounted for
  // on this target at the other hit. Never stack estimates on uncertain raw shots.
  private static int recordedArrival(ReplayClip clip, Path path) {
    int arrival = -1;
    int scene = clip.sceneAt(path.start);
    for (var frame : clip.frames) {
      var shot = frame.state.shot;
      if (shot == null || !shot.outgoing || shot.id != path.effect || clip.sceneAt(frame.time) != scene
          || !ReplayCasts.sameRelease(frame.time + shot.delay, shot.duration, path.start)) continue;
      var npc = frame.state.npc;
      if (arrival != -1 || npc == null || ReplayImpacts.identity(npc) != path.npc
          || Math.abs(npc.actor.x - frame.state.actor.x - shot.dx) > 1
          || Math.abs(npc.actor.y - frame.state.actor.y - shot.dy) > 1) return -1;
      arrival = frame.time + shot.delay + shot.duration;
    }
    var caster = clip.frames.get(clip.frameAt(path.start)).state;
    int target = path.member >= 0 ? path.member : caster.npc.crowdKey;
    for (var shot : clip.crowd.shots) {
      if (shot.effect != path.effect || shot.target == ReplayCrowd.Shot.LOCAL || clip.sceneAt(shot.time) != scene
          || !ReplayCasts.sameRelease(shot.time + shot.delay, shot.duration, path.start)) continue;
      var actor = clip.frames.get(clip.frameAt(shot.time)).state.actor;
      if (arrival != -1 || shot.npcShot || target < 0 || shot.target != target
          || shot.fromX != actor.x || shot.fromY != actor.y) return -1;
      arrival = shot.time + shot.delay + shot.duration;
    }
    return arrival;
  }
}
