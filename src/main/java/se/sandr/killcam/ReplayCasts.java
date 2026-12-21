package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.SpotanimID;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayArena.Impact;

/** Connect the visible casting animation to a recorded or inferred flight. */
final class ReplayCasts {
  private ReplayCasts() {}

  // Each elemental spell has three consecutive cache entries: cast, travel, impact.
  static boolean casting(int id) {
    return group(id, SpotanimID.WINDSTRIKE_CASTING, SpotanimID.FIRESTRIKE_CASTING)
        || boltBlastOrWave(id)
        || group(id, SpotanimID.WINDSURGE_CASTING, SpotanimID.FIRESURGE_CASTING)
        || id >= SpotanimID.WINDSURGE_CASTING_FAST && id <= SpotanimID.FIRESURGE_CASTING_FAST
        || ReplayTrident.cast(id) != null;
  }

  private static int travel(int cast) {
    var trident = ReplayTrident.cast(cast);
    if (trident != null) return trident.travel;
    // The fast surge variants reuse the normal travel and impact models.
    return cast >= SpotanimID.WINDSURGE_CASTING_FAST
        ? SpotanimID.WINDSURGE_TRAVEL + 3 * (cast - SpotanimID.WINDSURGE_CASTING_FAST) : cast + 1;
  }

  private static boolean group(int id, int first, int last) {
    return id >= first && id <= last && (id - first) % 3 == 0;
  }

  private static boolean wave(int id) {
    return group(id, SpotanimID.FIREWAVE_CASTING, SpotanimID.EARTHWAVE_CASTING);
  }

  static boolean boltBlastOrWave(int id) {
    return group(id, SpotanimID.WINDBOLT_CASTING, SpotanimID.EARTHBLAST_CASTING) || wave(id);
  }

  static boolean at(Impact effect, ActorData actor) {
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
        // A trident continues to animate after release. Sampling can skip frame 3.
        if (ReplayTrident.cast(cast.id) != null) return cast.frame >= 3 && cast.frame <= 5;
        return wave(cast.id) && cast.frame == 13;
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
    boolean trident = ReplayTrident.projectile(effect);
    int fallback = ReplayTrident.launchHeight(effect);
    if ((!trident && !casting(effect - 1)) || time < 0 || time > clip.duration || clip.sceneAt(time) != scene)
      return fallback;
    int index = clip.arena.frameAt(time);
    if (index < 0) return fallback;
    var frame = clip.arena.frames.get(index);
    if (time - frame.time > 400 || clip.sceneAt(frame.time) != scene) return fallback;
    var sample = clip.frames.get(clip.frameAt(frame.time)).state;
    for (Impact cast : frame.snapshot.impacts) {
      if (!onCaster(cast, sample.actor) || travel(cast.id) != effect) continue;
      double angle = player.observedYaw(time, clip.frames.get(clip.frameAt(time)).state.actor) * ReplayMotion.ANGLE;
      if (trident) {
        // Measured centre of the casting particles in sequence 5460 at release.
        source[0] -= (float) (12 * (Math.cos(angle) + Math.sin(angle)) / 128);
        source[1] -= (float) (12 * (Math.cos(angle) - Math.sin(angle)) / 128);
        return cast.height + 227;
      }
      // Centre of the last visible cast frame for each of the three elemental models.
      boolean bolt = cast.id <= SpotanimID.EARTHBLAST_CASTING, wave = cast.id <= SpotanimID.EARTHWAVE_CASTING;
      float offset = (bolt ? 40 : wave ? 54 : 57) / 128f;
      source[0] -= (float) Math.sin(angle) * offset;
      source[1] -= (float) Math.cos(angle) * offset;
      return cast.height + (bolt ? 87 : wave ? 125 : 38);
    }
    return fallback;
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
      var release = clip.frames.get(clip.frameAt(frame.time));
      var state = release.state;
      if (!state.visible) continue;
      for (Impact cast : frame.snapshot.impacts) {
        if (frame.time == 0 && cast.frame > 3 && ReplayTrident.cast(cast.id) != null && at(cast, state.actor)) {
          var tail = ReplayTrident.cast(cast.id).inProgress(clip, cast);
          if (tail == null) continue;
          if (!recorded(clip, tail.effect, tail.start)) result.add(tail);
          last = 0;
          break;
        }
        if (!releasing(cast, state.actor)) continue;
        last = frame.time;
        boolean twin = boltBlastOrWave(cast.id) && ReplayTwinflame.equipped(clip, release);
        boolean observed = recorded(clip, travel(cast.id), last);
        if (observed && !twin) break;
        Path path = match(clip, state.actor, cast, last, twin);
        if (path == null) break;
        if (twin) ReplayTwinflame.restore(clip, cast, path, observed, result);
        else result.add(path);
        break;
      }
    }
    return result;
  }

  private static boolean recorded(ReplayClip clip, int effect, int release) {
    int scene = clip.sceneAt(release);
    for (var frame : clip.frames) {
      var shot = frame.state.shot;
      if (shot != null && shot.outgoing && shot.id == effect && clip.sceneAt(frame.time) == scene
          && sameRelease(frame.time + shot.delay, shot.duration, release)) return true;
    }
    for (var shot : clip.crowd.shots)
      if (shot.effect == effect && shot.target != ReplayCrowd.Shot.LOCAL && clip.sceneAt(shot.time) == scene
          && sameRelease(shot.time + shot.delay, shot.duration, release)) return true;
    return false;
  }

  static boolean sameRelease(int start, int duration, int release) {
    // At the clip boundary an existing flight can have a negative delay or be trimmed to time zero.
    return release < 0 ? start <= 0 && start + duration > 0 : Math.abs(start - release) <= 1100;
  }

  private static boolean facing(ActorData caster, ActorData target) {
    double angle = caster.yaw * ReplayMotion.ANGLE;
    double x = target.x - caster.x, y = target.y - caster.y;
    double distance = Math.hypot(x, y);
    return distance > 0 && distance <= 16 && -x * Math.sin(angle) - y * Math.cos(angle) >= distance * .85;
  }

  private static boolean distant(ActorData caster, ActorData target) {
    return Math.max(Math.abs(target.x - caster.x), Math.abs(target.y - caster.y)) >= 8;
  }

  private static boolean impact(int effect, int frame, Impact cast) {
    var trident = ReplayTrident.cast(cast.id);
    int expected = trident == null ? travel(cast.id) + 1 : trident.impact;
    return frame <= 5 && (effect == expected || effect == SpotanimID.FAILEDSPELL_IMPACT);
  }

  private static int impactHeight(Impact cast, int effect, int height) {
    // Both trident impact meshes have their centre 144 units above their origin.
    return ReplayTrident.cast(cast.id) == null ? height : ReplayTrident.impactHeight(effect, height);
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

  // Arena snapshots can skip a target switch and back between release and impact.
  static boolean sameNpc(ReplayClip clip, int start, int end, int id) {
    for (int i = clip.frameAt(start) + 1; i < clip.frames.size(); i++) {
      var frame = clip.frames.get(i);
      if (frame.time > end) break;
      var npc = frame.state.npc;
      if (!frame.state.visible || npc == null || ReplayImpacts.identity(npc) != id) return false;
    }
    return true;
  }

  private static Path match(ReplayClip clip, ActorData caster, Impact cast, int start, boolean twin) {
    int scene = clip.sceneAt(start);
    int until = Math.min(clip.duration, start + (ReplayTrident.cast(cast.id) == null ? 1800 : 2100));
    var npc = clip.frames.get(clip.frameAt(start)).state.npc;
    Path match = null;
    if (npc != null && facing(caster, npc.actor)) {
      int id = ReplayImpacts.identity(npc);
      // A distant wave or Twinflame echo can arrive a tick later. Only accept a single fresh
      // impact of the right element on the original NPC during that extra tick.
      int npcUntil = (wave(cast.id) || twin) && distant(caster, npc.actor) ? start + 2400 : until;
      ActorData previous = npc.actor;
      for (int i = clip.arena.frameAt(start) + 1; i < clip.arena.frames.size(); i++) {
        var f = clip.arena.frames.get(i);
        if (f.time > npcUntil || clip.sceneAt(f.time) != scene) break;
        var state = clip.frames.get(clip.frameAt(f.time)).state;
        var target = state.npc;
        if (!state.visible || target == null || ReplayImpacts.identity(target) != id) break;
        boolean late = f.time > until;
        for (Impact hit : f.snapshot.impacts) {
          if (late && hit.id != cast.id + 2) continue;
          if (f.time - start >= 60 && impact(hit.id, hit.frame, cast) && at(hit, target.actor)
              && !continued(clip.arena.frames.get(i-1), previous, hit)) {
            if (match != null || late && !sameNpc(clip, start, f.time, id)) return null;
            match = new Path(start, f.time, cast, id, -1, impactHeight(cast, hit.id, hit.height));
            if (!late) break;
          }
        }
        if (match != null && !late) break;
        previous = target.actor;
      }
    }
    int first = clip.crowd.frameAt(start);
    if (first < 0 || clip.sceneAt(clip.crowd.frames.get(first).time) != scene) return match;
    // Include competing player targets when checking a late NPC impact.
    int playerUntil = twin || match != null && match.end > until ? start + 2400 : until;
    for (int i = first + 1; i < clip.crowd.frames.size(); i++) {
      var f = clip.crowd.frames.get(i);
      if (f.time > playerUntil || clip.sceneAt(f.time) != scene) break;
      if (f.time - start < 60) continue;
      for (var target : f.members) {
        if (target.model >= 0 || target.actor.spots == null) continue;
        for (var spot : target.actor.spots) {
          if (!impact(spot.id, spot.frame, cast) || continued(clip.crowd.frames.get(i-1), target.key, spot)) continue;
          for (var before : clip.crowd.frames.get(first).members) {
            if (before.key != target.key || before.model >= 0 || !facing(caster, before.actor)) continue;
            if (f.time > until && match == null && (spot.id != cast.id + 2 || !distant(caster, before.actor)
                || !ReplayTwinflame.samePlayer(clip, start, f.time, target.key))) continue;
            if (match != null && match.member != target.key) return null;
            if (match == null) match = new Path(start, f.time, cast, -1, target.key,
                impactHeight(cast, spot.id, spot.height));
          }
        }
      }
    }
    return match;
  }
}
