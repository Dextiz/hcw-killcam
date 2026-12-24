package se.sandr.killcam;

import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpotanimID;
import se.sandr.killcam.ReplayArena.Impact;

/** A trident's cast, projectile and impact are not necessarily consecutive spot animations. */
enum ReplayTrident {
  SEAS(SpotanimID.SLAYER_TOTS_CASTING, SpotanimID.SLAYER_TOTS_PROJECTILE, SpotanimID.SLAYER_TOTS_IMPACT),
  SWAMP(SpotanimID.TOXIC_TOTS_CASTING, SpotanimID.TOXIC_TOTS_PROJECTILE, SpotanimID.TOXIC_TOTS_IMPACT),
  SEAS_ORN(SpotanimID.SLAYER_TOTS_CASTING_ORN_LEAGUES6, SpotanimID.SLAYER_TOTS_PROJECTILE_ORN_LEAGUES6,
      SpotanimID.SLAYER_TOTS_IMPACT_ORN_LEAGUES6),
  SWAMP_ORN(SpotanimID.TOXIC_TOTS_CASTING_ORN_LEAGUES6, SpotanimID.TOXIC_TOTS_PROJECTILE_ORN_LEAGUES6,
      SpotanimID.TOXIC_TOTS_IMPACT_ORN_LEAGUES6);

  final int cast, travel, impact;
  private static final ReplayTrident[] TYPES = values();
  // All four travel effects loop eight poses, each lasting five client cycles.
  static final int POSE_MS = 100, LOOP_MS = 8 * POSE_MS;

  ReplayTrident(int cast, int travel, int impact) {
    this.cast = cast;
    this.travel = travel;
    this.impact = impact;
  }

  static ReplayTrident cast(int id) {
    for (var type : TYPES) if (type.cast == id) return type;
    return null;
  }

  static boolean projectile(int id) {
    return id == SEAS.travel || id == SWAMP.travel || id == SEAS_ORN.travel || id == SWAMP_ORN.travel;
  }

  static int launchHeight(int effect) {
    return projectile(effect) ? 280 : 90;
  }

  static int impactHeight(int effect, int height) {
    return effect == SpotanimID.FAILEDSPELL_IMPACT ? height : height + 144;
  }

  // A recorded flight owns its timing. Only adjust the orb's centre to a nearby impact on its target.
  static int arrivalHeight(ReplayClip clip, int effect, int scene, int time, float[] target, int member) {
    if (!projectile(effect)) return 90;
    int expected = -1;
    for (var type : TYPES) if (type.travel == effect) expected = type.impact;
    int from = time - 120, until = time + 120;
    if (member >= 0) {
      for (int i = Math.max(0, clip.crowd.frameAt(from)); i < clip.crowd.frames.size(); i++) {
        var frame = clip.crowd.frames.get(i);
        if (frame.time > until) break;
        if (frame.time < from || clip.sceneAt(frame.time) != scene) continue;
        for (var actor : frame.members) {
          if (actor.key != member || actor.actor.spots == null) continue;
          for (var hit : actor.actor.spots) {
            if (hit.frame <= 5 && (hit.id == expected || hit.id == SpotanimID.FAILEDSPELL_IMPACT))
              return impactHeight(hit.id, hit.height);
          }
        }
      }
    }
    var location = clip.location(scene);
    float x = (target[0] + location.x - ReplayGround.RADIUS) * 128;
    float y = (target[1] + location.y - ReplayGround.RADIUS) * 128;
    for (int i = Math.max(0, clip.arena.frameAt(from)); i < clip.arena.frames.size(); i++) {
      var frame = clip.arena.frames.get(i);
      if (frame.time > until) break;
      if (frame.time < from || clip.sceneAt(frame.time) != scene) continue;
      for (var hit : frame.snapshot.impacts) {
        if (hit.frame <= 5 && (hit.id == expected || hit.id == SpotanimID.FAILEDSPELL_IMPACT)
            && Math.abs(hit.x - x) <= 48 && Math.abs(hit.y - y) <= 48)
          return impactHeight(hit.id, hit.height);
      }
    }
    return 236; // Normal trident hit at height 92, plus the offset of the impact mesh.
  }

  private boolean equipped(int item) {
    switch (this) {
      case SEAS:
        return item == ItemID.TOTS || item == ItemID.TOTS_CHARGED || item == ItemID.TOTS_I_CHARGED;
      case SWAMP:
        return item == ItemID.TOXIC_TOTS_CHARGED || item == ItemID.TOXIC_TOTS_I_CHARGED;
      case SEAS_ORN:
        return item == ItemID.TOTS_ORN || item == ItemID.TOTS_CHARGED_ORN || item == ItemID.TOTS_I_CHARGED_ORN;
      case SWAMP_ORN:
        return item == ItemID.TOXIC_TOTS_CHARGED_ORN || item == ItemID.TOXIC_TOTS_I_CHARGED_ORN;
      default:
        return false;
    }
  }

  // At the clip boundary the caster can already have turned away. Only restore a tail
  // with the matching weapon, lingering cast and a new trident-specific impact on the same NPC.
  ReplayFlightIndex.Event inProgress(ReplayClip clip, Impact cast) {
    var first = clip.frames.get(clip.frameAt(0));
    if (clip.availableFrom != 0 || first.state.npc == null || cast.frame < 4 || cast.frame > 18
        || first.look < 0 || first.look >= clip.looks.size()) return null;
    var actor = first.state.actor;
    var target = first.state.npc.actor;
    if (Math.hypot(target.x - actor.x, target.y - actor.y) > 16) return null;
    int[] slots = clip.looks.get(first.look).slots;
    if (slots.length <= 3 || !equipped(slots[3] - PlayerComposition.ITEM_OFFSET)) return null;
    // Sequence 5460 holds frame 0 for 15 cycles and then advances every 5 cycles.
    int age = (cast.frame - 3) * 100;
    int id = ReplayImpacts.identity(first.state.npc);
    for (var frame : clip.arena.frames) {
      if (frame.time + age > 2100 || clip.sceneAt(frame.time) != 0) break;
      var state = clip.frames.get(clip.frameAt(frame.time)).state;
      if (!state.visible || state.npc == null || ReplayImpacts.identity(state.npc) != id) break;
      for (var hit : frame.snapshot.impacts) {
        if (hit.id != impact || !ReplayCasts.at(hit, state.npc.actor)) continue;
        if (frame.time == 0 || hit.frame > 2) return null;
        return ReplayFlightIndex.Event.cast(clip, -age, frame.time, cast, id, -1, impactHeight(hit.id, hit.height));
      }
    }
    return null;
  }

  // The travelling sphere's centre is about (-10,-188,-16) in model space.
  // Undo the rotated offset once per draw so pitch cannot swing the orb away from its path.
  static void alignMesh(float[] pose) {
    double yaw = pose[3] * ReplayMotion.ANGLE, pitch = pose[4];
    double sin = Math.sin(yaw), cos = Math.cos(yaw);
    double forward = 16 * Math.cos(pitch) + 188 * Math.sin(pitch);
    pose[0] += (float) ((10 * cos + forward * sin) / 128);
    pose[1] += (float) ((forward * cos - 10 * sin) / 128);
    pose[2] += (float) (16 * Math.sin(pitch) - 188 * Math.cos(pitch));
  }
}
