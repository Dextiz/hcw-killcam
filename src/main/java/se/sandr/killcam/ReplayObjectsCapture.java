package se.sandr.killcam;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Animation;
import net.runelite.api.Client;
import net.runelite.api.DecorativeObject;
import net.runelite.api.DynamicObject;
import net.runelite.api.GameObject;
import net.runelite.api.GroundObject;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Renderable;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WallObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;

/** Watches the few scene objects whose visible state differs from the cache map. */
final class ReplayObjectsCapture {
  private static final int RANGE = 12;
  private final Map<Integer, Boolean> doorIds = new HashMap<>();
  private final Set<PropKey> tracked = new LinkedHashSet<>();
  private Map<PropKey, List<Part>> nearby = Map.of();
  private List<Prop> currentProps = List.of();
  private Scene scene;
  private WorldPoint center;
  private int baseX, baseY;
  private final BitSet changedTiles = new BitSet();
  private boolean rescan = true;

  void reset() {
    tracked.clear();
    nearby = Map.of();
    currentProps = List.of();
    scene = null;
    center = null;
    changedTiles.clear();
    rescan = true;
  }

  void changed(TileObject object) {
    if (center == null || rescan) return;
    WorldPoint where = object.getWorldLocation();
    if (where == null) {
      rescan = true;
      return;
    }
    if (where.getPlane() != center.getPlane()) return;
    int x = where.getX(), y = where.getY();
    if (object instanceof GameObject) {
      // Multi-tile objects are indexed by their minimum tile, not their centre.
      net.runelite.api.Point origin = ((GameObject) object).getSceneMinLocation();
      if (origin == null) {
        rescan = true;
        return;
      }
      x = baseX + origin.getX();
      y = baseY + origin.getY();
    }
    int dx = x - center.getX(), dy = y - center.getY();
    if (Math.abs(dx) <= RANGE && Math.abs(dy) <= RANGE) changedTiles.set(index(dx, dy));
    else if (Math.abs(dx) <= RANGE + 2 && Math.abs(dy) <= RANGE + 2) rescan = true;
  }

  private static int index(int dx, int dy) {
    return (dx + RANGE) * (RANGE * 2 + 1) + dy + RANGE;
  }

  List<Prop> sample(Client client, WorldView view, LocalPoint position, int plane, WorldPoint world) {
    Scene current = view.getScene();
    if (scene != current || baseX != view.getBaseX() || baseY != view.getBaseY()
        || center != null && center.getPlane() != plane) {
      reset();
      scene = current;
      baseX = view.getBaseX();
      baseY = view.getBaseY();
    }
    if (rescan || !changedTiles.isEmpty() || center == null || center.distanceTo(world) > 4)
      refresh(client, view, position, plane, world);
    for (Map.Entry<PropKey, List<Part>> entry : nearby.entrySet()) {
      if (tracked.size() >= ReplayArena.MAX_PROPS) break;
      for (Part part : entry.getValue()) {
        if (part.renderable() instanceof DynamicObject) {
          tracked.add(entry.getKey());
          break;
        }
      }
    }
    List<Prop> props = new ArrayList<>();
    for (PropKey key : tracked) {
      List<Part> parts = nearby.get(key);
      if (parts == null) props.add(Prop.absent(key));
      else for (Part part : parts) props.add(part.state(client, key, baseX, baseY));
      if (props.size() >= ReplayArena.MAX_PROPS) break;
    }
    if (props.size() > ReplayArena.MAX_PROPS) props.subList(ReplayArena.MAX_PROPS, props.size()).clear();
    if (!props.equals(currentProps)) currentProps = List.copyOf(props);
    return currentProps;
  }

  private void refresh(Client client, WorldView view, LocalPoint position, int plane, WorldPoint world) {
    boolean partial = !rescan && world.equals(center);
    Map<PropKey, List<Part>> visible = scan(view, position, plane, partial ? changedTiles : null);
    tracked.removeIf(key -> !near(world, key));
    if (center != null) {
      var old = nearby.keySet().iterator();
      while (old.hasNext()) {
        PropKey key = old.next();
        if (partial && !changedTiles.get(index(key.x - world.getX(), key.y - world.getY()))) continue;
        if (near(world, key) && !visible.containsKey(key)) {
          track(key);
          if (partial) old.remove();
        }
      }
      for (PropKey key : visible.keySet()) {
        List<Part> previous = nearby.get(key), next = visible.get(key);
        if (near(center, key) && (previous == null || previous.size() != next.size()
            || previous.get(0).yaw != next.get(0).yaw)) track(key);
      }
    }
    for (PropKey key : visible.keySet()) {
      if (key.type <= 3 || key.type == 10 || key.type == 11) {
        if (doorIds.computeIfAbsent(key.id, id -> isDoor(client.getObjectDefinition(id)))) track(key);
      }
    }
    if (partial) nearby.putAll(visible);
    else nearby = visible;
    center = world;
    changedTiles.clear();
    rescan = false;
  }

  private void track(PropKey key) {
    if (tracked.size() < ReplayArena.MAX_PROPS) tracked.add(key);
  }

  private static boolean near(WorldPoint center, PropKey key) {
    return Math.abs(center.getX() - key.x) <= RANGE && Math.abs(center.getY() - key.y) <= RANGE;
  }

  private static boolean isDoor(ObjectComposition definition) {
    if (definition == null || definition.getName() == null) return false;
    String name = definition.getName().toLowerCase(Locale.ROOT);
    return name.endsWith("door") || name.endsWith("gate") || name.endsWith("portcullis");
  }

  private static Map<PropKey, List<Part>> scan(WorldView view, LocalPoint point, int plane, BitSet changed) {
    Map<PropKey, List<Part>> result = new LinkedHashMap<>();
    Tile[][][] tiles = view.getScene().getTiles();
    if (tiles == null || plane < 0 || plane >= tiles.length || tiles[plane] == null) return result;
    Tile[][] level = tiles[plane];
    int sx = point.getSceneX(), sy = point.getSceneY();
    for (int x = Math.max(0, sx - RANGE); x < level.length && x <= sx + RANGE; x++) {
      for (int y = Math.max(0, sy - RANGE); y < level[x].length && y <= sy + RANGE; y++) {
        if (changed != null && !changed.get(index(x - sx, y - sy))) continue;
        Tile tile = level[x][y];
        if (tile == null) continue;
        int wx = view.getBaseX() + x, wy = view.getBaseY() + y;
        WallObject wall = tile.getWallObject();
        if (wall != null) put(result, wx, wy, wall, wall.getConfig(), wall.getRenderable2() != null);
        DecorativeObject decoration = tile.getDecorativeObject();
        if (decoration != null) {
          put(result, wx, wy, decoration, decoration.getConfig(), decoration.getRenderable2() != null);
        }
        GroundObject ground = tile.getGroundObject();
        if (ground != null) put(result, wx, wy, ground, ground.getConfig(), false);
        GameObject[] objects = tile.getGameObjects();
        if (objects == null) continue;
        for (GameObject object : objects) {
          if (object != null && object.getSceneMinLocation().getX() == x && object.getSceneMinLocation().getY() == y)
            put(result, wx, wy, object, object.getConfig(), false);
        }
      }
    }
    return result;
  }

  private static void put(Map<PropKey, List<Part>> result, int x, int y, TileObject object, int config,
      boolean twoParts) {
    int type = config & 31;
    if (ReplayArena.gauntletFloor(object.getId()) || type >= 12 && type <= 17) return;
    PropKey key = new PropKey(x, y, object.getId(), type);
    int yaw = (config >> 6 & 3) * 512;
    if (type == 11) yaw += 256;
    Part first = new Part(object, 0, yaw);
    result.put(key, twoParts ? List.of(first, new Part(object, 1, (yaw + 512) & 2047)) : List.of(first));
  }

  private static final class Part {
    final TileObject object;
    final int part, yaw;

    Part(TileObject object, int part, int yaw) {
      this.object = object;
      this.part = part;
      this.yaw = yaw;
    }

    Renderable renderable() {
      if (object instanceof GameObject) return ((GameObject) object).getRenderable();
      if (object instanceof GroundObject) return ((GroundObject) object).getRenderable();
      if (object instanceof WallObject) {
        WallObject wall = (WallObject) object;
        return part == 0 ? wall.getRenderable1() : wall.getRenderable2();
      }
      DecorativeObject decoration = (DecorativeObject) object;
      return part == 0 ? decoration.getRenderable() : decoration.getRenderable2();
    }

    Prop state(Client client, PropKey key, int baseX, int baseY) {
      Renderable model = renderable();
      LocalPoint position = object.getLocalLocation();
      if (model == null || position == null) return Prop.absent(key);
      int sequence = -1, frame = 0, id = key.id;
      if (model instanceof DynamicObject) {
        DynamicObject dynamic = (DynamicObject) model;
        ObjectComposition current = dynamic.getRecordedObjectComposition();
        if (current == null) {
          ObjectComposition base = client.getObjectDefinition(key.id);
          if (base != null && base.getImpostorIds() != null) {
            current = base.getImpostor();
            if (current == null) return Prop.absent(key);
          }
        }
        if (current != null) id = current.getId();
        Animation animation = dynamic.getAnimation();
        if (animation != null) {
          sequence = animation.getId();
          frame = Math.max(0, dynamic.getAnimFrame());
        }
      }
      int x = baseX * Perspective.LOCAL_TILE_SIZE + position.getX();
      int y = baseY * Perspective.LOCAL_TILE_SIZE + position.getY();
      if (object instanceof DecorativeObject) {
        DecorativeObject decoration = (DecorativeObject) object;
        x += part == 0 ? decoration.getXOffset() : decoration.getXOffset2();
        y += part == 0 ? decoration.getYOffset() : decoration.getYOffset2();
      }
      return new Prop(key, id, x, y, -object.getZ(), yaw, sequence, frame);
    }
  }
}
