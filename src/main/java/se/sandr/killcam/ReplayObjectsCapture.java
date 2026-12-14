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
  private final List<Part> probes = new ArrayList<>(), watched = new ArrayList<>();
  private List<Prop> currentProps = List.of();
  private Scene scene;
  private WorldPoint center;
  private int baseX, baseY;
  private final BitSet changedTiles = new BitSet();
  private boolean rescan = true;

  void reset() {
    tracked.clear();
    probes.clear();
    watched.clear();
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
    if (rescan || !changedTiles.isEmpty() || center == null || center.distanceTo(world) > 4) {
      refresh(client, view, position, plane, world);
      indexParts();
    }
    // Static objects can start animating without a spawn event. Keep checking those references,
    // but read each already tracked model only once when sampling its state.
    int count = tracked.size();
    for (int i = 0; i < probes.size(); i++) {
      Part part = probes.get(i);
      if (part.startedAnimating()) {
        track(part.key);
        if (tracked.size() == ReplayArena.MAX_PROPS) break;
      }
    }
    if (count != tracked.size()) indexParts();

    // A snapshot can outlive this tick. Reuse unchanged immutable props and copy on first change.
    int size = watched.size();
    List<Prop> next = null;
    for (int i = 0; i < size; i++) {
      Prop old = i < currentProps.size() ? currentProps.get(i) : null;
      Prop prop = watched.get(i).state(client, baseX, baseY, old);
      if (next == null && prop != old) {
        next = new ArrayList<>(size);
        for (int j = 0; j < i; j++) next.add(currentProps.get(j));
      }
      if (next != null) next.add(prop);
    }
    if (next != null) currentProps = List.copyOf(next);
    else if (size < currentProps.size()) currentProps = List.copyOf(currentProps.subList(0, size));
    return currentProps;
  }

  private void indexParts() {
    probes.clear();
    watched.clear();
    if (tracked.size() < ReplayArena.MAX_PROPS) {
      for (Map.Entry<PropKey, List<Part>> entry : nearby.entrySet()) {
        if (!tracked.contains(entry.getKey())) {
          List<Part> parts = entry.getValue();
          for (int i = 0; i < parts.size(); i++) probes.add(parts.get(i));
        }
      }
    }
    for (PropKey key : tracked) {
      List<Part> parts = nearby.get(key);
      if (parts == null) watched.add(new Part(key, null, 0, 0));
      else for (Part part : parts) {
        watched.add(part);
        if (watched.size() == ReplayArena.MAX_PROPS) return;
      }
      if (watched.size() == ReplayArena.MAX_PROPS) return;
    }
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
    int baseX = view.getBaseX(), baseY = view.getBaseY();
    if (changed != null) {
      int width = 2 * RANGE + 1;
      for (int bit = changed.nextSetBit(0); bit >= 0; bit = changed.nextSetBit(bit + 1)) {
        int x = sx - RANGE + bit / width, y = sy - RANGE + bit % width;
        if (x >= 0 && x < level.length && level[x] != null && y >= 0 && y < level[x].length)
          scanTile(result, level[x][y], x, y, baseX + x, baseY + y);
      }
    } else {
      for (int x = Math.max(0, sx - RANGE); x < level.length && x <= sx + RANGE; x++) {
        if (level[x] == null) continue;
        for (int y = Math.max(0, sy - RANGE); y < level[x].length && y <= sy + RANGE; y++)
          scanTile(result, level[x][y], x, y, baseX + x, baseY + y);
      }
    }
    return result;
  }

  private static void scanTile(Map<PropKey, List<Part>> result, Tile tile, int x, int y, int wx, int wy) {
    if (tile == null) return;
    WallObject wall = tile.getWallObject();
    if (wall != null) put(result, wx, wy, wall, wall.getConfig(), wall.getRenderable2() != null);
    DecorativeObject decoration = tile.getDecorativeObject();
    if (decoration != null) {
      put(result, wx, wy, decoration, decoration.getConfig(), decoration.getRenderable2() != null);
    }
    GroundObject ground = tile.getGroundObject();
    if (ground != null) put(result, wx, wy, ground, ground.getConfig(), false);
    GameObject[] objects = tile.getGameObjects();
    if (objects == null) return;
    for (GameObject object : objects) {
      if (object == null) continue;
      net.runelite.api.Point origin = object.getSceneMinLocation();
      if (origin != null && origin.getX() == x && origin.getY() == y)
        put(result, wx, wy, object, object.getConfig(), false);
    }
  }

  private static void put(Map<PropKey, List<Part>> result, int x, int y, TileObject object, int config,
      boolean twoParts) {
    int type = config & 31;
    if (ReplayArena.gauntletFloor(object.getId()) || type >= 12 && type <= 17) return;
    PropKey key = new PropKey(x, y, object.getId(), type);
    int yaw = (config >> 6 & 3) * 512;
    if (type == 11) yaw += 256;
    Part first = new Part(key, object, 0, yaw);
    result.put(key, twoParts ? List.of(first, new Part(key, object, 1, (yaw + 512) & 2047)) : List.of(first));
  }

  private static final class Part {
    final PropKey key;
    final TileObject object;
    final int part, yaw;

    Part(PropKey key, TileObject object, int part, int yaw) {
      this.key = key;
      this.object = object;
      this.part = part;
      this.yaw = yaw;
    }

    private Class<?> staticType;

    // Remember the type only. Keeping a reference to the model could retain old scene data.
    boolean startedAnimating() {
      Renderable model = renderable();
      if (model == null || model.getClass() == staticType) return false;
      if (model instanceof DynamicObject) return true;
      staticType = model.getClass();
      return false;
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

    private Prop absent(Prop old) {
      return old != null && old.model == -1 && key.equals(old.key) ? old : Prop.absent(key);
    }

    Prop state(Client client, int baseX, int baseY, Prop old) {
      if (object == null) return absent(old);
      Renderable model = renderable();
      LocalPoint position = object.getLocalLocation();
      if (model == null || position == null) return absent(old);
      int sequence = -1, frame = 0, id = key.id;
      if (model instanceof DynamicObject) {
        DynamicObject dynamic = (DynamicObject) model;
        ObjectComposition current = dynamic.getRecordedObjectComposition();
        if (current == null) {
          ObjectComposition base = client.getObjectDefinition(key.id);
          if (base != null && base.getImpostorIds() != null) {
            current = base.getImpostor();
            if (current == null) return absent(old);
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
      int height = -object.getZ();
      if (old != null && old.model == id && old.x == x && old.y == y && old.height == height
          && old.yaw == yaw && old.sequence == sequence && old.frame == frame && key.equals(old.key)) return old;
      return new Prop(key, id, x, y, height, yaw, sequence, frame);
    }
  }
}
