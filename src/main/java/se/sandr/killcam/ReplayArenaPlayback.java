package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Perspective;
import se.sandr.killcam.CacheRequest.Effect;
import se.sandr.killcam.CacheRequest.Pose;
import se.sandr.killcam.ReplayArena.Floor;
import se.sandr.killcam.ReplayArena.Frame;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;
import se.sandr.killcam.ReplayArena.Tornado;
import se.sandr.killcam.ReplayClip.Location;
import se.sandr.killcam.ReplayMesh.Texture;

final class ReplayArenaPlayback {
  private final ReplayClip clip;
  private final Map<Integer, Effect> crowdEffects = new LinkedHashMap<>();

  ReplayMesh actorEffect(ReplayPrecision.Spot spot, Map<Integer, ReplayMesh> meshes) {
    var effect = crowdEffects.get(spot.id << 16 | spot.frame);
    return effect == null ? null : meshes.get(effect.id);
  }

  void actorEffects(ReplayPrecision.Spot[] spots, ReplayBows bows, int time, ReplayRaster raster,
      Map<Integer, ReplayMesh> meshes, Map<Integer, Texture> textures, float x, float y, float z, float yaw) {
    if (spots == null) return;
    for (var spot : spots) {
      if (bows.released(spot, time)) continue;
      ReplayMesh mesh = actorEffect(spot, meshes);
      if (mesh != null) raster.mesh(mesh, null, 0, textures, x, y, z + spot.height, yaw, 0);
    }
  }
  private final Map<Integer, CacheRequest.Prop> floorModels = new LinkedHashMap<>();
  private final Map<List<Integer>, Pose> tornadoModels = new LinkedHashMap<>();
  private final Map<Long, Effect> impactModels = new LinkedHashMap<>();
  private final Map<List<Integer>, CacheRequest.Prop> objectModels = new LinkedHashMap<>();
  private final Map<Integer, CacheRequest.Prop> firstOlmPose = new LinkedHashMap<>();
  private final Map<List<Floor>, Map<Integer, Floor>> floorByTile = new IdentityHashMap<>();
  private final Map<List<Prop>, Map<PropKey, List<Prop>>> objectsByTile = new IdentityHashMap<>();

  ReplayArenaPlayback(ReplayClip clip) {
    this.clip = clip;
    var priority = new ArrayList<>(clip.crowd.frames);
    priority.sort(java.util.Comparator.comparingInt(f -> Math.abs(f.time - clip.eventTime())));
    for (var frame : priority)
      for (var member : frame.members)
        if (member.actor.spots != null)
          for (var spot : member.actor.spots) {
            if (crowdEffects.size() >= 256) break;
            int id = spot.id << 16 | spot.frame;
            crowdEffects.computeIfAbsent(id, k ->
                Effect.observed(ReplayMeshId.SPOT.key(crowdEffects.size()), spot.id, spot.frame));
          }
    for (Frame frame : clip.arena.frames) {
      for (Floor floor : frame.snapshot.floor) {
        floorModels.computeIfAbsent(floorKey(floor), key ->
            new CacheRequest.Prop(ReplayMeshId.FLOOR.key(floorModels.size()), floor.id, floor.type));
      }
      floorByTile.computeIfAbsent(frame.snapshot.floor, floors -> {
        Map<Integer, Floor> tiles = new HashMap<>();
        for (Floor floor : floors) tiles.put(tileKey(floor.x, floor.y), floor);
        return tiles;
      });
      objectsByTile.computeIfAbsent(frame.snapshot.props, props -> {
        Map<PropKey, List<Prop>> tiles = new HashMap<>();
        for (Prop prop : props) {
          tiles.computeIfAbsent(prop.key, key -> new ArrayList<>()).add(prop);
          if (prop.model >= 0) {
            CacheRequest.Prop asset = objectModels.computeIfAbsent(objectKey(prop), key -> new CacheRequest.Prop(
                ReplayMeshId.OBJECT.key(objectModels.size()), prop.model, prop.key.type, prop.sequence, prop.frame));
            if (ReplayOlm.object(prop.model) != null) firstOlmPose.putIfAbsent(prop.model, asset);
          }
        }
        return tiles;
      });
      for (Tornado tornado : frame.snapshot.tornadoes) {
        tornadoModels.computeIfAbsent(tornadoKey(tornado), key -> {
          Pose pose = new Pose();
          pose.id = ReplayMeshId.TORNADO.key(tornadoModels.size());
          pose.look = -1;
          pose.npc = tornado.id;
          pose.seq = tornado.sequence;
          pose.frame = tornado.frame;
          pose.observed = true;
          return pose;
        });
      }
      for (Impact impact : frame.snapshot.impacts) {
        impactModels.computeIfAbsent(impactKey(impact), key ->
            Effect.observed(ReplayMeshId.IMPACT.key(impactModels.size()), impact.id, impact.frame));
      }
    }
  }

  void assets(CacheRequest request) {
    if (clip.arena.frames.isEmpty() && crowdEffects.isEmpty()) return;
    List<CacheRequest.Prop> props = new ArrayList<>(firstOlmPose.values());
    props.addAll(floorModels.values());
    for (CacheRequest.Prop model : objectModels.values())
      if (firstOlmPose.get(model.object) != model) props.add(model);
    request.props = props.toArray(new CacheRequest.Prop[0]);
    List<Pose> poses = new ArrayList<>(List.of(request.poses));
    poses.addAll(tornadoModels.values());
    request.poses = poses.toArray(new Pose[0]);
    List<Effect> effects = new ArrayList<>(List.of(request.effects));
    effects.addAll(impactModels.values());
    effects.addAll(crowdEffects.values());
    request.effects = effects.toArray(new Effect[0]);
  }

  Frame frameAt(int time, int scene) {
    int index = clip.arena.frameAt(time);
    if (index < 0) return null;
    Frame frame = clip.arena.frames.get(index);
    return clip.sceneAt(frame.time) == scene ? frame : null;
  }

  private ReplayMesh objectMesh(Prop prop, Map<Integer, ReplayMesh> meshes) {
    ReplayMesh mesh = meshes.get(objectModels.get(objectKey(prop)).mesh);
    if (mesh != null || firstOlmPose.isEmpty()) return mesh;
    CacheRequest.Prop first = firstOlmPose.get(prop.model);
    return first == null ? null : meshes.get(first.mesh);
  }

  ReplayMesh olmMesh(Frame frame, int npc, Map<Integer, ReplayMesh> meshes) {
    if (frame == null || firstOlmPose.isEmpty()) return null;
    ReplayOlm part = ReplayOlm.target(npc);
    if (part != null) {
      for (Prop prop : frame.snapshot.props)
        if (ReplayOlm.object(prop.model) == part) return objectMesh(prop, meshes);
    }
    return null;
  }

  boolean replaces(Frame frame, ReplayLand.TerrainProp prop, Map<Integer, ReplayMesh> meshes) {
    if (frame == null) return false;
    List<Prop> objects = prop.below ? null : objectsByTile.get(frame.snapshot.props).get(prop.key);
    if (objects != null) {
      for (Prop object : objects) {
        if (object.model < 0 || objectMesh(object, meshes) != null) return true;
      }
    }
    if (!prop.below && !firstOlmPose.isEmpty()) {
      ReplayOlm cave = ReplayOlm.cave(prop.key.id);
      if (cave != null) {
        for (Prop object : frame.snapshot.props)
          if (ReplayOlm.object(object.model) == cave && object.key.tile() == prop.key.tile()
              && objectMesh(object, meshes) != null) return true;
      }
    }
    if (!ReplayArena.gauntletFloor(prop.key.id)) return false;
    Floor floor = floorByTile.get(frame.snapshot.floor).get(tileKey((int) prop.x, (int) prop.y));
    return floor != null && meshes.containsKey(floorModels.get(floorKey(floor)).mesh);
  }

  void objects(Frame frame, ReplayRaster raster, Location location, Map<Integer, ReplayMesh> meshes,
      Map<Integer, Texture> textures, float[][] subject, boolean decorations, Set<Integer> occludedTiles) {
    if (frame == null) return;
    for (Prop prop : frame.snapshot.props) {
      if (prop.model < 0 || prop.key.wallDecoration() != decorations
          || decorations && occludedTiles.contains(prop.key.tile())) continue;
      ReplayMesh mesh = objectMesh(prop, meshes);
      if (mesh != null) {
        float x = tileX(prop.x, location), y = tileY(prop.y, location);
        ReplayOlm part = ReplayOlm.object(prop.model);
        if (part != null) {
          raster.targets.actor(part.npc, part.label, x, y);
          raster.mesh(mesh, null, 0, textures, x, y, prop.height, prop.yaw, 0);
          raster.targets.current = 0;
          continue;
        }
        boolean hidden = raster.scenery(mesh, textures, x, y, prop.height, prop.yaw, subject);
        if (hidden && !decorations) occludedTiles.add(prop.key.tile());
      }
    }
  }

  void floor(Frame frame, ReplayRaster raster, ReplayGround ground, Location location,
      Map<Integer, ReplayMesh> meshes, Map<Integer, Texture> textures) {
    if (frame == null || ground == null) return;
    for (Floor floor : frame.snapshot.floor) {
      ReplayMesh mesh = meshes.get(floorModels.get(floorKey(floor)).mesh);
      if (mesh == null) continue;
      float x = floor.x + .5f - location.x + ReplayGround.RADIUS;
      float y = floor.y + .5f - location.y + ReplayGround.RADIUS;
      raster.mesh(mesh, null, 0, textures, x, y, ground.height(x, y) + 1, floor.yaw, 0);
    }
  }

  void actorsAndImpacts(Frame frame, int time, int scene, ReplayRaster raster, ReplayGround ground,
      Location location, Map<Integer, ReplayMesh> meshes, Map<Integer, Texture> textures,
        float[] player, float playerYaw, float[] opponent, float opponentYaw) {
    if (frame == null) return;
    int index = clip.arena.frameAt(time) + 1;
    Frame next = index < clip.arena.frames.size() ? clip.arena.frames.get(index) : null;
    if (next != null && (clip.sceneAt(next.time) != scene || next.time - frame.time > 160)) next = null;
    for (Tornado tornado : frame.snapshot.tornadoes) {
      ReplayMesh mesh = meshes.get(tornadoModels.get(tornadoKey(tornado)).id);
      if (mesh == null) continue;
      float x = tornado.x, y = tornado.y, yaw = tornado.yaw, t = 0;
      ReplayMesh tween = null;
      Tornado later = next == null ? null : matching(next, tornado);
      if (later != null && Math.abs(later.x - x) <= 128 && Math.abs(later.y - y) <= 128) {
        t = (float) (time - frame.time) / (next.time - frame.time);
        x = ReplayMotion.mix(x, later.x, t);
        y = ReplayMotion.mix(y, later.y, t);
        yaw = ReplayMotion.angle(yaw, later.yaw, t);
        if (later.sequence == tornado.sequence) {
          ReplayMesh candidate = meshes.get(tornadoModels.get(tornadoKey(later)).id);
          if (mesh.compatible(candidate)) tween = candidate;
        }
      }
      x = tileX(x, location);
      y = tileY(y, location);
      raster.mesh(mesh, tween, t, textures, x, y, height(ground, x, y), yaw, 0);
    }
    if (frame.snapshot.impacts.isEmpty()) return;
    var observed = clip.frames.get(clip.frameAt(frame.time)).state;
    var current = clip.frames.get(clip.frameAt(time)).state;
    for (Impact impact : frame.snapshot.impacts) {
      ReplayMesh mesh = meshes.get(impactModels.get(impactKey(impact)).id);
      if (mesh == null) continue;
      float x = tileX(impact.x, location), y = tileY(impact.y, location);
      float yaw = 0;
      boolean held = ReplayLaunch.held(impact.id) || ReplayCasts.casting(impact.id);
      boolean local = held && ReplayCasts.at(impact, observed.actor);
      boolean npc = held && observed.npc != null && ReplayCasts.at(impact, observed.npc.actor);
      if (local && !npc) {
        if (player == null) continue;
        x = player[0];
        y = player[1];
        yaw = playerYaw;
      } else if (npc && !local) {
        if (opponent == null || current.npc == null ||
            !ReplayImpacts.same(current.npc, observed.npc)) continue;
        x = opponent[0];
        y = opponent[1];
        yaw = opponentYaw;
      }
      raster.mesh(mesh, null, 0, textures, x, y, height(ground, x, y) + impact.height, yaw, 0);
    }
  }

  private static Tornado matching(Frame frame, Tornado tornado) {
    for (Tornado later : frame.snapshot.tornadoes) {
      if (later.index == tornado.index && later.id == tornado.id) return later;
    }
    return null;
  }

  private static int tileKey(int x, int y) { return x << 14 | y; }
  private static int floorKey(Floor floor) { return floor.id << 5 | floor.type; }
  private static List<Integer> tornadoKey(Tornado tornado) { return List.of(tornado.id, tornado.sequence, tornado.frame); }
  private static long impactKey(Impact impact) { return (long) impact.id << 16 | impact.frame; }

  private static List<Integer> objectKey(Prop prop) {
    return List.of(prop.model, prop.key.type, prop.sequence, prop.frame);
  }

  private static float tileX(float local, Location location) {
    return local / Perspective.LOCAL_TILE_SIZE - location.x + ReplayGround.RADIUS;
  }

  private static float tileY(float local, Location location) {
    return local / Perspective.LOCAL_TILE_SIZE - location.y + ReplayGround.RADIUS;
  }

  private static float height(ReplayGround ground, float x, float y) {
    return ground == null ? 0 : ground.height(x, y);
  }
}
