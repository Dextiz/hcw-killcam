package se.sandr.killcam;

import java.util.List;
import net.runelite.api.HitsplatID;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.kit.KitType;
import se.sandr.killcam.ReplayFlightIndex.Event;

final class ReplayTwinflame {
  private ReplayTwinflame() {}

  private static final int TICK = 600;
  private static final int TICK_TOLERANCE = 120;
  private static final int IMPACT_WINDOW = 360;
  private static final int SHOT_WINDOW = 240;

  static boolean equipped(ReplayClip clip, ReplayClip.Frame release) {
    if (release.look < 0 || release.look >= clip.looks.size()) return false;
    int[] slots = clip.looks.get(release.look).slots;
    int weapon = KitType.WEAPON.getIndex();
    return weapon < slots.length && slots[weapon] == PlayerComposition.ITEM_OFFSET + ItemID.TWINFLAME_STAFF;
  }

  static void restore(ReplayClip clip, Event path, boolean observed, List<Event> paths,
      ReplayFlightIndex shots) {
    int[] pair = hits(clip, path);
    if (pair == null) {
      if (!observed) paths.add(path);
      return;
    }
    int recordedIndex = -1;
    if (observed) {
      int arrival = recordedArrival(clip, path, shots);
      if (arrival < 0) return;
      boolean first = Math.abs(arrival - pair[0]) <= SHOT_WINDOW;
      boolean second = Math.abs(arrival - pair[1]) <= SHOT_WINDOW;
      if (first == second) return;
      recordedIndex = first ? 0 : 1;
    }
    for (int i = 0; i < pair.length; i++) {
      if (i == recordedIndex) continue;
      paths.add(path.echo(pair[i]));
    }
  }

  private static int[] hits(ReplayClip clip, Event path) {
    int[] pair = null;
    int previous = 0, amount = -1;
    int scene = clip.sceneAt(path.start);
    for (int i = clip.frameAt(path.start); i < clip.frames.size(); i++) {
      var frame = clip.frames.get(i);
      if (frame.time > path.end() + TICK + TICK_TOLERANCE + IMPACT_WINDOW || clip.sceneAt(frame.time) != scene) break;
      var state = frame.state;
      int[] hit = state.hit;
      if (frame.time < path.start + 60 || !state.visible || hit == null || hit[1] < 0) continue;
      if (path.member() >= 0) {
        if (state.hitPlayer != path.member() || ReplayClip.npcHit(hit)) continue;
      } else if (state.hitPlayer >= 0 || !ReplayClip.npcHit(hit) || state.npc == null
          || !ReplayImpacts.same(ReplayImpacts.identity(state.npc), path.npc())) continue;
      int style = ReplayClip.hitsplatId(hit);
      if (style != HitsplatID.DAMAGE_ME && style != HitsplatID.DAMAGE_MAX_ME && style != HitsplatID.BLOCK_ME) continue;
      if (amount > 0 && hit[1] == amount * 2 / 5 && Math.abs(frame.time - previous - TICK) <= TICK_TOLERANCE
          && Math.min(Math.abs(previous - path.end()), Math.abs(frame.time - path.end())) <= IMPACT_WINDOW) {
        if (pair != null) return null;
        pair = new int[] {previous, frame.time};
      }
      previous = frame.time;
      amount = hit[1];
    }
    if (pair == null) return null;
    if (path.member() >= 0) {
      if (!samePlayer(clip, path.start, pair[1], path.member())) return null;
    } else if (!ReplayCasts.sameNpc(clip, path.start, pair[1], path.npc())) return null;
    return pair;
  }

  static boolean samePlayer(ReplayClip clip, int start, int end, int key) {
    int last = clip.crowd.frameAt(end);
    for (int i = clip.crowd.frameAt(start); i <= last; i++)
      if (clip.crowd.playerIndex(i, key) < 0) return false;
    return true;
  }

  private static int recordedArrival(ReplayClip clip, Event path, ReplayFlightIndex shots) {
    int arrival = -1;
    int scene = clip.sceneAt(path.start);
    var caster = clip.frames.get(clip.frameAt(path.start)).state;
    int target = path.member() >= 0 ? path.member() : caster.npc == null ? -1 : caster.npc.crowdKey;
    for (var event : shots.effect(path.effect)) {
      if (!event.sameRelease(scene, path.start)) continue;
      if (arrival != -1) return -1;
      if (event.crowd() == null) {
        if (!ReplayImpacts.same(event.to, path.npc())) return -1;
      } else {
        var shot = event.crowd();
        var actor = clip.frames.get(clip.frameAt(shot.time)).state.actor;
        if (shot.npcShot || target < 0 || shot.target != target
            || shot.fromX != actor.x || shot.fromY != actor.y) return -1;
      }
      arrival = event.end();
    }
    return arrival;
  }
}
