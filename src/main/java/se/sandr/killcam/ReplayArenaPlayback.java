package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Perspective;
import se.sandr.killcam.ReplayArena.Floor;
import se.sandr.killcam.ReplayArena.Frame;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;
import se.sandr.killcam.ReplayArena.Tornado;

/** Resolves the cached models for the recorded states and draws them at the observed positions. */
final class ReplayArenaPlayback {
  private static final int MESH_START = 2 << 20;
  private final ReplayClip clip;
  private final Map<Integer, CacheRequest.Prop> floorModels = new LinkedHashMap<>();
  private final Map<List<Integer>, CacheRequest.Pose> tornadoModels = new LinkedHashMap<>();
  private final Map<Long, CacheRequest.Effect> impactModels = new LinkedHashMap<>();
  private final Map<List<Integer>, CacheRequest.Prop> objectModels = new LinkedHashMap<>();
  private final Map<List<Floor>, Map<Integer, Floor>> floorByTile = new IdentityHashMap<>();
  private final Map<List<Prop>, Map<PropKey, List<Prop>>> objectsByTile = new IdentityHashMap<>();

  ReplayArenaPlayback(ReplayClip clip) {
    this.clip = clip;
    for (Frame frame : clip.arena.frames) {
      for (Floor floor : frame.snapshot.floor) {
        floorModels.computeIfAbsent(floorKey(floor), key ->
            new CacheRequest.Prop(MESH_START + floorModels.size(), floor.id, floor.type));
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
            objectModels.computeIfAbsent(objectKey(prop), key -> new CacheRequest.Prop(
                (3 << 20) + objectModels.size(), prop.model, prop.key.type, prop.sequence, prop.frame));
          }
        }
        return tiles;
      });
      for (Tornado tornado : frame.snapshot.tornadoes) {
        tornadoModels.computeIfAbsent(tornadoKey(tornado), key -> {
          CacheRequest.Pose pose = new CacheRequest.Pose();
          pose.id = MESH_START + (1 << 10) + tornadoModels.size();
          pose.look = -1;
          pose.npc = tornado.id;
          pose.seq = tornado.sequence;
          pose.frame = tornado.frame;
          pose.observed = true;
          return pose;
        });
      }
      for (Impact impact : frame.snapshot.impacts) {
        impactModels.computeIfAbsent(impactKey(impact), key -> {
          CacheRequest.Effect effect = new CacheRequest.Effect();
          effect.id = MESH_START + (1 << 16) + impactModels.size();
          effect.spot = impact.id;
          effect.frame = impact.frame;
          return effect;
        });
      }
    }
  }

  void assets(CacheRequest request) {
    if (clip.arena.frames.isEmpty()) return;
    List<CacheRequest.Prop> props = new ArrayList<>(floorModels.values());
    props.addAll(objectModels.values());
    request.props = props.toArray(new CacheRequest.Prop[0]);
    List<CacheRequest.Pose> poses = new ArrayList<>(List.of(request.poses));
    poses.addAll(tornadoModels.values());
    request.poses = poses.toArray(new CacheRequest.Pose[0]);
    List<CacheRequest.Effect> effects = new ArrayList<>(List.of(request.effects));
    effects.addAll(impactModels.values());
    request.effects = effects.toArray(new CacheRequest.Effect[0]);
  }

  Frame frameAt(int time, int scene) {
    int index = clip.arena.frameAt(time);
    if (index < 0) return null;
    Frame frame = clip.arena.frames.get(index);
    return clip.sceneAt(frame.time) == scene ? frame : null;
  }

  boolean replaces(Frame frame, ReplayLand.TerrainProp prop, Map<Integer, ReplayMesh> meshes) {
    if (frame == null) return false;
    List<Prop> objects = prop.below ? null : objectsByTile.get(frame.snapshot.props).get(prop.key);
    if (objects != null) {
      for (Prop object : objects) {
        if (object.model < 0 || meshes.containsKey(objectModels.get(objectKey(object)).mesh)) return true;
      }
    }
    if (!ReplayArena.gauntletFloor(prop.key.id)) return false;
    Floor floor = floorByTile.get(frame.snapshot.floor).get(tileKey((int) prop.x, (int) prop.y));
    return floor != null && meshes.containsKey(floorModels.get(floorKey(floor)).mesh);
  }

  void objects(Frame frame, ReplayRaster raster, ReplayClip.Location location, Map<Integer, ReplayMesh> meshes,
      Map<Integer, ReplayMesh.Texture> textures, float[][] subject, boolean decorations, Set<Integer> occludedTiles) {
    if (frame == null) return;
    for (Prop prop : frame.snapshot.props) {
      if (prop.model < 0 || prop.key.wallDecoration() != decorations
          || decorations && occludedTiles.contains(prop.key.tile())) continue;
      ReplayMesh mesh = meshes.get(objectModels.get(objectKey(prop)).mesh);
      if (mesh != null) {
        boolean hidden = raster.scenery(mesh, textures, tileX(prop.x, location), tileY(prop.y, location),
            prop.height, prop.yaw, subject);
        if (hidden && !decorations) occludedTiles.add(prop.key.tile());
      }
    }
  }

  void floor(Frame frame, ReplayRaster raster, ReplayGround ground, ReplayClip.Location location,
      Map<Integer, ReplayMesh> meshes, Map<Integer, ReplayMesh.Texture> textures) {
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
      ReplayClip.Location location, Map<Integer, ReplayMesh> meshes, Map<Integer, ReplayMesh.Texture> textures) {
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
    for (Impact impact : frame.snapshot.impacts) {
      ReplayMesh mesh = meshes.get(impactModels.get(impactKey(impact)).id);
      if (mesh == null) continue;
      float x = tileX(impact.x, location), y = tileY(impact.y, location);
      raster.mesh(mesh, null, 0, textures, x, y, height(ground, x, y) + impact.height, 0, 0);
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

  private static float tileX(float local, ReplayClip.Location location) {
    return local / Perspective.LOCAL_TILE_SIZE - location.x + ReplayGround.RADIUS;
  }

  private static float tileY(float local, ReplayClip.Location location) {
    return local / Perspective.LOCAL_TILE_SIZE - location.y + ReplayGround.RADIUS;
  }

  private static float height(ReplayGround ground, float x, float y) {
    return ground == null ? 0 : ground.height(x, y);
  }
}
