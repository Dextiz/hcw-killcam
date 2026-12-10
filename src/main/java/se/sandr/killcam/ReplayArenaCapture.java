package se.sandr.killcam;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Actor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.Client;
import net.runelite.api.GameObject;
import net.runelite.api.GraphicsObject;
import net.runelite.api.GroundObject;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import se.sandr.killcam.ReplayArena.Floor;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayArena.Snapshot;
import se.sandr.killcam.ReplayArena.Tornado;

/** Samples visible hazards and spot animations from the recording client. */
final class ReplayArenaCapture {
  private static final int RANGE = 16;
  private Scene scene;
  private WorldPoint center;
  private boolean floorDirty = true;
  private final ReplayObjectsCapture objects = new ReplayObjectsCapture();
  private List<Floor> floor = List.of();
  private Snapshot current = Snapshot.EMPTY;

  Snapshot current() { return current; }

  void reset() {
    scene = null;
    center = null;
    floorDirty = true;
    floor = List.of();
    current = Snapshot.EMPTY;
    objects.reset();
  }

  void sceneObjectChanged(TileObject object) {
    if (ReplayArena.dangerFloor(object.getId())) floorDirty = true;
    else objects.changed(object);
  }

  boolean sample(Client client, Player player, NPC opponent) {
    WorldView view = player.getWorldView();
    LocalPoint point = player.getLocalLocation();
    if (view == null || point == null || view.getScene() == null) return false;
    int plane = player.getWorldLocation().getPlane();
    WorldPoint position = WorldPoint.fromLocal(view, point.getX(), point.getY(), plane);
    if (scene != view.getScene() || center == null || center.distanceTo(position) > 4 || floorDirty) {
      scene = view.getScene();
      center = position;
      floor = readFloor(view, point, plane);
      floorDirty = false;
    }

    List<Tornado> tornadoes = new ArrayList<>();
    for (NPC npc : view.npcs()) {
      if (!ReplayArena.tornado(npc.getId()) || npc.getWorldLocation().distanceTo(position) > RANGE) continue;
      LocalPoint local = npc.getLocalLocation();
      if (local == null) continue;
      int seq = npc.getAnimation();
      int frame = seq >= 0 ? npc.getAnimationFrame() : npc.getPoseAnimationFrame();
      if (seq < 0) seq = npc.getPoseAnimation();
      tornadoes.add(new Tornado(npc.getIndex(), npc.getId(), worldX(view, local), worldY(view, local),
          npc.getCurrentOrientation() & 2047, seq, Math.max(0, frame)));
      if (tornadoes.size() == ReplayArena.MAX_TORNADOES) break;
    }
    tornadoes.sort(java.util.Comparator.comparingInt(tornado -> tornado.index));

    List<Impact> impacts = new ArrayList<>();
    int cycle = client.getGameCycle();
    readActorEffects(view, player, cycle, impacts);
    if (opponent != null && opponent.getWorldView() == view && opponent.getWorldLocation().getPlane() == plane)
      readActorEffects(view, opponent, cycle, impacts);
    if (view.getGraphicsObjects() != null) {
      for (GraphicsObject effect : view.getGraphicsObjects()) {
        if (impacts.size() >= ReplayArena.MAX_IMPACTS) break;
        if (effect.finished() || effect.getLevel() != plane || effect.getStartCycle() > cycle
            || effect.getId() < 0 || effect.getAnimationFrame() < 0) continue;
        LocalPoint local = effect.getLocation();
        if (local == null || local.distanceTo(point) > RANGE * Perspective.LOCAL_TILE_SIZE) continue;
        int height = Perspective.getTileHeight(client, local, plane) - effect.getZ();
        impacts.add(new Impact(effect.getId(), worldX(view, local), worldY(view, local), height,
            effect.getAnimationFrame()));
      }
    }

    Snapshot sampled = new Snapshot(floor, List.copyOf(tornadoes), List.copyOf(impacts),
        objects.sample(client, view, point, plane, position));
    if (sampled.equals(current)) return false;
    current = sampled;
    return true;
  }

  private static void readActorEffects(WorldView view, Actor actor, int cycle, List<Impact> effects) {
    LocalPoint point = actor.getLocalLocation();
    if (point == null || actor.getSpotAnims() == null) return;
    for (ActorSpotAnim anim : actor.getSpotAnims()) {
      if (effects.size() >= ReplayArena.MAX_IMPACTS) break;
      if (anim.getId() >= 0 && anim.getFrame() >= 0 && anim.getStartCycle() <= cycle) {
        effects.add(new Impact(anim.getId(), worldX(view, point), worldY(view, point),
            anim.getHeight(), anim.getFrame()));
      }
    }
  }

  private static List<Floor> readFloor(WorldView view, LocalPoint position, int plane) {
    Tile[][][] tiles = view.getScene().getTiles();
    if (tiles == null || plane >= tiles.length || tiles[plane] == null) return List.of();
    Tile[][] level = tiles[plane];
    Map<Integer, Floor> floor = new LinkedHashMap<>();
    int sceneX = position.getSceneX(), sceneY = position.getSceneY();
    for (int x = Math.max(0, sceneX - RANGE); x < level.length && x <= sceneX + RANGE; x++) {
      for (int y = Math.max(0, sceneY - RANGE); y < level[x].length && y <= sceneY + RANGE; y++) {
        Tile tile = level[x][y];
        if (tile == null) continue;
        GroundObject ground = tile.getGroundObject();
        if (ground != null) putFloor(floor, ground, ground.getConfig());
        GameObject[] objects = tile.getGameObjects();
        if (objects == null) continue;
        for (GameObject object : objects) if (object != null) putFloor(floor, object, object.getConfig());
      }
    }
    return List.copyOf(floor.values());
  }

  private static void putFloor(Map<Integer, Floor> floor, TileObject object, int config) {
    if (!ReplayArena.dangerFloor(object.getId()) || floor.size() >= ReplayArena.MAX_FLOORS) return;
    WorldPoint position = object.getWorldLocation();
    if (position == null) return;
    int x = position.getX(), y = position.getY();
    floor.put(x << 14 | y, new Floor(x, y, object.getId(), config & 31, (config >> 6 & 3) * 512));
  }

  private static int worldX(WorldView view, LocalPoint point) {
    return view.getBaseX() * Perspective.LOCAL_TILE_SIZE + point.getX();
  }

  private static int worldY(WorldView view, LocalPoint point) {
    return view.getBaseY() * Perspective.LOCAL_TILE_SIZE + point.getY();
  }
}
