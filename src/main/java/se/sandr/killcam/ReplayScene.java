package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.ShotData;
import static se.sandr.killcam.ReplayMotion.angle;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

final class ReplayScene {
  private static final int POSE_STEP = 40;
  static final int CROWD_MESH_START = 1 << 20;
  final ReplayClip clip;
  final ReplayGround[] ground;
  final Map<Integer, ReplayMesh> meshes = new HashMap<>();
  final Map<Integer, ReplayMesh.Texture> textures = new HashMap<>();
  final Map<Integer, ReplayDecoration.Sprite> sprites = new HashMap<>();
  final Map<Integer, ReplaySprites.Style> hitsplats = new HashMap<>();
  double brightness = ReplayRaster.DEFAULT_BRIGHTNESS;
  private final Map<Integer, CacheRequest.Effect> effects = new LinkedHashMap<>();
  private final List<ReplayMotion.Flight> flights = new ArrayList<>();
  private final int[] poseTimes;
  private final int[][] crowdMeshes;
  private final int[] primaryMeshes;
  private final ReplayMotion player, opponent;
  private final ReplayArenaPlayback arenaPlayback;

  ReplayScene(ReplayClip clip) {
    this.clip = clip;
    arenaPlayback = new ReplayArenaPlayback(clip);
    player = new ReplayMotion(clip, false);
    opponent = new ReplayMotion(clip, true);
    ground = new ReplayGround[clip.sceneChanges.size() + 1];
    Set<Integer> times = new TreeSet<>();
    for (int t = 0; t <= clip.duration; t += POSE_STEP) times.add(t);
    for (ReplayClip.Overheads event : clip.overheads) times.add(event.time);
    for (ReplayClip.Frame frame : clip.frames) {
      times.add(frame.time);
      ShotData shot = frame.state.shot;
      if (shot != null && shot.id >= 0) addEffect(shot.id, shot.duration);
    }
    for (ReplayCrowd.Shot shot : clip.crowd.shots) addEffect(shot.effect, shot.duration);
    player.addPoseTimes(times);
    opponent.addPoseTimes(times);
    poseTimes = times.stream().mapToInt(Integer::intValue).toArray();
    primaryMeshes = new int[poseTimes.length * 2];
    for (int i = 0; i < primaryMeshes.length; i++) primaryMeshes[i] = i;
    crowdMeshes = new int[clip.crowd.frames.size()][];
  }

  private void addEffect(int spot, int duration) {
    for (int age = 0; age <= duration && effects.size() < 1024; age += ReplayMotion.EFFECT_STEP) {
      int key = effectKey(spot, age);
      if (effects.containsKey(key)) continue;
      CacheRequest.Effect effect = new CacheRequest.Effect();
      effect.id = -1 - effects.size();
      effect.spot = spot;
      effect.elapsed = age;
      effects.put(key, effect);
    }
  }

  CacheRequest assets() {
    CacheRequest request = new CacheRequest();
    request.revision = clip.revision;
    request.looks = clip.looks.toArray(new CacheRequest.Look[0]);
    request.maps = new CacheRequest.TerrainMap[ground.length];
    for (int i = 0; i < ground.length; i++) request.maps[i] = map(clip.location(i));
    request.effects = effects.values().toArray(new CacheRequest.Effect[0]);
    Set<Integer> hitIds = new TreeSet<>(), iconIds = new TreeSet<>();
    for (ReplayClip.Frame frame : clip.frames) {
      if (frame.state.hit != null) hitIds.add(ReplayClip.hitsplatId(frame.state.hit));
    }
    for (ReplayClip.Overheads event : clip.overheads) {
      for (int[] icon : event.icons.player) iconIds.add(icon[0] << 8 | icon[1]);
      for (int[] icon : event.icons.npc) iconIds.add(icon[0] << 8 | icon[1]);
    }
    request.hitsplats = hitIds.stream().mapToInt(Integer::intValue).toArray();
    request.overhead_sprites = iconIds.stream().map(icon -> new int[] {icon >>> 8, icon & 255})
        .toArray(int[][]::new);
    request.poses = poses();
    arenaPlayback.assets(request);
    return request;
  }

  private CacheRequest.Pose[] poses() {
    List<CacheRequest.Pose> result = new ArrayList<>();
    Map<List<Integer>, Integer> shared = new HashMap<>();
    int[][] starts = new int[clip.frames.size()][2];
    for (int i = 0; i < starts.length; i++) {
      ReplayClip.Frame current = clip.frames.get(i);
      starts[i][0] = starts[i][1] = current.time;
      if (i == 0) continue;
      ReplayClip.Frame previous = clip.frames.get(i - 1);
      if (!current.state.visible || !previous.state.visible || current.time - previous.time > 620
          || clip.sceneAt(current.time) != clip.sceneAt(previous.time)) continue;
      if (samePose(current.state.actor, previous.state.actor)) starts[i][0] = starts[i - 1][0];
      NpcData a = current.state.npc, b = previous.state.npc;
      if (sameNpc(a, b) && a.actor.frame == b.actor.frame) starts[i][1] = starts[i - 1][1];
    }
    for (int i = 0; i < poseTimes.length; i++) {
      int t = poseTimes[i], index = clip.frameAt(t);
      ReplayClip.Frame frame = clip.frames.get(index);
      if (!frame.state.visible) continue;
      ReplayClip.Frame next = index + 1 < clip.frames.size() ? clip.frames.get(index + 1) : null;
      boolean end = next != null && !next.state.visible;
      CacheRequest.Pose pose = pose(i * 2, frame.look, -1, frame.state.actor, t, frame.time, starts[index][0],
          next != null && (end || next.state.actor.seq != frame.state.actor.seq));
      if (!pose.observed) player.gait(pose, t);
      addPrimaryPose(pose, result, shared);
      NpcData n = frame.state.npc;
      if (n != null) {
        CacheRequest.Pose npc = pose(i * 2 + 1, -1, n.id, n.actor, t, frame.time, starts[index][1],
            next != null && (end || !sameNpc(n, next.state.npc)));
        if (!npc.observed) opponent.gait(npc, t);
        addPrimaryPose(npc, result, shared);
      }
    }
    addCrowdPoses(result);
    return result.toArray(new CacheRequest.Pose[0]);
  }

  private void addPrimaryPose(CacheRequest.Pose pose, List<CacheRequest.Pose> result,
      Map<List<Integer>, Integer> shared) {
    // Measured tracks use exact frames. Estimated tracks tick in 20 ms units and may
    // restart at the last observation, so both clocks and the hold flag must match.
    List<Integer> key = pose.observed
        ? List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.movement,
            pose.movementFrame, pose.action ? 1 : 0)
        : List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.elapsed / 20,
            pose.confirmed, (pose.elapsed - pose.confirmed) / 20, pose.gait,
            pose.gait_elapsed / 20, pose.hold ? 1 : 0);
    int id = shared.computeIfAbsent(key, k -> pose.id);
    primaryMeshes[pose.id] = id;
    if (id == pose.id) result.add(pose);
  }

  private void addCrowdPoses(List<CacheRequest.Pose> result) {
    Map<Long, Integer> ids = new HashMap<>();
    for (int index = 0; index < crowdMeshes.length; index++) {
      ReplayCrowd.Member[] members = clip.crowd.frames.get(index).members;
      int[] meshes = new int[members.length];
      for (int i = 0; i < members.length; i++) {
        ReplayCrowd.Member member = members[i];
        ActorData actor = member.actor;
        long key = ((long) member.model << 32) | ((actor.seq & 65535L) << 16) | actor.frame;
        Integer id = ids.get(key);
        if (id == null) {
          id = CROWD_MESH_START + ids.size();
          ids.put(key, id);
          int look = member.model < 0 ? ~member.model : -1;
          int npc = member.model >= 0 ? member.model : -1;
          result.add(pose(id, look, npc, actor, 0, 0, 0, false));
        }
        meshes[i] = id;
      }
      crowdMeshes[index] = meshes;
    }
  }

  private static CacheRequest.Pose pose(int id, int look, int npc, ActorData a, int time, int event,
      int anchor, boolean hold) {
    CacheRequest.Pose p = new CacheRequest.Pose();
    p.id = id;
    p.look = look;
    p.npc = npc;
    p.seq = a.seq;
    p.frame = a.frame;
    if (a.motion != null) {
      p.observed = true;
      p.action = a.motion.action;
      p.movement = a.motion.action ? a.motion.movement : -1;
      p.movementFrame = a.motion.frame;
    }
    p.elapsed = time - anchor;
    p.confirmed = event - anchor;
    p.hold = hold;
    return p;
  }

  private static boolean samePose(ActorData a, ActorData b) {
    return sameSequences(a, b) && a.frame == b.frame;
  }

  private static boolean sameSequences(ActorData a, ActorData b) {
    if (a.seq != b.seq) return false;
    if (a.motion == null || b.motion == null) return a.motion == b.motion;
    return a.motion.action == b.motion.action && a.motion.movement == b.motion.movement;
  }

  private static boolean sameNpc(NpcData a, NpcData b) {
    return a != null && b != null && a.id == b.id && a.index == b.index && sameSequences(a.actor, b.actor);
  }

  private static CacheRequest.TerrainMap map(ReplayClip.Location location) {
    CacheRequest.TerrainMap map = new CacheRequest.TerrainMap();
    map.x = location.x;
    map.y = location.y;
    map.tiles = new int[ReplayGround.GRID * ReplayGround.GRID][];
    for (int i = 0; i < ReplayGround.GRID; i++) {
      for (int j = 0; j < ReplayGround.GRID; j++) {
        int x = map.x - ReplayGround.RADIUS + i, y = map.y - ReplayGround.RADIUS + j;
        if (x < 0 || y < 0 || x >= 16384 || y >= 16384) continue;
        int[] tile = template(location, x, y);
        map.tiles[i * ReplayGround.GRID + j] = tile;
      }
    }
    return map;
  }

  private static int[] template(ReplayClip.Location location, int x, int y) {
    if (location.chunks == null) return new int[] {x, y, location.plane, 0};
    int i = (x >> 3) - (location.x >> 3) + 2, j = (y >> 3) - (location.y >> 3) + 2;
    if (i < 0 || i >= 5 || j < 0 || j >= 5) return null;
    int chunk = location.chunks[i * 5 + j];
    if (chunk < 0) return null;
    int rotation = chunk >> 1 & 3, a = x & 7, b = y & 7;
    for (int turn = 0; turn < rotation; turn++) {
      int previous = a;
      a = 7 - b;
      b = previous;
    }
    return new int[] {((chunk >> 14) & 1023) * 8 + a, ((chunk >> 3) & 2047) * 8 + b,
        (chunk >> 24) & 3, rotation};
  }

  void prepareFlights() {
    flights.clear();
    for (ReplayClip.Frame frame : clip.frames) {
      ShotData s = frame.state.shot;
      if (s == null || s.id < 0 || frame.time + s.delay + s.duration <= 0
          || frame.time + s.delay > clip.duration) continue;
      flights.add(new ReplayMotion.Flight(clip, frame, player, opponent, ground[clip.sceneAt(frame.time)]));
    }
    for (ReplayCrowd.Shot shot : clip.crowd.shots) {
      if (shot.time + shot.delay + shot.duration > 0 && shot.time + shot.delay <= clip.duration)
        flights.add(new ReplayMotion.Flight(clip, shot, ground[clip.sceneAt(shot.time)]));
    }
  }

  boolean hasPlayerModel() {
    for (int i = 0; i < primaryMeshes.length; i += 2) {
      ReplayMesh mesh = meshes.get(primaryMeshes[i]);
      if (mesh != null && mesh.faceCount() > 0) return true;
    }
    return false;
  }

  boolean cached() {
    for (ReplayGround map : ground) if (map == null) return false;
    for (int i = 0; i < poseTimes.length; i++) {
      KillCamRuntime.State state = clip.frames.get(clip.frameAt(poseTimes[i])).state;
      if (state.visible && (!meshes.containsKey(primaryMeshes[2 * i])
          || (state.npc != null && !meshes.containsKey(primaryMeshes[2 * i + 1])))) return false;
    }
    for (int[] ids : crowdMeshes) {
      if (ids == null) return false;
      for (int id : ids) if (!meshes.containsKey(id)) return false;
    }
    return true;
  }

  private ReplayClip.Frame next(ReplayClip.Frame frame, int index) {
    if (index + 1 >= clip.frames.size()) return frame;
    ReplayClip.Frame b = clip.frames.get(index + 1);
    return clip.sceneAt(b.time) == clip.sceneAt(frame.time) ? b : frame;
  }

  ReplayPlayback.Camera camera(int time) {
    if (!clip.rich && !clip.test) {
      int i = clip.frameAt(time);
      ReplayClip.Frame a = clip.frames.get(i), b = next(a, i);
      float t = ReplayMotion.blend(a, b, time);
      return new ReplayPlayback.Camera(angle(a.state.camera[0], b.state.camera[0], t),
          angle(a.state.camera[1], b.state.camera[1], t), mix(a.state.camera[2], b.state.camera[2], t));
    }
    int[] view = ReplayClip.standardCamera();
    return new ReplayPlayback.Camera(view[0], view[1], view[2]);
  }

  byte[] render(ReplayRaster raster, int id, int time, ReplayPlayback playback) {
    int i = clip.frameAt(time), scene = clip.sceneAt(time);
    ReplayClip.Frame a = clip.frames.get(i), b = next(a, i);
    ReplayClip.Location location = clip.location(scene);
    ReplayGround land = ground[scene];
    ReplayArena.Frame arenaFrame = arenaPlayback.frameAt(time, scene);
    NpcData n = a.state.npc, nextNpc = b.state.npc;
    int crowdIndex = clip.crowd.frameAt(time);
    boolean crowdVisible = crowdIndex >= 0 && clip.sceneAt(clip.crowd.frames.get(crowdIndex).time) == scene;
    float[] xy = player.position(time, a.state.actor, location);
    float[] enemy = n == null ? null : opponent.position(time, n.actor, location);
    NpcData observedNpc = n != null && (n.crowdKey >= 0 || n.actor.motion != null) ? n : null;
    boolean drawOpponent = enemy != null && (observedNpc != null || !crowdVisible
        || !containsNpc(clip.crowd.frames.get(crowdIndex), n));
    float blend = ReplayMotion.blend(a, b, time);
    ReplayPlayback.Camera camera = playback.camera == null ? camera(time) : playback.camera;
    float x = clamp(xy[0] + camera.x, 0, ReplayGround.SIDE), y = clamp(xy[1] + camera.y, 0, ReplayGround.SIDE);
    raster.setBrightness(brightness);
    raster.reset(x, y, height(land, x, y) + 95, camera.yaw, camera.pitch, camera.distance);
    float[][] subject = a.state.visible ? playerDepthSamples(raster, land, xy, time) : null;
    float playerHeight = 175, npcHeight = 175;
    do {
      if (land != null) {
        raster.ground(land, textures);
        arenaPlayback.floor(arenaFrame, raster, land, location, meshes, textures);
        if (a.state.visible) {
          raster.contactShadow(land, xy[0], xy[1]);
          if (drawOpponent) raster.contactShadow(land, enemy[0], enemy[1]);
        }
      }
      Set<Integer> occludedTiles = new HashSet<>();
      drawScenery(raster, land, location, arenaFrame, subject, false, occludedTiles);
      drawScenery(raster, land, location, arenaFrame, subject, true, occludedTiles);
      if (a.state.visible) {
        float yaw = a.state.actor.motion == null ? angle(a.state.actor.yaw, b.state.actor.yaw, blend)
            : player.observedYaw(time, a.state.actor);
        playerHeight = actor(raster, land, time, false, xy, yaw);
        if (drawOpponent) {
          if (observedNpc != null) yaw = opponent.observedYaw(time, n.actor);
          else yaw = nextNpc != null && nextNpc.id == n.id ? angle(n.actor.yaw, nextNpc.actor.yaw, blend) : n.actor.yaw;
          npcHeight = actor(raster, land, time, true, enemy, yaw);
        }
      }
      if (crowdVisible) drawCrowd(raster, land, time, scene, location, crowdIndex,
          a.state.visible ? observedNpc : null, arenaFrame != null);
      drawFlights(raster, scene, time);
      arenaPlayback.actorsAndImpacts(arenaFrame, time, scene, raster, land, location, meshes, textures);
    } while (raster.repeatForTransparency());
    raster.drawTranslucentFaces();
    if (a.state.visible) {
      OverheadData icons = clip.overheadAt(time);
      ReplayDecoration.overheads(raster, sprites, xy, height(land, xy[0], xy[1]) + playerHeight,
          icons == null ? null : icons.player, a.state.hp, icons != null && icons.player_bar ? a.state.max_hp : 0);
      if (enemy != null)
        ReplayDecoration.overheads(raster, sprites, enemy, height(land, enemy[0], enemy[1]) + npcHeight,
            icons == null ? null : icons.npc, n.hp, n.scale);
      drawHits(raster, land, scene, time, i, xy, enemy);
    }
    ByteBuffer frame = raster.frame();
    frame.putInt(id).put((byte) ((playback.playing ? 1 : 0) | (playback.camera == null ? 0 : 2)))
        .put((byte) playback.speed).putShort((short) time).putShort((short) a.state.hp).putShort((short) a.state.max_hp);
    byte[] bytes = frame.array();
    int offset = frame.position();
    for (int pixel : raster.rgb) {
      bytes[offset++] = (byte) pixel;
      bytes[offset++] = (byte) (pixel >> 8);
      bytes[offset++] = (byte) (pixel >> 16);
    }
    return bytes;
  }

  private void drawScenery(ReplayRaster raster, ReplayGround land, ReplayClip.Location location,
      ReplayArena.Frame arenaFrame, float[][] subject, boolean decorations, Set<Integer> occludedTiles) {
    if (land != null) {
      for (ReplayLand.TerrainProp prop : land.map.props) {
        if (prop.key.wallDecoration() != decorations || decorations && occludedTiles.contains(prop.key.tile()))
          continue;
        ReplayMesh mesh = meshes.get(prop.mesh);
        if (mesh == null || arenaPlayback.replaces(arenaFrame, prop, meshes)) continue;
        float px = prop.x - location.x + ReplayGround.RADIUS;
        float py = prop.y - location.y + ReplayGround.RADIUS;
        boolean hidden = raster.scenery(mesh, textures, px, py, land, prop, subject);
        if (hidden && !decorations) occludedTiles.add(prop.key.tile());
      }
    }
    arenaPlayback.objects(arenaFrame, raster, location, meshes, textures, subject, decorations, occludedTiles);
  }

  private float[][] playerDepthSamples(ReplayRaster raster, ReplayGround land, float[] xy, int time) {
    ReplayMesh pose = meshes.get(primaryMeshes[poseIndex(time) * 2]);
    float playerHeight = pose == null ? 160 : Math.max(32, pose.height);
    float base = height(land, xy[0], xy[1]), x = xy[0] * 128, y = xy[1] * 128;
    return new float[][] {
        raster.project(x, y, base + playerHeight * .12f),
        raster.project(x, y, base + playerHeight * .28f),
        raster.project(x, y, base + playerHeight * .46f),
        raster.project(x, y, base + playerHeight * .66f),
        raster.project(x, y, base + playerHeight * .84f)
    };
  }

  private static boolean containsNpc(ReplayCrowd.Frame frame, NpcData npc) {
    for (ReplayCrowd.Member member : frame.members)
      if (member.model == npc.id && Math.abs(member.actor.x - npc.actor.x) <= 1
          && Math.abs(member.actor.y - npc.actor.y) <= 1) return true;
    return false;
  }

  private void drawCrowd(ReplayRaster raster, ReplayGround land, int time, int scene,
      ReplayClip.Location location, int index, NpcData observedNpc, boolean arenaCaptured) {
    ReplayCrowd.Frame frame = clip.crowd.frames.get(index);
    ReplayCrowd.Frame next = index + 1 < crowdMeshes.length ? clip.crowd.frames.get(index + 1) : null;
    if (next != null && (clip.sceneAt(next.time) != scene || next.time - frame.time > 600)) next = null;
    float t = next == null ? 0 : (float) (time - frame.time) / (next.time - frame.time);
    for (int i = 0; i < frame.members.length; i++) {
      ReplayCrowd.Member member = frame.members[i];
      if (arenaCaptured && ReplayArena.tornado(member.model)) continue;
      if (observedNpc != null && member.key == observedNpc.crowdKey) continue;
      ActorData actor = member.actor;
      float x = actor.x, y = actor.y, yaw = actor.yaw;
      ReplayCrowd.Member later = next == null ? null : member.matching(next);
      if (later != null && later.model == member.model) {
        ActorData b = later.actor;
        if (Math.abs(actor.x - b.x) <= 2 && Math.abs(actor.y - b.y) <= 2) {
          x = mix(x, b.x, t);
          y = mix(y, b.y, t);
          yaw = angle(yaw, b.yaw, t);
        }
      }
      x += ReplayGround.RADIUS + .5f - location.x;
      y += ReplayGround.RADIUS + .5f - location.y;
      float z = height(land, x, y);
      int[] ids = crowdMeshes[index];
      ReplayMesh mesh = ids == null ? null : meshes.get(ids[i]);
      if (mesh == null) {
        raster.dot(raster.project(x * 128, y * 128, z + 80), 7, member.model >= 0 ? 0x97a64b : 0x68b4d7);
      } else {
        if (land != null) raster.contactShadow(land, x, y);
        ReplayMesh tween = null;
        if (later != null && later.model == member.model && later.actor.seq == actor.seq) {
          int[] following = crowdMeshes[index + 1];
          if (following != null) {
            for (int j = 0; j < next.members.length; j++) if (next.members[j] == later) {
              ReplayMesh candidate = meshes.get(following[j]);
              if (mesh.compatible(candidate)) tween = candidate;
              break;
            }
          }
        }
        raster.mesh(mesh, tween, t, textures, x, y, z, yaw, 0);
      }
    }
  }

  private float actor(ReplayRaster raster, ReplayGround land, int time, boolean npc, float[] xy, float yaw) {
    int step = poseIndex(time);
    int id = step * 2 + (npc ? 1 : 0);
    ReplayMesh mesh = meshes.get(primaryMeshes[id]);
    float floor = height(land, xy[0], xy[1]);
    if (mesh == null) {
      raster.dot(raster.project(xy[0] * 128, xy[1] * 128, floor + 80), 7, npc ? 0x97a64b : 0x68b4d7);
      return 175;
    }
    float fraction = 0;
    ReplayMesh tween = null;
    if (step + 1 < poseTimes.length && time > poseTimes[step]) {
      int first = poseTimes[step], next = poseTimes[step + 1];
      ReplayClip.Frame a = clip.frames.get(clip.frameAt(first)), b = clip.frames.get(clip.frameAt(next));
      if (a.state.visible && b.state.visible && clip.sceneAt(first) == clip.sceneAt(next)
          && (npc ? sameNpc(a.state.npc, b.state.npc) : a.look == b.look && sameSequences(a.state.actor, b.state.actor))) {
        ReplayMesh candidate = meshes.get(primaryMeshes[id + 2]);
        if (mesh.compatible(candidate)) {
          tween = candidate;
          fraction = (float) (time - first) / (next - first);
        }
      }
    }
    raster.mesh(mesh, tween, fraction, textures, xy[0], xy[1], floor, yaw, 0);
    return tween == null ? mesh.height : mix(mesh.height, tween.height, fraction);
  }

  private int poseIndex(int time) {
    int index = Arrays.binarySearch(poseTimes, time);
    return index < 0 ? -index - 2 : index;
  }

  private void drawFlights(ReplayRaster raster, int scene, int time) {
    for (ReplayMotion.Flight flight : flights) {
      int age = time - flight.start;
      if (flight.scene != scene || age < 0 || age >= flight.duration) continue;
      int step = ReplayMotion.EFFECT_STEP, at = age / step * step;
      ReplayMesh mesh = effectMesh(flight.spot, at);
      if (mesh == null) continue;
      ReplayMesh next = effectMesh(flight.spot, at + step);
      float[] pose = flight.at(age);
      raster.mesh(mesh, mesh.compatible(next) ? next : null, (float) (age - at) / step,
          textures, pose[0], pose[1], pose[2], pose[3], pose[4]);
    }
  }

  private static int effectKey(int spot, int age) { return spot << 13 | age; }

  private ReplayMesh effectMesh(int spot, int age) {
    CacheRequest.Effect effect = effects.get(effectKey(spot, age));
    return effect == null ? null : meshes.get(effect.id);
  }

  private void drawHits(ReplayRaster raster, ReplayGround land, int scene, int time, int index,
      float[] xy, float[] enemy) {
    int[] active = new int[2];
    for (int i = index; i >= 0; i--) {
      ReplayClip.Frame frame = clip.frames.get(i);
      if (clip.sceneAt(frame.time) != scene) break;
      int[] hit = frame.state.hit;
      if (hit == null) continue;
      ReplaySprites.Style style = hitsplats.get(ReplayClip.hitsplatId(hit));
      if (style == null || time - frame.time >= style.cycles * 20) continue;
      int target = ReplayClip.npcHit(hit) ? 1 : 0;
      float[] pos = target == 0 ? xy : enemy;
      int slot = active[target];
      if (pos == null || slot >= 4) continue;
      float[] p = raster.project(pos[0] * 128, pos[1] * 128, height(land, pos[0], pos[1]) + 145);
      if (p[2] <= 0) continue;
      int dx = slot == 2 ? -15 : slot == 3 ? 15 : 0;
      int dy = slot == 0 ? 0 : slot == 1 ? -20 : -10;
      if (ReplayDecoration.hit(raster, sprites, style, p[0] + dx, p[1] + dy, hit[1], time - frame.time))
        active[target]++;
    }
  }

  private static float height(ReplayGround ground, float x, float y) {
    return ground == null ? 0 : ground.height(x, y);
  }
}
