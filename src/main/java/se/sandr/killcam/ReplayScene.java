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
import se.sandr.killcam.ReplayClip.Frame;
import se.sandr.killcam.ReplayClip.Location;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayMotion.Flight;
import se.sandr.killcam.ReplayPlayback.Camera;
import static se.sandr.killcam.ReplayMotion.angle;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;
import static se.sandr.killcam.ReplayTween.sameSequences;

final class ReplayScene {
  private static final int POSE_STEP = 40;
  static final int CROWD_MESH_START = ReplayMeshId.CROWD.key(0);
  static final int MAX_DENSE_POSES = 2048;
  final ReplayClip clip;
  ReplayLootView.Item[] loot = new ReplayLootView.Item[0];
  Map<Integer, ReplayMenu.Npc> npcOptions = Map.of();
  final ReplayGround[] ground;
  private ReplayGround mappedLand;
  private java.awt.image.BufferedImage minimapTerrain;
  private PovTrack.Row menuRow;
  private PovLegacyMenu recordedMenu;
  final Map<Integer, ReplayMesh> meshes = new HashMap<>();
  final Map<Integer, ReplayMesh.Texture> textures = new HashMap<>();
  final Map<Integer, ReplayDecoration.Sprite> sprites = new HashMap<>();
  final Map<Integer, ReplaySprites.Style> hitsplats = new HashMap<>();
  private final int[] lastHit;
  private final int[] hitSlots = new int[ReplayCrowd.ACTOR_LIMIT + 2];
  private final float[][] barPositions = new float[ReplayCrowd.PLAYER_LIMIT][2];
  private final float[] barHeights = new float[ReplayCrowd.PLAYER_LIMIT];
  private final int[] barFills = new int[ReplayCrowd.PLAYER_LIMIT];
  private int playerBars, partnerBar;
  double brightness = ReplayRaster.DEFAULT_BRIGHTNESS;
  private final Map<Integer, Effect> effects = new LinkedHashMap<>();
  private final List<Flight> flights = new ArrayList<>();
  private final ReplayFlightIndex recorded;
  private final ReplayBows bows;
  private final int[] poseTimes;
  private final ReplayTween[][] crowdPoses;
  private final ReplayTween[] primaryPoses;
  private final ReplayMotion player, opponent;
  final ReplayCrowdMotion crowdMotion;
  private final ReplayKeyframes keyframes = new ReplayKeyframes();
  private final ReplayArenaPlayback arenaPlayback;
  private final boolean denseCrowd;
  private final boolean legacyDemoKeys;
  private final Map<Integer, Integer> firstCrowdPose = new HashMap<>();

  ReplayScene(ReplayClip clip) {
    this.clip = clip;
    legacyDemoKeys = clip.test && !clip.rich
        && (ReplayDemo.GAUNTLET.id().equals(clip.playedId) || ReplayDemo.DOOM.id().equals(clip.playedId));
    denseCrowd = clip.crowd.frames.stream().anyMatch(frame -> frame.members.length > 2 * ReplayCrowd.STANDARD_PER_TYPE);
    arenaPlayback = new ReplayArenaPlayback(clip);
    player = new ReplayMotion(clip, false);
    opponent = new ReplayMotion(clip, true);
    crowdMotion = new ReplayCrowdMotion(clip);
    var observations = PovProjectiles.paths(clip);
    recorded = new ReplayFlightIndex(clip);
    bows = new ReplayBows(clip, observations, recorded);
    recorded.all.addAll(bows.inferred);
    recorded.all.addAll(ReplayCasts.recover(clip, recorded));
    recorded.all.addAll(observations);
    ground = new ReplayGround[clip.sceneChanges.size() + 1];
    Set<Integer> times = new TreeSet<>();
    for (int t = 0; t <= clip.duration; t += POSE_STEP) times.add(t);
    for (ReplayClip.Overheads event : clip.overheads) times.add(event.time);
    lastHit = new int[clip.frames.size() + 1];
    lastHit[0] = -1;
    for (int i = 0; i < clip.frames.size(); i++) {
      var frame = clip.frames.get(i);
      lastHit[i + 1] = frame.state.hit == null ? lastHit[i] : i;
      times.add(frame.time);
    }
    collectEffects(true);
    collectEffects(false);
    player.addPoseTimes(times);
    opponent.addPoseTimes(times);
    poseTimes = times.stream().mapToInt(Integer::intValue).toArray();
    primaryPoses = new ReplayTween[poseTimes.length * 2];
    crowdPoses = new ReplayTween[clip.crowd.frames.size()][];
  }

  private void collectEffects(boolean firstPoseOnly) {
    for (var kind : ReplayFlightIndex.Kind.values())
      for (var event : recorded.all)
        if (kind == event.kind) addEffect(event.effect, firstPoseOnly ? 0 : event.assetDuration());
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
      terrain.minimap = clip.pov != null;
      request.maps[i] = terrain;
      if (terrain.instance != null) continue;
      if (!ReplayInstanceAlignment.contiguous(location.chunks)) {
        if (location.chunks != null && terrain.lowerPlanes > 0) terrain.openChunks = 0;
        continue;
      }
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
    Frame previous = null;
    for (int i = 0; i < poseTimes.length; i++) {
      int t = poseTimes[i], index = clip.frameAt(t);
      Frame frame = clip.frames.get(index);
      Frame next = index + 1 < clip.frames.size() ? clip.frames.get(index + 1) : null;
      NpcData n = frame.state.npc, old = previous == null ? null : previous.state.npc;
      boolean continuous = previous != null && previous.state.visible && frame.state.visible
          && frame.time - previous.time <= 600 && clip.sceneAt(poseTimes[i - 1]) == clip.sceneAt(t);
      for (int role = 0; role < 2; role++) {
        boolean npc = role != 0;
        int slot = i * 2 + role, mesh = slot;
        ActorData actor = npc ? n == null ? null : n.actor : frame.state.actor;
        if (actor != null && frame.state.visible) {
          boolean hold = next != null && (!next.state.visible || (npc ? !sameNpc(n, next.state.npc)
              : next.state.actor.seq != actor.seq));
          Pose pose = pose(slot, npc ? -1 : frame.look, npc ? n.id : -1, actor,
              t, frame.time, starts[index][role], hold);
          if (!pose.observed) (npc ? opponent : player).gait(pose, t);
          mesh = addPrimaryPose(pose, result, shared);
        }
        ActorData prior = null;
        boolean alive = false;
        if (continuous && (npc ? n != null && old != null && n.id == old.id && ReplayImpacts.same(n, old)
            : previous.look == frame.look)) {
          ActorData a = npc ? old.actor : previous.state.actor;
          if (ReplayTween.nearby(a, actor)) prior = a;
          alive = npc ? old.hp != 0 && n.hp != 0 : previous.state.hp > 0 && frame.state.hp > 0;
        }
        primaryPoses[slot] = ReplayTween.link(i == 0 ? null : primaryPoses[slot - 2],
            prior, actor, mesh, t, alive);
      }
      previous = frame;
    }
    addCrowdPoses(result);
    return result.toArray(new Pose[0]);
  }

  private int primaryMesh(int slot) {
    ReplayTween pose = primaryPoses[slot];
    return pose == null ? slot : pose.mesh;
  }

  ReplayTween poseAt(int time, boolean npc) {
    ReplayTween pose = primaryPoses[poseIndex(time) * 2 + (npc ? 1 : 0)];
    return pose == null ? null : pose.at(time);
  }

  private int addPrimaryPose(Pose pose, List<Pose> result,
      Map<List<Integer>, Integer> shared) {
    List<Integer> key = pose.observed
        ? List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.movement,
            pose.movement < 0 ? 0 : pose.movementFrame, pose.action ? 1 : 0)
        : List.of(pose.look, pose.npc, pose.seq, pose.frame, pose.elapsed / 20,
            pose.confirmed, (pose.elapsed - pose.confirmed) / 20, pose.gait,
            pose.gait_elapsed / 20, pose.hold ? 1 : 0);
    int id = shared.computeIfAbsent(key, k -> pose.id);
    if (id == pose.id) result.add(pose);
    return id;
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
          if (!denseCrowd || firstCrowdPose.size() < MAX_DENSE_POSES) {
            List<Pose> target = !denseCrowd || firstCrowdPose.putIfAbsent(member.model, id) == null ? result : extra;
            if (target == result || extra.size() < MAX_DENSE_POSES - firstCrowdPose.size())
              target.add(pose(id, look, npc, actor, 0, 0, 0, false));
          }
        }
        int j = crowdMotion.frames[index][i].previousIndex;
        poses[i] = ReplayTween.link(j < 0 ? null : crowdPoses[index - 1][j],
            j < 0 ? null : clip.crowd.frames.get(index - 1).members[j].actor,
            actor, id, frame.time, true);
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

  private static boolean sameNpc(NpcData a, NpcData b) {
    return a != null && b != null && a.id == b.id && ReplayImpacts.same(a, b)
        && sameSequences(a.actor, b.actor);
  }

  private static TerrainMap map(Location location) {
    TerrainMap map = new TerrainMap();
    map.x = location.x;
    map.y = location.y;
    map.instance = location.instance;
    int[] active = map.instance == null ? location.chunks : map.instance.chunks[location.plane];
    map.tiles = tiles(map, active, location.plane, false);
    if (map.instance != null) {
      map.lowerPlanes = location.plane;
      if (map.instance.bridges != null && !map.instance.bridges.isEmpty())
        map.bridgeTiles = tiles(map, map.instance.chunks[location.plane + 1], location.plane + 1, true);
    } else {
      for (int[] tile : map.tiles) {
        if (tile != null && tile[2] == location.plane) {
          map.lowerPlanes = location.plane;
          break;
        }
      }
    }
    return map;
  }

  static int[][] tiles(TerrainMap map, int[] chunks, int plane, boolean bridge) {
    int[][] tiles = new int[ReplayGround.GRID * ReplayGround.GRID][];
    for (int i = 0; i < ReplayGround.GRID; i++) {
      for (int j = 0; j < ReplayGround.GRID; j++) {
        int x = map.x - ReplayGround.RADIUS + i, y = map.y - ReplayGround.RADIUS + j;
        if (x < 0 || y < 0 || x >= 16384 || y >= 16384) continue;
        if (bridge && !map.instance.bridge(x, y)) continue;
        tiles[i * ReplayGround.GRID + j] = template(map, chunks, plane, x, y);
      }
    }
    return tiles;
  }

  void addTerrain(ReplayLand.Terrain map) {
    ReplayGround top = ground[map.index];
    if (map.background && top == null) return;
    ReplayGround layer = new ReplayGround(map, clip.location(map.index));
    if (map.background) {
      layer.below = top.below;
      top.below = layer;
    } else ground[map.index] = layer;
  }

  private static int[] template(TerrainMap map, int[] chunks, int plane, int x, int y) {
    if (chunks == null) return new int[] {x, y, plane, 0};
    int index = map.instance == null ? map.chunkAt(x, y) : map.instance.chunkAt(x, y);
    if (index < 0 || index >= chunks.length) return null;
    int chunk = chunks[index];
    if (chunk < 0 || chunk >>> 26 != 0) return null;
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
    ReplayImpacts.align(clip, recorded);
    var paths = new ReplayMotion.Paths(clip, player, opponent, crowdMotion);
    boolean[] matched = null;
    for (var event : recorded.all) {
      if (event.kind == ReplayFlightIndex.Kind.RECORDED && !event.overlaps(clip.duration)) continue;
      var shot = event.crowd();
      int[] release = shot == null ? null : bows.anchor(shot, arenaPlayback, meshes, effectMesh(event.effect, 0));
      Flight flight = new Flight(event, paths, ground[event.scene], release);
      if (event.trace == null) flights.add(flight);
      else {
        if (matched == null) matched = new boolean[flights.size()];
        ReplayFlightIndex.mergeMeasured(clip, event, flight, flights, matched);
      }
    }
  }

  boolean hasPlayerModel() {
    for (int i = 0; i < primaryPoses.length; i += 2) {
      ReplayMesh mesh = meshes.get(primaryMesh(i));
      if (mesh != null && mesh.faceCount() > 0) return true;
    }
    return false;
  }

  boolean cached() {
    for (ReplayGround map : ground) if (map == null) return false;
    for (int i = 0; i < poseTimes.length; i++) {
      KillCamRuntime.State state = clip.frames.get(clip.frameAt(poseTimes[i])).state;
      if (state.visible && (!meshes.containsKey(primaryMesh(2 * i))
          || (state.npc != null && !meshes.containsKey(primaryMesh(2 * i + 1))))) return false;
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
    if (clip.pov != null) {
      int[] recorded = clip.pov.at(PovTrack.CAM,time);
      if (recorded.length==12) return PovProjection.manual(recorded);
    }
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
    renderPixels(raster, id, time, playback, null);
  }

  void renderPixels(ReplayRaster raster, int id, int time, ReplayPlayback playback, ReplayPair.Partner partner) {
    int i = clip.frameAt(time), scene = clip.sceneAt(time);
    Frame a = clip.frames.get(i), b = next(a, i);
    Location location = clip.location(scene);
    ReplayGround land = ground[scene];
    ReplayArena.Frame arenaFrame = arenaPlayback.frameAt(time, scene);
    NpcData n = a.state.npc, nextNpc = b.state.npc;
    int crowdIndex = clip.crowd.frameAt(time);
    boolean crowdVisible = crowdIndex >= 0 && clip.sceneAt(clip.crowd.frames.get(crowdIndex).time) == scene;
    Member paired = partner != null && a.state.visible && crowdVisible ? partner.member(clip, crowdIndex, time) : null;
    int pairedLevel = paired == null || clip.sharedNames.combat(paired.key) != 0 ? 0
        : ReplayMenu.combat(partner.source.clip.displayLevels(time));
    float[] xy = player.position(time, a.state.actor, location);
    float[] enemy = n == null ? null : opponent.position(time, n.actor, location);
    NpcData observedNpc = n != null && (n.crowdKey >= 0 || n.actor.motion != null) ? n : null;
    boolean drawOpponent = enemy != null && (observedNpc != null || !crowdVisible
        || !containsNpc(clip.crowd.frames.get(crowdIndex), n));
    float blend = ReplayMotion.blend(a, b, time);
    float playerYaw = player.observedYaw(time, a.state.actor);
    float opponentYaw = !drawOpponent ? 0 : observedNpc != null ? opponent.observedYaw(time, n.actor)
        : nextNpc != null && nextNpc.id == n.id ? angle(n.actor.yaw, nextNpc.actor.yaw, blend) : n.actor.yaw;
    Camera camera = playback.camera == null ? camera(time) : playback.camera;
    ReplayMesh olm = drawOpponent ? arenaPlayback.olmMesh(arenaFrame, n.id, meshes) : null;
    float x = clamp(xy[0] + camera.x, 0, ReplayGround.SIDE), y = clamp(xy[1] + camera.y, 0, ReplayGround.SIDE);
    raster.setBrightness(brightness);
    raster.textureTime = time;
    float floorHeight = height(land,x,y);
    int[] recorded=playback.camera==null && clip.pov!=null ? clip.pov.at(PovTrack.CAM,time):PovTrack.NONE;
    raster.sizeFor(recorded);
    boolean pov = playback.camera==null && clip.pov!=null &&
        PovProjection.apply(clip,raster,time,xy[0],xy[1],height(land,xy[0],xy[1]));
    if(!pov) raster.reset(x, y, floorHeight + 95, camera.yaw, camera.pitch, camera.distance);
    if(pov && land!=null && (PovProjection.fixed(recorded) || PovProjection.resizable(recorded))){
      if(mappedLand!=land){
        minimapTerrain=PovMinimap.terrain(land,location);
        mappedLand=land;
      }
      if(raster.targets.minimap==null)raster.targets.minimap=new PovMinimap();
      raster.targets.minimap.begin(minimapTerrain,xy[0],xy[1],clip.loot,land.map.minimap);
    }
    raster.targets.npcs = npcOptions;
    if (pov && clip.pov.total(PovTrack.MENU) != 0 && clip.pov.total(PovTrack.OPTIONS) == 0) {
      PovTrack.Row row = clip.pov.row(PovTrack.MENU, time);
      if (row != null && scene == clip.sceneAt(row.t)) {
        if (row != menuRow) {
          menuRow = row;
          recordedMenu = PovLegacyMenu.resolve(clip, time, player, opponent, crowdMotion, land, npcOptions);
        }
        raster.targets.recordedMenu = recordedMenu;
      }
    }
    float[][] subject = a.state.visible ? playerDepthSamples(raster, land, xy, time) : null;
    float playerHeight = 175, npcHeight = 175;
    do {
      playerBars = 0;
      partnerBar = -1;
      if (land != null) {
        for (ReplayGround layer = land; layer != null; layer = layer.below)
          raster.ground(layer, textures);
        arenaPlayback.floor(arenaFrame, raster, land, location, meshes, textures);
        if (a.state.visible) {
          raster.contactShadow(land, xy[0], xy[1]);
          if (drawOpponent && olm == null) raster.contactShadow(land, enemy[0], enemy[1]);
        }
      }
      drawScenery(raster, land, location, arenaFrame, subject);
      if (land != null)
        for (ReplayGround layer = land.below; layer != null; layer = layer.below)
          drawScenery(raster, layer, location, null, subject);
      drawLoot(raster, land, time);
      if (a.state.visible) {
        raster.targets.actor(-1, clip.name, xy[0], xy[1]);
        playerHeight = actor(raster, land, time, false, xy, playerYaw);
        raster.targets.current = 0;
        if (olm != null) {
          npcHeight = olm.height;
        } else if (drawOpponent) {
          raster.targets.actor(n.id, null, enemy[0], enemy[1]);
          npcHeight = actor(raster, land, time, true, enemy, opponentYaw);
          raster.targets.current = 0;
        }
        if (crowdVisible) drawCrowd(raster, land, time, location, crowdIndex, observedNpc, arenaFrame, paired, pairedLevel);
        drawFlights(raster, scene, time);
        arenaPlayback.actorsAndImpacts(arenaFrame, time, scene, raster, land, location, meshes, textures,
            xy, playerYaw, drawOpponent ? enemy : null, opponentYaw);
      }
    } while (raster.repeatForTransparency());
    raster.drawTranslucentFaces();
    ReplayClip.Health health = clip.healthAt(time);
    if (a.state.visible) {
      OverheadData icons = clip.overheadAt(time);
      ReplayDecoration.overheads(raster, sprites, xy, height(land, xy[0], xy[1]) + playerHeight,
          icons == null ? null : icons.player, health.hp, icons != null && icons.player_bar ? health.max : 0);
      if (enemy != null)
        ReplayDecoration.overheads(raster, sprites, enemy, height(land, enemy[0], enemy[1]) + npcHeight,
            icons == null ? null : icons.npc, n.hp, n.scale);
    }
    for (int bar = 0; bar < playerBars; bar++) {
      OverheadData icons = bar == partnerBar ? partner.source.clip.overheadAt(time) : null;
      if (icons != null && icons.player.length > 0) raster.partnerIcons = true;
      ReplayDecoration.overheads(raster, icons == null ? sprites : partner.source.sprites,
          barPositions[bar], barHeights[bar], icons == null ? null : icons.player, barFills[bar], ReplayPrecision.BAR_WIDTH);
    }
    if (a.state.visible) drawHits(raster, land, scene, time, i, xy, enemy, crowdVisible ? crowdIndex : -1);
    ByteBuffer frame = raster.header.clear();
    frame.putInt(id).put((byte) ((playback.playing ? 1 : 0) | (playback.camera == null ? 0 : 2) | (pov ? 4 : 0)))
        .put((byte) playback.speed).putShort((short) time).putShort((short) health.hp).putShort((short) health.max);
  }

  private void drawLoot(ReplayRaster raster, ReplayGround land, int time) {
    int facesLeft = 100_000;
    for (int i = 0; i < loot.length; i++) {
      ReplayLoot.Drop drop = clip.loot.drops.get(i);
      if (!drop.visible(time)) continue;
      float x = drop.tile / ReplayLoot.SIDE + .5f, y = drop.tile % ReplayLoot.SIDE + .5f;
      float z = height(land, x, y) + 2;
      float[] p = raster.project(x * 128, y * 128, z);
      if (p[2] <= 0 || p[0] < 0 || p[0] >= raster.width || p[1] < 0 || p[1] >= raster.height)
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
      ReplayArena.Frame arenaFrame, float[][] subject) {
    Set<Integer> occludedTiles = new HashSet<>();
    drawScenery(raster, land, location, arenaFrame, subject, false, occludedTiles);
    drawScenery(raster, land, location, arenaFrame, subject, true, occludedTiles);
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
    ReplayMesh pose = meshes.get(primaryMesh(poseIndex(time) * 2));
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

  private boolean isPrimaryNpc(Member member, NpcData npc) {
    if (npc == null) return false;
    if (!legacyDemoKeys) return member.key == npc.crowdKey;
    return member.model == npc.id && member.actor.x == npc.actor.x && member.actor.y == npc.actor.y;
  }

  private void drawCrowd(ReplayRaster raster, ReplayGround land, int time,
      Location location, int index, NpcData observedNpc, ReplayArena.Frame arenaFrame, Member paired, int pairedLevel) {
    ReplayCrowd.Frame frame = clip.crowd.frames.get(index);
    for (int i = 0; i < frame.members.length; i++) {
      Member member = frame.members[i];
      if (arenaFrame != null && ReplayArena.tornado(member.model)) continue;
      if (arenaPlayback.olmMesh(arenaFrame, member.model, meshes) != null) continue;
      if (isPrimaryNpc(member, observedNpc)) continue;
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
      int level = member.model < 0 ? names.combat(member.key) : 0;
      if (member == paired && level == 0) level = pairedLevel;
      raster.targets.actor(member.model, label, x, y, level, member.key);
      if (mesh != null && land != null) raster.contactShadow(land, x, y);
      float modelHeight = drawActor(raster, time, mesh, pose, x, y, z, yaw, member.model >= 0, denseCrowd);
      if (mesh != null)
        arenaPlayback.actorEffects(member.actor.spots, bows, time, raster, meshes, textures, x, y, z, yaw);
      int fill = member.actor.barAt(time - frame.time);
      if (member.model < 0 && (fill >= 0 || member == paired) && playerBars < barFills.length) {
        if (member == paired) partnerBar = playerBars;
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
    return drawActor(raster, time, mesh, pose, xy[0], xy[1], height(land, xy[0], xy[1]), yaw, npc, false);
  }

  private float drawActor(ReplayRaster raster, int time, ReplayMesh mesh, ReplayTween pose,
      float x, float y, float floor, float yaw, boolean npc, boolean dense) {
    if (mesh == null) {
      raster.dot(raster.project(x * 128, y * 128, floor + 80), 7, npc ? 0x97a64b : 0x68b4d7);
      return 175;
    }
    ReplayMesh tween = target(mesh, pose);
    float fraction = tween == null ? 0 : pose.fraction(time);
    raster.crowdMesh(mesh, tween, fraction, textures, x, y, floor, yaw, dense);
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
      int phase = flight.modelAge(age);
      if (trident) phase %= ReplayTrident.LOOP_MS;
      int at = phase / step * step;
      ReplayMesh mesh = effectMesh(flight.spot, at);
      if (mesh == null) mesh = effectMesh(flight.spot,0);
      if (mesh == null) continue;
      ReplayMesh next = effectMesh(flight.spot, trident ? (at + step) % ReplayTrident.LOOP_MS : at + step);
      float[] pose = flight.at(age);
      if (trident && !flight.measured()) ReplayTrident.alignMesh(pose);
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
      int member = -1;
      if (frame.state.hitPlayer >= 0) {
        member = clip.crowd.playerIndex(crowdIndex, frame.state.hitPlayer);
        if (member < 0) continue;
      } else if (target == 1) {
        NpcData recipient = frame.state.npc, current = clip.frames.get(index).state.npc;
        if (recipient == null) continue;
        if (current == null || !ReplayImpacts.same(ReplayImpacts.recipient(clip, frame, time), ReplayImpacts.identity(current))) {
          if (recipient.crowdKey < 0 || crowdIndex < 0 || current != null && recipient.crowdKey == current.crowdKey) continue;
          var crowd = clip.crowd.frames.get(crowdIndex);
          member = crowdMotion.memberIndex(crowdIndex, crowd, recipient.crowdKey);
          if (member < 0 || crowd.members[member].model < 0) continue;
        }
      }
      if (member >= 0) {
        target = 2 + member;
        ReplayCrowdMotion.Sample motion = crowdMotion.frames[crowdIndex][member];
        Location origin = clip.location(scene);
        pos = new float[] {motion.x(time)-origin.x+ReplayGround.RADIUS+.5f,
            motion.y(time)-origin.y+ReplayGround.RADIUS+.5f};
      }
      int slot = hitSlots[target];
      if (pos == null || slot >= 4) continue;
      float[] p = raster.spritePoint(pos[0] * 128, pos[1] * 128, height(land, pos[0], pos[1]) + 145);
      if (p[2] <= 0) continue;
      if (raster.hits.add(sprites, style, p[0], p[1], hit[1], time - frame.time, slot, target))
        hitSlots[target]++;
    }
    raster.hits.finish(raster);
  }

  private static float height(ReplayGround ground, float x, float y) {
    return ground == null ? 0 : ground.height(x, y);
  }
}
