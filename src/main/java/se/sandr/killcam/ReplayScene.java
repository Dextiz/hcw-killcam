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
import se.sandr.killcam.CacheRequest.Effect;
import se.sandr.killcam.CacheRequest.Pose;
import se.sandr.killcam.CacheRequest.TerrainMap;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.ShotData;
import se.sandr.killcam.ReplayClip.Frame;
import se.sandr.killcam.ReplayClip.Location;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayMotion.Flight;
import se.sandr.killcam.ReplayPlayback.Camera;
import static se.sandr.killcam.ReplayMotion.angle;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

final class ReplayScene {
  private static final int POSE_STEP = 40;
  static final int CROWD_MESH_START = ReplayMeshId.CROWD.key(0);
  // Keep the 100-actor timeline from requesting a native model for all 14,100 samples.
  static final int MAX_DENSE_POSES = 2048;
  final ReplayClip clip;
  ReplayLootView.Item[] loot = new ReplayLootView.Item[0];
  Map<Integer, ReplayMenu.Npc> npcOptions = Map.of();
  final ReplayGround[] ground;
  final Map<Integer, ReplayMesh> meshes = new HashMap<>();
  final Map<Integer, ReplayMesh.Texture> textures = new HashMap<>();
  final Map<Integer, ReplayDecoration.Sprite> sprites = new HashMap<>();
  final Map<Integer, ReplaySprites.Style> hitsplats = new HashMap<>();
  private final int[] lastHit;
  private final int[] hitSlots = new int[ReplayCrowd.ACTOR_LIMIT + 2];
  // Scratch positions for the overhead pass. Model and bar use the same tween and floor.
  private final float[][] barPositions = new float[ReplayCrowd.PLAYER_LIMIT][2];
  private final float[] barHeights = new float[ReplayCrowd.PLAYER_LIMIT];
  private final int[] barFills = new int[ReplayCrowd.PLAYER_LIMIT];
  private int playerBars;
  double brightness = ReplayRaster.DEFAULT_BRIGHTNESS;
  private final Map<Integer, Effect> effects = new LinkedHashMap<>();
  private final List<Flight> flights = new ArrayList<>();
  private final List<ReplayCasts.Path> recovered;
  private final int[] poseTimes;
  private final ReplayTween[][] crowdPoses;
  private final ReplayTween[] primaryPoses;
  private final int[] primaryMeshes;
  private final ReplayMotion player, opponent;
  final ReplayCrowdMotion crowdMotion;
  private final ReplayKeyframes keyframes = new ReplayKeyframes();
  private final ReplayArenaPlayback arenaPlayback;
  private final boolean denseCrowd;
  private final Map<Integer, Integer> firstCrowdPose = new HashMap<>();

  ReplayScene(ReplayClip clip) {
    this.clip = clip;
    // Keep the choice stable when actors arrive or leave during a large fight.
    denseCrowd = clip.crowd.frames.stream().anyMatch(frame -> frame.members.length > 2 * ReplayCrowd.STANDARD_PER_TYPE);
    arenaPlayback = new ReplayArenaPlayback(clip);
    player = new ReplayMotion(clip, false);
    opponent = new ReplayMotion(clip, true);
    crowdMotion = new ReplayCrowdMotion(clip);
    recovered = ReplayCasts.recover(clip);
    ground = new ReplayGround[clip.sceneChanges.size() + 1];
    Set<Integer> times = new TreeSet<>();
    for (int t = 0; t <= clip.duration; t += POSE_STEP) times.add(t);
    for (ReplayClip.Overheads event : clip.overheads) times.add(event.time);
    // A seek starts at its frame's latest hit, then visits only earlier hits.
    lastHit = new int[clip.frames.size() + 1];
    lastHit[0] = -1;
    for (int i = 0; i < clip.frames.size(); i++) {
      var frame = clip.frames.get(i);
      lastHit[i + 1] = frame.state.hit == null ? lastHit[i] : i;
      // Reserve each distinct effect before spending the budget on animation frames.
      var shot = frame.state.shot;
      if (shot != null && shot.id >= 0) addEffect(shot.id,0);
    }
    for (var shot : clip.crowd.shots) addEffect(shot.effect,0);
    for (var cast : recovered) addEffect(cast.effect, 0);
    for (Frame frame : clip.frames) {
      times.add(frame.time);
      ShotData shot = frame.state.shot;
      if (shot != null && shot.id >= 0) addEffect(shot.id, shot.duration);
    }
    for (ReplayCrowd.Shot shot : clip.crowd.shots) addEffect(shot.effect, shot.duration);
    for (var cast : recovered) addEffect(cast.effect, cast.end - cast.start);
    player.addPoseTimes(times);
    opponent.addPoseTimes(times);
    poseTimes = times.stream().mapToInt(Integer::intValue).toArray();
    primaryMeshes = new int[poseTimes.length * 2];
    for (int i = 0; i < primaryMeshes.length; i++) primaryMeshes[i] = i;
    primaryPoses = new ReplayTween[primaryMeshes.length];
    crowdPoses = new ReplayTween[clip.crowd.frames.size()][];
  }

  private void addEffect(int spot, int duration) {
    boolean trident = ReplayTrident.projectile(spot);
    int step = trident ? ReplayTrident.POSE_MS : ReplayMotion.EFFECT_STEP;
    if (trident && duration > 0) duration = ReplayTrident.LOOP_MS - step;
    for (int age = 0; age <= duration && effects.size() < 1024; age += step) {
      int key = effectKey(spot, age);
      if (effects.containsKey(key)) continue;
      Effect effect = new Effect();
      effect.id = -1 - effects.size();
      effect.spot = spot;
      effect.elapsed = age;
      if (trident) effect.frame = age / step;
      effects.put(key, effect);
    }
  }

  CacheRequest assets() {
    CacheRequest request = new CacheRequest();
    request.revision = clip.revision;
    request.loot = clip.loot.drops;
    request.looks = clip.looks.toArray(new CacheRequest.Look[0]);
    request.maps = new TerrainMap[ground.length];
    for (int i = 0; i < ground.length; i++) {
      Location location = clip.location(i);
      TerrainMap terrain = map(location);
      request.maps[i] = terrain;
      if (!ReplayInstanceAlignment.contiguous(location.chunks)) continue;
      for (ReplayArena.Frame frame : clip.arena.frames) {
        if (clip.sceneAt(frame.time) == i && frame.snapshot.props.size() >= 3) {
          terrain.landmarks = frame.snapshot.props;
          break;
        }
      }
    }
    request.effects = effects.values().toArray(new Effect[0]);
    Set<Integer> hitIds = new TreeSet<>(), iconIds = new TreeSet<>();
    for (Frame frame : clip.frames) {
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
    keyframes.collect(request, primaryPoses, crowdPoses);
    return request;
  }

  private Pose[] poses() {
    List<Pose> result = new ArrayList<>();
    Map<List<Integer>, Integer> shared = new HashMap<>();
    int[][] starts = new int[clip.frames.size()][2];
    for (int i = 0; i < starts.length; i++) {
      Frame current = clip.frames.get(i);
      starts[i][0] = starts[i][1] = current.time;
      if (i == 0) continue;
      Frame previous = clip.frames.get(i - 1);
      if (!current.state.visible || !previous.state.visible || current.time - previous.time > 620
          || clip.sceneAt(current.time) != clip.sceneAt(previous.time)) continue;
      if (samePose(current.state.actor, previous.state.actor)) starts[i][0] = starts[i - 1][0];
      NpcData a = current.state.npc, b = previous.state.npc;
      if (sameNpc(a, b) && a.actor.frame == b.actor.frame) starts[i][1] = starts[i - 1][1];
    }
    for (int i = 0; i < poseTimes.length; i++) {
      int t = poseTimes[i], index = clip.frameAt(t);
      Frame frame = clip.frames.get(index);
      if (!frame.state.visible) continue;
      Frame next = index + 1 < clip.frames.size() ? clip.frames.get(index + 1) : null;
      boolean end = next != null && !next.state.visible;
      Pose pose = pose(i * 2, frame.look, -1, frame.state.actor, t, frame.time, starts[index][0],
          next != null && (end || next.state.actor.seq != frame.state.actor.seq));
      if (!pose.observed) player.gait(pose, t);
      addPrimaryPose(pose, result, shared);
      NpcData n = frame.state.npc;
      if (n != null) {
        Pose npc = pose(i * 2 + 1, -1, n.id, n.actor, t, frame.time, starts[index][1],
            next != null && (end || !sameNpc(n, next.state.npc)));
        if (!npc.observed) opponent.gait(npc, t);
        addPrimaryPose(npc, result, shared);
      }
    }
    // Only the first occurrence of a new pose is a keyframe. Overheads, hits and
    // repeated observations must not restart the blend.
    for (int i = 0; i < primaryMeshes.length; i++) {
      ReplayTween previous = i >= 2 && continuous(i, false) ? primaryPoses[i - 2] : null;
      primaryPoses[i] = ReplayTween.append(previous, primaryMeshes[i], poseTimes[i / 2]);
      if (i >= 2 && previous == null && continuous(i, true))
        primaryPoses[i - 2].bridge = primaryPoses[i];
    }
    addCrowdPoses(result);
    return result.toArray(new Pose[0]);
  }

  private boolean continuous(int i, boolean transition) {
    int from = poseTimes[i / 2 - 1], to = poseTimes[i / 2];
    Frame a = clip.frames.get(clip.frameAt(from)), b = clip.frames.get(clip.frameAt(to));
    if (!a.state.visible || !b.state.visible || b.time - a.time > 600
        || clip.sceneAt(from) != clip.sceneAt(to)) return false;
    boolean npc = (i & 1) != 0;
    if (npc && (a.state.npc == null || b.state.npc == null || a.state.npc.id != b.state.npc.id
        || a.state.npc.index != b.state.npc.index)) return false;
    if (!npc && a.look != b.look) return false;
    ActorData first = npc ? a.state.npc.actor : a.state.actor;
    ActorData second = npc ? b.state.npc.actor : b.state.actor;
    if (!nearby(first, second)) return false;
    if (!transition) return sameSequences(first, second);
    return (npc ? a.state.npc.hp != 0 && b.state.npc.hp != 0 : a.state.hp > 0 && b.state.hp > 0)
        && crossfade(first, second);
  }

  // Never start an attack or a player's death early. Ease back into locomotion.
  private static boolean crossfade(ActorData a, ActorData b) {
    if (a.seq == 836 || b.seq == 836 || b.seq < 0) return false;
    return b.motion != null ? !b.motion.action : b.seq == 808 || b.seq == 813 || b.seq == 819
        || b.seq == 824 || b.seq >= 1205 && b.seq <= 1210;
  }

  private static boolean nearby(ActorData a, ActorData b) {
    return Math.abs(a.x - b.x) <= 2 && Math.abs(a.y - b.y) <= 2;
  }

  ReplayTween poseAt(int time, boolean npc) {
    ReplayTween pose = primaryPoses[poseIndex(time) * 2 + (npc ? 1 : 0)];
    return pose == null ? null : pose.at(time);
  }

  private void addPrimaryPose(Pose pose, List<Pose> result,
      Map<List<Integer>, Integer> shared) {
    // Measured tracks use exact frames. Estimated tracks tick in 20 ms units and may
    // restart at the last observation, so both clocks and the hold flag must match.
    List<Integer> key = pose.observed
        ? List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.movement,
            pose.movement < 0 ? 0 : pose.movementFrame, pose.action ? 1 : 0)
        : List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.elapsed / 20,
            pose.confirmed, (pose.elapsed - pose.confirmed) / 20, pose.gait,
            pose.gait_elapsed / 20, pose.hold ? 1 : 0);
    int id = shared.computeIfAbsent(key, k -> pose.id);
    primaryMeshes[pose.id] = id;
    if (id == pose.id) result.add(pose);
  }

  private void addCrowdPoses(List<Pose> result) {
    Map<List<Integer>, Integer> ids = new HashMap<>();
    firstCrowdPose.clear();
    List<Pose> extra = new ArrayList<>();
    for (int index = 0; index < crowdPoses.length; index++) {
      ReplayCrowd.Frame frame = clip.crowd.frames.get(index);
      Member[] members = frame.members;
      ReplayTween[] poses = new ReplayTween[members.length];
      for (int i = 0; i < members.length; i++) {
        Member member = members[i];
        ActorData actor = member.actor;
        var motion = actor.motion;
        List<Integer> key = motion == null ? List.of(member.model, actor.seq, actor.frame)
            : List.of(member.model, actor.seq, actor.frame, motion.action ? 1 : 0, motion.movement, motion.frame);
        Integer id = ids.get(key);
        if (id == null) {
          id = ReplayMeshId.CROWD.key(ids.size());
          ids.put(key, id);
          int look = member.model < 0 ? ~member.model : -1;
          int npc = member.model >= 0 ? member.model : -1;
          // Give each distinct outfit and NPC a model before spending the budget on extra poses.
          if (!denseCrowd) result.add(pose(id, look, npc, actor, 0, 0, 0, false));
          else if (firstCrowdPose.size() < MAX_DENSE_POSES) {
            if (firstCrowdPose.putIfAbsent(member.model,id) == null)
              result.add(pose(id, look, npc, actor, 0, 0, 0, false));
            else if (extra.size() < MAX_DENSE_POSES - firstCrowdPose.size())
              extra.add(pose(id, look, npc, actor, 0, 0, 0, false));
          }
        }
        ReplayTween prior = null;
        int j = crowdMotion.frames[index][i].previousIndex;
        if (j >= 0 && sameSequences(clip.crowd.frames.get(index - 1).members[j].actor, actor))
          prior = crowdPoses[index - 1][j];
        poses[i] = ReplayTween.append(prior, id, frame.time);
        if (j >= 0 && prior == null && crossfade(clip.crowd.frames.get(index - 1).members[j].actor, actor))
          crowdPoses[index - 1][j].bridge = poses[i];
      }
      crowdPoses[index] = poses;
    }
    if (!extra.isEmpty())
      result.addAll(extra.subList(0, Math.min(extra.size(), MAX_DENSE_POSES - firstCrowdPose.size())));
  }

  private static Pose pose(int id, int look, int npc, ActorData a, int time, int event,
      int anchor, boolean hold) {
    Pose p = new Pose();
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

  private static TerrainMap map(Location location) {
    TerrainMap map = new TerrainMap();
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

  private static int[] template(Location location, int x, int y) {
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
    keyframes.resolve(meshes);
    flights.clear();
    ReplayImpacts impacts = new ReplayImpacts(clip);
    for (Frame frame : clip.frames) {
      ShotData s = frame.state.shot;
      if (s == null || s.id < 0 || frame.time + s.delay + s.duration <= 0
          || frame.time + s.delay > clip.duration) continue;
      flights.add(new Flight(clip, frame, player, opponent, ground[clip.sceneAt(frame.time)], impacts, crowdMotion));
    }
    for (ReplayCrowd.Shot shot : clip.crowd.shots) {
      if (shot.time + shot.delay + shot.duration > 0 && shot.time + shot.delay <= clip.duration)
        flights.add(new Flight(clip, shot, ground[clip.sceneAt(shot.time)], player, opponent, impacts, crowdMotion));
    }
    for (var cast : recovered)
      flights.add(new Flight(clip, cast, ground[clip.sceneAt(cast.start)], player, opponent, crowdMotion));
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
    for (ReplayTween[] row : crowdPoses) {
      if (row == null) return false;
      for (ReplayTween pose : row) if (!meshes.containsKey(pose.mesh)) return false;
    }
    return true;
  }

  private Frame next(Frame frame, int index) {
    if (index + 1 >= clip.frames.size()) return frame;
    Frame b = clip.frames.get(index + 1);
    return clip.sceneAt(b.time) == clip.sceneAt(frame.time) ? b : frame;
  }

  Camera camera(int time) {
    // Modern replays stay player-centred, including the final ticks before a scene change.
    if (!clip.rich && !clip.test) {
      int i = clip.frameAt(time);
      Frame a = clip.frames.get(i), b = next(a, i);
      float t = ReplayMotion.blend(a, b, time);
      return new Camera(angle(a.state.camera[0], b.state.camera[0], t),
          angle(a.state.camera[1], b.state.camera[1], t), mix(a.state.camera[2], b.state.camera[2], t));
    }
    int[] view = ReplayClip.standardCamera();
    return new Camera(view[0], view[1], view[2]);
  }

  void renderPixels(ReplayRaster raster, int id, int time, ReplayPlayback playback) {
    int i = clip.frameAt(time), scene = clip.sceneAt(time);
    Frame a = clip.frames.get(i), b = next(a, i);
    Location location = clip.location(scene);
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
    float playerYaw = player.observedYaw(time, a.state.actor);
    Camera camera = playback.camera == null ? camera(time) : playback.camera;
    ReplayMesh olm = drawOpponent ? arenaPlayback.olmMesh(arenaFrame, n.id, meshes) : null;
    float x = clamp(xy[0] + camera.x, 0, ReplayGround.SIDE), y = clamp(xy[1] + camera.y, 0, ReplayGround.SIDE);
    raster.setBrightness(brightness);
    raster.textureTime = time;
    raster.reset(x, y, height(land, x, y) + 95, camera.yaw, camera.pitch, camera.distance);
    raster.targets.npcs = npcOptions;
    float[][] subject = a.state.visible ? playerDepthSamples(raster, land, xy, time) : null;
    float playerHeight = 175, npcHeight = 175;
    do {
      playerBars = 0;
      if (land != null) {
        raster.ground(land, textures);
        arenaPlayback.floor(arenaFrame, raster, land, location, meshes, textures);
        if (a.state.visible) {
          raster.contactShadow(land, xy[0], xy[1]);
          if (drawOpponent && olm == null) raster.contactShadow(land, enemy[0], enemy[1]);
        }
      }
      Set<Integer> occludedTiles = new HashSet<>();
      drawScenery(raster, land, location, arenaFrame, subject, false, occludedTiles);
      drawScenery(raster, land, location, arenaFrame, subject, true, occludedTiles);
      drawLoot(raster, land, time);
      if (a.state.visible) {
        raster.targets.actor(-1, clip.name, xy[0], xy[1]);
        playerHeight = actor(raster, land, time, false, xy, playerYaw);
        raster.targets.current = 0;
        if (olm != null) {
          npcHeight = olm.height;
        } else if (drawOpponent) {
          float yaw;
          if (observedNpc != null) yaw = opponent.observedYaw(time, n.actor);
          else yaw = nextNpc != null && nextNpc.id == n.id ? angle(n.actor.yaw, nextNpc.actor.yaw, blend) : n.actor.yaw;
          raster.targets.actor(n.id, null, enemy[0], enemy[1]);
          npcHeight = actor(raster, land, time, true, enemy, yaw);
          raster.targets.current = 0;
        }
      }
      if (crowdVisible) drawCrowd(raster, land, time, location, crowdIndex,
          a.state.visible ? observedNpc : null, arenaFrame);
      drawFlights(raster, scene, time);
      arenaPlayback.actorsAndImpacts(arenaFrame, time, scene, raster, land, location, meshes, textures,
          a.state.visible ? xy : null, playerYaw);
    } while (raster.repeatForTransparency());
    raster.drawTranslucentFaces();
    for (int bar = 0; bar < playerBars; bar++)
      ReplayDecoration.overheads(raster, sprites, barPositions[bar], barHeights[bar], null,
          barFills[bar], ReplayPrecision.BAR_WIDTH);
    if (a.state.visible) {
      OverheadData icons = clip.overheadAt(time);
      ReplayDecoration.overheads(raster, sprites, xy, height(land, xy[0], xy[1]) + playerHeight,
          icons == null ? null : icons.player, a.state.hp, icons != null && icons.player_bar ? a.state.max_hp : 0);
      if (enemy != null)
        ReplayDecoration.overheads(raster, sprites, enemy, height(land, enemy[0], enemy[1]) + npcHeight,
            icons == null ? null : icons.npc, n.hp, n.scale);
      drawHits(raster, land, scene, time, i, xy, enemy, crowdVisible ? crowdIndex : -1);
    }
    ByteBuffer frame = raster.header.clear();
    frame.putInt(id).put((byte) ((playback.playing ? 1 : 0) | (playback.camera == null ? 0 : 2)))
        .put((byte) playback.speed).putShort((short) time).putShort((short) a.state.hp).putShort((short) a.state.max_hp);
  }

  private void drawLoot(ReplayRaster raster, ReplayGround land, int time) {
    int facesLeft = 100_000;
    for (int i = 0; i < loot.length; i++) {
      ReplayLoot.Drop drop = clip.loot.drops.get(i);
      if (!drop.visible(time)) continue;
      float x = drop.tile / ReplayLoot.SIDE + .5f, y = drop.tile % ReplayLoot.SIDE + .5f;
      float z = height(land, x, y) + 2;
      float[] p = raster.project(x * 128, y * 128, z);
      if (p[2] <= 0 || p[0] < 0 || p[0] >= ReplayWindow.WIDTH || p[1] < 0 || p[1] >= ReplayWindow.HEIGHT)
        continue;
      ReplayLootView.Item item = loot[i];
      raster.targets.loot.add(item, drop.tile, p[0], p[1]);
      ReplayMesh mesh = meshes.get(item.mesh);
      if (mesh != null && mesh.faceCount() <= facesLeft) {
        raster.mesh(mesh, null, 0, textures, x, y, z, 0, 0);
        facesLeft -= mesh.faceCount();
      }
    }
  }

  private void drawScenery(ReplayRaster raster, ReplayGround land, Location location,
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

  ReplayTween crowdPose(int index, int member) {
    return crowdPoses[index] == null ? null : crowdPoses[index][member];
  }

  ReplayMesh crowdMesh(int model, ReplayTween pose) {
    if (pose == null) return null;
    ReplayMesh exact = meshes.get(pose.mesh);
    if (exact != null || !denseCrowd) return exact;
    Integer fallback = firstCrowdPose.get(model);
    return fallback == null ? null : meshes.get(fallback);
  }

  private static boolean containsNpc(ReplayCrowd.Frame frame, NpcData npc) {
    for (Member member : frame.members)
      if (member.model == npc.id && Math.abs(member.actor.x - npc.actor.x) <= 1
          && Math.abs(member.actor.y - npc.actor.y) <= 1) return true;
    return false;
  }

  private void drawCrowd(ReplayRaster raster, ReplayGround land, int time,
      Location location, int index, NpcData observedNpc, ReplayArena.Frame arenaFrame) {
    ReplayCrowd.Frame frame = clip.crowd.frames.get(index);
    for (int i = 0; i < frame.members.length; i++) {
      Member member = frame.members[i];
      if (arenaFrame != null && ReplayArena.tornado(member.model)) continue;
      if (arenaPlayback.olmMesh(arenaFrame, member.model, meshes) != null) continue;
      if (observedNpc != null && member.key == observedNpc.crowdKey) continue;
      ReplayCrowdMotion.Sample motion = crowdMotion.frames[index][i];
      float x = motion.x(time) - location.x + ReplayGround.RADIUS + .5f;
      float y = motion.y(time) - location.y + ReplayGround.RADIUS + .5f;
      float yaw = motion.yaw(time);
      float z = height(land, x, y);
      ReplayTween pose = crowdPose(index, i);
      if (pose != null) pose = pose.at(time);
      ReplayMesh mesh = crowdMesh(member.model, pose);
      String label = member.model < 0 ? ReplayTargets.member(clip, member.key) : null;
      ReplayNames names = clip.publicTrack || clip.fromRelay ? clip.sharedNames : clip.names;
      raster.targets.actor(member.model, label, x, y, member.model < 0 ? names.combat(member.key) : 0);
      float modelHeight = 175;
      if (mesh == null) {
        raster.dot(raster.project(x * 128, y * 128, z + 80), 7, member.model >= 0 ? 0x97a64b : 0x68b4d7);
      } else {
        if (land != null) raster.contactShadow(land, x, y);
        ReplayMesh tween = target(mesh, pose);
        float fraction = pose.fraction(time);
        modelHeight = tween == null ? mesh.height : mix(mesh.height, tween.height, fraction);
        raster.crowdMesh(mesh, tween, fraction, textures, x, y, z, yaw, denseCrowd);
        arenaPlayback.actorEffects(member.actor.spots, raster, meshes, textures, x, y, z, yaw);
      }
      int fill = member.actor.barAt(time - frame.time);
      if (member.model < 0 && fill >= 0 && playerBars < barFills.length) {
        barPositions[playerBars][0] = x;
        barPositions[playerBars][1] = y;
        barHeights[playerBars] = z + modelHeight;
        barFills[playerBars++] = fill;
      }
      raster.targets.current = 0;
    }
  }

  private float actor(ReplayRaster raster, ReplayGround land, int time, boolean npc, float[] xy, float yaw) {
    ReplayTween pose = poseAt(time, npc);
    ReplayMesh mesh = meshes.get(pose != null ? pose.mesh : poseIndex(time) * 2 + (npc ? 1 : 0));
    float floor = height(land, xy[0], xy[1]);
    if (mesh == null) {
      raster.dot(raster.project(xy[0] * 128, xy[1] * 128, floor + 80), 7, npc ? 0x97a64b : 0x68b4d7);
      return 175;
    }
    ReplayMesh tween = target(mesh, pose);
    float fraction = tween == null ? 0 : pose.fraction(time);
    raster.mesh(mesh, tween, fraction, textures, xy[0], xy[1], floor, yaw, 0);
    return tween == null ? mesh.height : mix(mesh.height, tween.height, fraction);
  }

  private ReplayMesh target(ReplayMesh mesh, ReplayTween pose) {
    if (pose == null || pose.target() == null) return null;
    ReplayMesh candidate = meshes.get(pose.target().mesh);
    return mesh != candidate && mesh.compatible(candidate) ? candidate : null;
  }

  private int poseIndex(int time) {
    int index = Arrays.binarySearch(poseTimes, time);
    return index < 0 ? -index - 2 : index;
  }

  private void drawFlights(ReplayRaster raster, int scene, int time) {
    for (Flight flight : flights) {
      int age = time - flight.start;
      if (flight.scene != scene || age < 0 || age >= flight.duration + ReplayMotion.EFFECT_STEP) continue;
      age = Math.min(age,flight.duration);
      boolean trident = ReplayTrident.projectile(flight.spot);
      int step = trident ? ReplayTrident.POSE_MS : ReplayMotion.EFFECT_STEP;
      int phase = trident ? age % ReplayTrident.LOOP_MS : age;
      int at = phase / step * step;
      ReplayMesh mesh = effectMesh(flight.spot, at);
      if (mesh == null) mesh = effectMesh(flight.spot,0);
      if (mesh == null) continue;
      ReplayMesh next = effectMesh(flight.spot, trident ? (at + step) % ReplayTrident.LOOP_MS : at + step);
      float[] pose = flight.at(age);
      if (trident) ReplayTrident.alignMesh(pose);
      raster.mesh(mesh, mesh.compatible(next) ? next : null, (float) (phase - at) / step,
          textures, pose[0], pose[1], pose[2], pose[3], pose[4]);
    }
  }

  private static int effectKey(int spot, int age) { return spot << 13 | age; }

  private ReplayMesh effectMesh(int spot, int age) {
    Effect effect = effects.get(effectKey(spot, age));
    return effect == null ? null : meshes.get(effect.id);
  }

  private void drawHits(ReplayRaster raster, ReplayGround land, int scene, int time, int index,
      float[] xy, float[] enemy, int crowdIndex) {
    Arrays.fill(hitSlots,0);
    for (int i = lastHit[index + 1]; i >= 0; i = lastHit[i]) {
      Frame frame = clip.frames.get(i);
      if (clip.sceneAt(frame.time) != scene) break;
      int[] hit = frame.state.hit;
      ReplaySprites.Style style = hitsplats.get(ReplayClip.hitsplatId(hit));
      if (style == null || time - frame.time >= style.cycles * 20) continue;
      int target = ReplayClip.npcHit(hit) ? 1 : 0;
      float[] pos = target == 0 ? xy : enemy;
      if (frame.state.hitPlayer >= 0) {
        int member = clip.crowd.playerIndex(crowdIndex, frame.state.hitPlayer);
        if (member < 0) continue;
        target = 2 + member;
        ReplayCrowdMotion.Sample motion = crowdMotion.frames[crowdIndex][member];
        Location origin = clip.location(scene);
        pos = new float[] {motion.x(time)-origin.x+ReplayGround.RADIUS+.5f,
            motion.y(time)-origin.y+ReplayGround.RADIUS+.5f};
      }
      int slot = hitSlots[target];
      if (pos == null || slot >= 4) continue;
      float[] p = raster.project(pos[0] * 128, pos[1] * 128, height(land, pos[0], pos[1]) + 145);
      if (p[2] <= 0) continue;
      int dx = slot == 2 ? -15 : slot == 3 ? 15 : 0;
      int dy = slot == 0 ? 0 : slot == 1 ? -20 : -10;
      if (ReplayDecoration.hit(raster, sprites, style, p[0] + dx, p[1] + dy, hit[1], time - frame.time))
        hitSlots[target]++;
    }
  }

  private static float height(ReplayGround ground, float x, float y) {
    return ground == null ? 0 : ground.height(x, y);
  }
}
