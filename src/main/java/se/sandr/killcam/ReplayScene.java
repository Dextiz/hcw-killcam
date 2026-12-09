package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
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
  final ReplayClip clip;
  final ReplayGround[] ground;
  final Map<Integer, ReplayMesh> meshes = new HashMap<>();
  final Map<Integer, ReplayMesh.Texture> textures = new HashMap<>();
  final Map<Integer, ReplayDecoration.Sprite> sprites = new HashMap<>();
  final Map<Integer, ReplaySprites.Style> hitsplats = new HashMap<>();
  private final Map<Integer, CacheRequest.Effect> effects = new LinkedHashMap<>();
  private final List<ReplayMotion.Flight> flights = new ArrayList<>();
  private final int[] poseTimes;
  private final ReplayMotion player, opponent;

  ReplayScene(ReplayClip clip) {
    this.clip = clip;
    player = new ReplayMotion(clip, false);
    opponent = new ReplayMotion(clip, true);
    ground = new ReplayGround[clip.sceneChanges.size() + 1];
    Set<Integer> times = new TreeSet<>();
    for (int t = 0; t <= clip.duration; t += POSE_STEP) times.add(t);
    for (ReplayClip.Overheads event : clip.overheads) times.add(event.time);
    for (ReplayClip.Frame frame : clip.frames) {
      times.add(frame.time);
      ShotData shot = frame.state.shot;
      if (shot == null || shot.id < 0) continue;
      for (int age = 0; age <= shot.duration && effects.size() < 1024; age += ReplayMotion.EFFECT_STEP) {
        int key = effectKey(shot.id, age);
        if (effects.containsKey(key)) continue;
        CacheRequest.Effect effect = new CacheRequest.Effect();
        effect.id = -1 - effects.size();
        effect.spot = shot.id;
        effect.elapsed = age;
        effects.put(key, effect);
      }
    }
    player.addPoseTimes(times);
    opponent.addPoseTimes(times);
    poseTimes = times.stream().mapToInt(Integer::intValue).toArray();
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
    return request;
  }

  private CacheRequest.Pose[] poses() {
    List<CacheRequest.Pose> result = new ArrayList<>();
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
      player.gait(pose, t);
      result.add(pose);
      NpcData n = frame.state.npc;
      if (n != null) {
        CacheRequest.Pose npc = pose(i * 2 + 1, -1, n.id, n.actor, t, frame.time, starts[index][1],
            next != null && (end || !sameNpc(n, next.state.npc)));
        opponent.gait(npc, t);
        result.add(npc);
      }
    }
    return result.toArray(new CacheRequest.Pose[0]);
  }

  private static CacheRequest.Pose pose(int id, int look, int npc, ActorData a, int time, int event,
      int anchor, boolean hold) {
    CacheRequest.Pose p = new CacheRequest.Pose();
    p.id = id;
    p.look = look;
    p.npc = npc;
    p.seq = a.seq;
    p.frame = a.frame;
    p.elapsed = time - anchor;
    p.confirmed = event - anchor;
    p.hold = hold;
    return p;
  }

  private static boolean samePose(ActorData a, ActorData b) {
    return a.seq == b.seq && a.frame == b.frame;
  }

  private static boolean sameNpc(NpcData a, NpcData b) {
    return a != null && b != null && a.id == b.id && a.actor.seq == b.actor.seq;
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
  }

  boolean cached() {
    for (ReplayGround map : ground) if (map == null) return false;
    for (int i = 0; i < poseTimes.length; i++) {
      KillCamRuntime.State state = clip.frames.get(clip.frameAt(poseTimes[i])).state;
      if (state.visible && (!meshes.containsKey(2 * i)
          || (state.npc != null && !meshes.containsKey(2 * i + 1)))) return false;
    }
    return true;
  }

  private ReplayClip.Frame next(ReplayClip.Frame frame, int index) {
    if (index + 1 >= clip.frames.size()) return frame;
    ReplayClip.Frame b = clip.frames.get(index + 1);
    return clip.sceneAt(b.time) == clip.sceneAt(frame.time) ? b : frame;
  }

  ReplayPlayback.Camera camera(int time) {
    int i = clip.frameAt(time);
    ReplayClip.Frame a = clip.frames.get(i), b = next(a, i);
    float t = ReplayMotion.blend(a, b, time);
    return new ReplayPlayback.Camera(angle(a.state.camera[0], b.state.camera[0], t),
        angle(a.state.camera[1], b.state.camera[1], t), mix(a.state.camera[2], b.state.camera[2], t));
  }

  byte[] render(ReplayRaster raster, int id, int time, ReplayPlayback playback) {
    int i = clip.frameAt(time), scene = clip.sceneAt(time);
    ReplayClip.Frame a = clip.frames.get(i), b = next(a, i);
    ReplayClip.Location location = clip.location(scene);
    ReplayGround land = ground[scene];
    NpcData n = a.state.npc, nextNpc = b.state.npc;
    float[] xy = player.position(time, a.state.actor, location);
    float[] enemy = n == null ? null : opponent.position(time, n.actor, location);
    float blend = ReplayMotion.blend(a, b, time);
    ReplayPlayback.Camera camera = playback.camera == null ? camera(time) : playback.camera;
    float x = clamp(xy[0] + camera.x, 0, ReplayGround.SIDE), y = clamp(xy[1] + camera.y, 0, ReplayGround.SIDE);
    raster.reset(x, y, height(land, x, y) + 95, camera.yaw, camera.pitch, camera.distance);
    if (land != null) {
      raster.ground(land, textures);
      if (a.state.visible) {
        raster.contactShadow(land, xy[0], xy[1]);
        if (enemy != null) raster.contactShadow(land, enemy[0], enemy[1]);
      }
      for (double[] prop : land.map.props) {
        ReplayMesh mesh = meshes.get((int) prop[0]);
        if (mesh == null) continue;
        float px = (float) prop[1] - location.x + ReplayGround.RADIUS;
        float py = (float) prop[2] - location.y + ReplayGround.RADIUS;
        raster.mesh(mesh, null, 0, textures, px, py, land.height(px, py), (float) prop[3], 0);
      }
    }
    float playerHeight = 175, npcHeight = 175;
    if (a.state.visible) {
      playerHeight = actor(raster, land, time, false, xy, angle(a.state.actor.yaw, b.state.actor.yaw, blend));
      if (enemy != null) {
        float yaw = nextNpc != null && nextNpc.id == n.id ? angle(n.actor.yaw, nextNpc.actor.yaw, blend) : n.actor.yaw;
        npcHeight = actor(raster, land, time, true, enemy, yaw);
      }
    }
    drawFlights(raster, scene, time);
    if (a.state.visible) {
      OverheadData icons = clip.overheadAt(time);
      ReplayDecoration.overheads(raster, sprites, xy, height(land, xy[0], xy[1]) + playerHeight,
          icons == null ? null : icons.player, a.state.hp, icons != null && icons.player_bar ? a.state.max_hp : 0);
      if (enemy != null)
        ReplayDecoration.overheads(raster, sprites, enemy, height(land, enemy[0], enemy[1]) + npcHeight,
            icons == null ? null : icons.npc, n.hp, n.scale);
      drawHits(raster, land, scene, time, i, xy, enemy);
    }
    ByteBuffer frame = ByteBuffer.allocate(12 + raster.rgb.length * 3);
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

  private float actor(ReplayRaster raster, ReplayGround land, int time, boolean npc, float[] xy, float yaw) {
    int step = Arrays.binarySearch(poseTimes, time);
    if (step < 0) step = -step - 2;
    int id = step * 2 + (npc ? 1 : 0);
    ReplayMesh mesh = meshes.get(id);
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
          && (npc ? sameNpc(a.state.npc, b.state.npc) : a.look == b.look && a.state.actor.seq == b.state.actor.seq)) {
        ReplayMesh candidate = meshes.get(id + 2);
        if (mesh.compatible(candidate)) {
          tween = candidate;
          fraction = (float) (time - first) / (next - first);
        }
      }
    }
    raster.mesh(mesh, tween, fraction, textures, xy[0], xy[1], floor, yaw, 0);
    return tween == null ? mesh.height : mix(mesh.height, tween.height, fraction);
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
