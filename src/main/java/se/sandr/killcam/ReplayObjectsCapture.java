package se.sandr.killcam;

import static net.runelite.api.Perspective.LOCAL_TILE_SIZE;
import static se.sandr.killcam.ReplayArena.*;
import static se.sandr.killcam.ReplayGround.RADIUS;
import static se.sandr.killcam.ReplayGround.SIDE;

import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;

@RequiredArgsConstructor
class ReplayObjectsCapture extends CaptureTiles {
  private final boolean trackFloor;
  List<Floor> floor;
  int originX, originY;

  private final Map<Integer, Boolean> doorIds = new HashMap<>();
  private final Set<PropKey> tracked = new LinkedHashSet<>(), outside = new LinkedHashSet<>();
  private Map<PropKey, Part> nearby = Map.of();
  // Survey order is dynamic parts first, then the static models checked for animation changes.
  private final List<Part> survey = new ArrayList<>();
  private int visible;
  private List<Prop> currentProps = List.of();
  private WorldPoint center;
  private boolean rescan = true;

  @Override void clearTiles() {
    super.clearTiles();
    tracked.clear();
    outside.clear();
    survey.clear();
    visible = 0;
    nearby = Map.of();
    currentProps = List.of();
    center = null;
    floor = null;
    rescan = true;
  }

  void changed(TileObject object) {
    if (trackFloor && dangerFloor(object.getId())) {
      floor = null;
      return;
    }
    if (center == null || rescan) return;
    WorldPoint where = object.getWorldLocation();
    if (where == null) {
      rescan = true;
      return;
    }
    if (where.getPlane() != center.getPlane()) return;
    int dx = where.getX() - center.getX(), dy = where.getY() - center.getY();
    if (object instanceof GameObject) {
      var origin = ((GameObject) object).getSceneMinLocation();
      if (origin == null) {
        rescan = true;
        return;
      }
      dx = baseX + origin.getX() - center.getX();
      dy = baseY + origin.getY() - center.getY();
    }
    mark(dx + RADIUS, dy + RADIUS, SIDE);
  }

  private static int index(int dx, int dy) {
    return (dx + RADIUS) * SIDE + dy + RADIUS;
  }

  List<Prop> sample(Client client, WorldView view, LocalPoint position, int plane, WorldPoint world) {
    if (enter(view, plane)) {
      originX = baseX * LOCAL_TILE_SIZE;
      originY = baseY * LOCAL_TILE_SIZE;
    }
    if (rescan || dirty() || !world.equals(center)) {
      refresh(client, view, position, plane, world);
      indexParts();
    } else if (trackFloor && floor == null) scan(view, position, plane, true, true);
    int before = tracked.size();
    for (int i = visible; i < survey.size(); i++) {
      Part part = survey.get(i);
      Renderable model = part.renderable();
      if (model == null || model.getClass() == part.staticType) continue;
      if (model instanceof DynamicObject) tracked.add(part.key);
      else part.staticType = model.getClass();
    }
    if (before != tracked.size()) indexParts();

    Prop[] changed = visible == currentProps.size() ? null : new Prop[visible];
    for (int i = 0; i < visible; i++) {
      var old = i < currentProps.size() ? currentProps.get(i) : null;
      var prop = survey.get(i).state(client, originX, originY, old);
      if (changed == null && prop != old) changed = currentProps.toArray(new Prop[visible]);
      if (changed != null) changed[i] = prop;
    }
    if (changed != null) currentProps = List.of(changed);
    return currentProps;
  }

  private void indexParts() {
    survey.clear();
    for (PropKey key : tracked) {
      Part part = nearby.get(key);
      if (part == null) survey.add(new Part(key, null, 0, 0));
      else part.appendTo(survey);
    }
    if (survey.size() > MAX_PROPS) prioritize();
    visible = survey.size();
    for (Part part : nearby.values()) if (!tracked.contains(part.key)) part.appendTo(survey);
  }

  private void prioritize() {
    survey.sort(Comparator.comparingInt((Part part) -> distanceSquared(center.getX() - part.key.x, center.getY() - part.key.y))
        .thenComparingInt(part -> part.key.tile()).thenComparingInt(part -> part.object == null ? 1 : 0));
    int count = 0, missing = 0;
    for (int start = 0; start < survey.size();) {
      int end = start + 1;
      while (end < survey.size() && survey.get(start).key.tile() == survey.get(end).key.tile()) end++;
      boolean fits = count + Math.min(end - start, MAX_PROPS) <= MAX_PROPS;
      for (int i = start; i < end; i++) {
        Part part = survey.get(i);
        if (part.object == null && (i - start >= MAX_PROPS || ++missing > 2 * MAX_PROPS))
          tracked.remove(part.key);
        else if (fits && count < MAX_PROPS) survey.set(count++, part);
      }
      start = end;
    }
    survey.subList(count, survey.size()).clear();
  }

  private static int distanceSquared(int x, int y) { return x * x + y * y; }

  private void refresh(Client client, WorldView view, LocalPoint position, int plane, WorldPoint world) {
    boolean moved = !world.equals(center);
    boolean partial = !rescan && (!moved || !dirty() && center.distanceTo(world) <= 4);
    if (moved) {
      outside.removeIf(key -> near(world, key) && tracked.add(key));
      tracked.removeIf(key -> !near(world, key) && outside.add(key));
      while (outside.size() > 2 * MAX_PROPS) outside.remove(outside.iterator().next());
      if (partial) {
        nearby.keySet().removeIf(key -> !near(world, key));
        markEntering(world.getX() - center.getX(), world.getY() - center.getY());
      }
    }
    var fresh = scan(view, position, plane, partial, trackFloor && (floor == null || moved));
    boolean compare = center != null && (!partial || !moved);
    if (compare) nearby.keySet().removeIf(key -> {
      if (partial && !changedTiles.get(index(key.x - world.getX(), key.y - world.getY()))) return false;
      if (fresh.containsKey(key)) return false;
      if (near(world, key)) tracked.add(key);
      return true;
    });
    if (compare) fresh.forEach((key, part) -> {
      Part old = nearby.get(key);
      if (near(center, key) && (old == null || old.yaw != part.yaw
          || (old.second == null) != (part.second == null))) tracked.add(key);
    });
    for (PropKey key : fresh.keySet())
      if ((key.type <= 3 || key.type == 10 || key.type == 11)
          && doorIds.computeIfAbsent(key.id, id -> isDoor(client.getObjectDefinition(id)))) tracked.add(key);
    if (partial) nearby.putAll(fresh);
    else nearby = fresh;
    center = world;
    changedTiles.clear();
    rescan = false;
  }

  private static boolean near(WorldPoint center, PropKey key) {
    return Math.max(Math.abs(center.getX() - key.x), Math.abs(center.getY() - key.y)) <= RADIUS;
  }

  private void markEntering(int dx, int dy) {
    for (int x = 0; x < SIDE; x++) {
      int row = x * SIDE;
      if (x + dx < 0 || x + dx >= SIDE) changedTiles.set(row, row + SIDE);
      else if (dy < 0) changedTiles.set(row, row - dy);
      else if (dy > 0) changedTiles.set(row + SIDE - dy, row + SIDE);
    }
  }

  private static boolean isDoor(ObjectComposition definition) {
    String id = definition == null ? null : definition.getName();
    if (id == null) return false;
    String name = id.toLowerCase(Locale.ROOT);
    return name.endsWith("door") || name.endsWith("gate") || name.endsWith("portcullis");
  }

  // Moving may expose an unannounced hazard anywhere. Only changed or entering
  // tiles need wall and decoration lookups during the same traversal.
  Map<PropKey, Part> scan(WorldView view, LocalPoint point, int plane, boolean partial, boolean hazards) {
    Map<PropKey, Part> props = new LinkedHashMap<>();
    Map<Integer, Floor> tiles = hazards ? new LinkedHashMap<>() : null;
    int sx = point.getSceneX(), sy = point.getSceneY();
    visit(level(view, plane), sx - RADIUS, sy - RADIUS, sx + RADIUS, sy + RADIUS,
        SIDE, partial && !hazards ? changedTiles : null, (x, y, tile) -> {
          if (tile == null) return;
          boolean readProps = !partial || changedTiles.get(index(x - sx, y - sy));
          int wx = baseX + x, wy = baseY + y;
          if (readProps) {
            WallObject wall = tile.getWallObject();
            if (wall != null) put(props, null, wx, wy, wall, wall.getConfig(), wall.getRenderable2() != null);
            DecorativeObject decoration = tile.getDecorativeObject();
            if (decoration != null)
              put(props, null, wx, wy, decoration, decoration.getConfig(), decoration.getRenderable2() != null);
          }
          GroundObject ground = tile.getGroundObject();
          if (ground != null) put(readProps ? props : null, tiles, wx, wy, ground, ground.getConfig(), false);
          GameObject[] objects = tile.getGameObjects();
          if (objects == null) return;
          for (GameObject object : objects) {
            if (object == null) continue;
            var origin = readProps ? object.getSceneMinLocation() : null;
            boolean rooted = origin != null && origin.getX() == x && origin.getY() == y;
            if (rooted || hazards) put(rooted ? props : null, tiles, wx, wy, object, object.getConfig(), false);
          }
        });
    if (hazards) floor = nearest(tiles, view.getBaseX() + sx, view.getBaseY() + sy);
    return props;
  }

  private static List<Floor> nearest(Map<Integer, Floor> floor, int wx, int wy) {
    if (floor.size() <= MAX_FLOORS) return List.copyOf(floor.values());
    var closest = new ArrayList<>(floor.values());
    closest.sort(Comparator.comparingInt(f -> distanceSquared(f.x - wx, f.y - wy)));
    return List.copyOf(closest.subList(0, MAX_FLOORS));
  }

  private static void put(Map<PropKey, Part> result, Map<Integer, Floor> floor,
      int x, int y, TileObject object, int config, boolean twoParts) {
    int id = object.getId(), type = config & 31, yaw = (config >> 6 & 3) * 512;
    if (floor != null && dangerFloor(id)) {
      var p = object.getWorldLocation();
      if (p != null) floor.put(p.getX() << 14 | p.getY(), new Floor(p.getX(), p.getY(), id, type, yaw));
    }
    if (result == null || gauntletFloor(id) || type >= 12 && type <= 17) return;
    PropKey key = new PropKey(x, y, id, type);
    if (type == 11) yaw += 256;
    Part first = new Part(key, object, 0, yaw);
    if (twoParts) first.second = new Part(key, object, 1, (yaw + 512) & 2047);
    result.put(key, first);
  }

  @RequiredArgsConstructor
  private static final class Part {
    final PropKey key;
    final TileObject object;
    final int part, yaw;

    private Part second;
    private Class<?> staticType;

    void appendTo(List<Part> parts) {
      parts.add(this);
      if (second != null) parts.add(second);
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

    Prop state(Client client, int originX, int originY, Prop old) {
      var model = object == null ? null : renderable();
      var position = model == null ? null : object.getLocalLocation();
      if (position == null) return absent(old);
      int sequence = -1, frame = 0, id = key.id;
      if (model instanceof DynamicObject) {
        var dynamic = (DynamicObject) model;
        var current = dynamic.getRecordedObjectComposition();
        if (current == null) {
          var base = client.getObjectDefinition(key.id);
          if (base != null && base.getImpostorIds() != null) {
            current = base.getImpostor();
            if (current == null) return absent(old);
          }
        }
        if (current != null) id = current.getId();
        var animation = dynamic.getAnimation();
        if (animation != null) {
          sequence = animation.getId();
          frame = Math.max(0, dynamic.getAnimFrame());
        }
      }
      int x = originX + position.getX(), y = originY + position.getY();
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
