package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.SpotanimID;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayArena.Impact;

/** Connect the visible end of elemental casting animations to recorded or inferred flights. */
final class ReplayCasts {
  private ReplayCasts() {}

  // Each elemental spell has three consecutive cache entries: cast, travel, impact.
  static boolean casting(int id) {
    return group(id, SpotanimID.WINDSTRIKE_CASTING, SpotanimID.FIRESTRIKE_CASTING)
        || group(id, SpotanimID.WINDBOLT_CASTING, SpotanimID.EARTHBLAST_CASTING)
        || group(id, SpotanimID.FIREWAVE_CASTING, SpotanimID.EARTHWAVE_CASTING)
        || group(id, SpotanimID.WINDSURGE_CASTING, SpotanimID.FIRESURGE_CASTING)
        || id >= SpotanimID.WINDSURGE_CASTING_FAST && id <= SpotanimID.FIRESURGE_CASTING_FAST;
  }

  private static int travel(int cast) {
    // The fast surge variants reuse the normal travel and impact models.
    return cast >= SpotanimID.WINDSURGE_CASTING_FAST
        ? SpotanimID.WINDSURGE_TRAVEL + 3 * (cast - SpotanimID.WINDSURGE_CASTING_FAST) : cast + 1;
  }

  private static boolean group(int id, int first, int last) {
    return id >= first && id <= last && (id - first) % 3 == 0;
  }

  private static boolean at(Impact effect, ActorData actor) {
    float x = actor.motion == null ? actor.x + .5f : actor.preciseX();
    float y = actor.motion == null ? actor.y + .5f : actor.preciseY();
    return Math.abs(x * 128 - effect.x) <= 48 && Math.abs(y * 128 - effect.y) <= 48;
  }

  static boolean onCaster(Impact effect, ActorData player) {
    return casting(effect.id) && at(effect, player);
  }

  private static boolean releasing(Impact cast, ActorData player) {
    if (!onCaster(cast, player)) return false;
    switch (player.seq) {
      case AnimationID.HUMAN_CASTSTRIKE:
      case AnimationID.HUMAN_CASTSTRIKE_STAFF:
      case AnimationID.HUMAN_CASTSTRIKE_WALKMERGE:
      case AnimationID.HUMAN_CASTSTRIKE_STAFF_WALKMERGE:
        // Strike, bolt and blast all use model 3083. Frame 9 is the first invisible frame.
        return cast.id <= SpotanimID.EARTHBLAST_CASTING && cast.frame == 9;
      case AnimationID.HUMAN_CASTWAVE:
      case AnimationID.HUMAN_CASTWAVE_STAFF:
      case AnimationID.HUMAN_CASTWAVE_WALKMERGE:
      case AnimationID.HUMAN_CASTWAVE_STAFF_WALKMERGE:
        return cast.id >= SpotanimID.FIREWAVE_CASTING && cast.id <= SpotanimID.EARTHWAVE_CASTING && cast.frame == 13;
      case AnimationID.HUMAN_CAST_SURGE:
      case AnimationID.HUMAN_CAST_SURGE_WALKMERGE:
      case AnimationID.HUMAN_CAST_SURGE_FAST:
        return cast.id >= SpotanimID.WINDSURGE_CASTING && cast.frame == 9;
      default:
        return false;
    }
  }

  /** Place a local shot at the hand when the matching casting pose is present at launch. */
  static int fromHand(ReplayClip clip, ReplayMotion player, int time, int scene, int effect, float[] source) {
    if (!casting(effect - 1) || time < 0 || time > clip.duration || clip.sceneAt(time) != scene) return 90;
    int index = clip.arena.frameAt(time);
    if (index < 0) return 90;
    var frame = clip.arena.frames.get(index);
    if (time - frame.time > 400 || clip.sceneAt(frame.time) != scene) return 90;
    var sample = clip.frames.get(clip.frameAt(frame.time)).state;
    for (Impact cast : frame.snapshot.impacts) {
      if (!onCaster(cast, sample.actor) || travel(cast.id) != effect) continue;
      // Centre of the last visible cast frame for each of the three elemental models.
      boolean bolt = cast.id <= SpotanimID.EARTHBLAST_CASTING, wave = cast.id <= SpotanimID.EARTHWAVE_CASTING;
      float offset = (bolt ? 40 : wave ? 54 : 57) / 128f;
      double angle = player.observedYaw(time, clip.frames.get(clip.frameAt(time)).state.actor) * ReplayMotion.ANGLE;
      source[0] -= (float) Math.sin(angle) * offset;
      source[1] -= (float) Math.cos(angle) * offset;
      return cast.height + (bolt ? 87 : wave ? 125 : 38);
    }
    return 90;
  }

  static final class Path {
    final int start, end, effect, npc, member, impactHeight;
    Path(int start, int end, Impact cast, int npc, int member, int height) {
      this.start = start;
      this.end = end;
      this.effect = travel(cast.id);
      this.npc = npc;
      this.member = member;
      this.impactHeight = height;
    }
  }

  /** Don't mutate the recording, introduce damage or promote a splash to evidence of a PK. */
  static List<Path> recover(ReplayClip clip) {
    List<Path> result = new ArrayList<>();
    int last = -1000;
    for (var frame : clip.arena.frames) {
      if (frame.time - last < 600 || frame.snapshot.impacts.isEmpty()) continue;
      var state = clip.frames.get(clip.frameAt(frame.time)).state;
      if (!state.visible) continue;
      for (Impact cast : frame.snapshot.impacts) {
        if (!releasing(cast, state.actor)) continue;
        last = frame.time;
        if (recorded(clip, travel(cast.id), last)) break;
        Path path = match(clip, state.actor, cast, last);
        if (path != null) result.add(path);
        break;
      }
    }
    return result;
  }

  private static boolean recorded(ReplayClip clip, int effect, int release) {
    for (var frame : clip.frames) {
      var shot = frame.state.shot;
      if (shot != null && shot.outgoing && shot.id == effect
          && Math.abs(frame.time + shot.delay - release) <= 1100) return true;
    }
    for (var shot : clip.crowd.shots)
      if (shot.effect == effect && shot.target != ReplayCrowd.Shot.LOCAL
          && Math.abs(shot.time + shot.delay - release) <= 1100) return true;
    return false;
  }

  private static boolean facing(ActorData caster, ActorData target) {
    double angle = caster.yaw * ReplayMotion.ANGLE;
    double x = target.x - caster.x, y = target.y - caster.y;
    double distance = Math.hypot(x, y);
    return distance > 0 && distance <= 16 && -x * Math.sin(angle) - y * Math.cos(angle) >= distance * .85;
  }

  private static boolean impact(int effect, int frame, Impact cast) {
    return frame <= 5 && (effect == travel(cast.id) + 1 || effect == SpotanimID.FAILEDSPELL_IMPACT);
  }

  private static boolean continued(ReplayArena.Frame previous, ActorData actor, Impact current) {
    for (var old : previous.snapshot.impacts)
      if (old.id == current.id && old.frame <= current.frame && at(old, actor)) return true;
    return false;
  }

  private static boolean continued(ReplayCrowd.Frame previous, int key, ReplayPrecision.Spot current) {
    for (var member : previous.members) {
      if (member.key != key || member.actor.spots == null) continue;
      for (var old : member.actor.spots)
        if (old.id == current.id && old.frame <= current.frame) return true;
    }
    return false;
  }

  private static Path match(ReplayClip clip, ActorData caster, Impact cast, int start) {
    int scene = clip.sceneAt(start);
    int until = Math.min(clip.duration, start + 1800);
    var npc = clip.frames.get(clip.frameAt(start)).state.npc;
    Path match = null;
    if (npc != null && facing(caster, npc.actor)) {
      int id = ReplayImpacts.identity(npc);
      ActorData previous = npc.actor;
      for (int i = clip.arena.frameAt(start) + 1; i < clip.arena.frames.size(); i++) {
        var f = clip.arena.frames.get(i);
        if (f.time > until || clip.sceneAt(f.time) != scene) break;
        var state = clip.frames.get(clip.frameAt(f.time)).state;
        var target = state.npc;
        if (!state.visible || target == null || ReplayImpacts.identity(target) != id) break;
        for (Impact hit : f.snapshot.impacts) {
          if (f.time - start >= 60 && impact(hit.id, hit.frame, cast) && at(hit, target.actor)
              && !continued(clip.arena.frames.get(i-1), previous, hit)) {
            match = new Path(start, f.time, cast, id, -1, hit.height);
            break;
          }
        }
        if (match != null) break;
        previous = target.actor;
      }
    }
    int first = clip.crowd.frameAt(start);
    if (first < 0 || clip.sceneAt(clip.crowd.frames.get(first).time) != scene) return match;
    for (int i = first + 1; i < clip.crowd.frames.size(); i++) {
      var f = clip.crowd.frames.get(i);
      if (f.time > until || clip.sceneAt(f.time) != scene) break;
      if (f.time - start < 60) continue;
      for (var target : f.members) {
        if (target.model >= 0 || target.actor.spots == null) continue;
        for (var spot : target.actor.spots) {
          if (!impact(spot.id, spot.frame, cast) || continued(clip.crowd.frames.get(i-1), target.key, spot)) continue;
          for (var before : clip.crowd.frames.get(first).members) {
            if (before.key != target.key || before.model >= 0 || !facing(caster, before.actor)) continue;
            if (match != null && match.member != target.key) return null;
            if (match == null) match = new Path(start, f.time, cast, -1, target.key, spot.height);
          }
        }
      }
    }
    return match;
  }
}
