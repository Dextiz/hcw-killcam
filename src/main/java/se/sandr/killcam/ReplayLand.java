package se.sandr.killcam;

import java.util.*;
import net.runelite.api.Model;
import se.sandr.killcam.cache.definitions.*;
import se.sandr.killcam.cache.definitions.loaders.*;
import se.sandr.killcam.cache.region.*;

final class ReplayLand {
  private static final int SIZE = ReplayGround.SIDE;
  private static final int CENTER = ReplayGround.RADIUS * (ReplayGround.GRID + 1);
  private static final int EDGE_RETRIES = 3;
  final SceneModels bank;
  final CacheRequest.TerrainMap request;
  final ReplayEngine.Assets assets;
  final int startX, startY, cells;
  private final int index;
  private final int backgroundPlane;
  private final int[][] tiles, bridgeTiles;
  private final MapData data;
  private final PovMapArt minimap;
  final int[][] heights = new int[SIZE + 1][SIZE + 1],
      floor = new int[SIZE][SIZE],
      top = new int[SIZE][SIZE],
      shape = new int[SIZE][SIZE],
      texture = new int[SIZE][SIZE];
  private final boolean[] bridges = new boolean[SIZE * SIZE];
  private final int[][] bridgeHeights = new int[SIZE + 1][SIZE + 1];
  private final boolean[] paintsBelow = new boolean[SIZE * SIZE];
  final List<Scenery> scenery = new ArrayList<>();
  private int[] regionIds;
  private int tileRegions, regionRetries, nextRegion, nextRow, nextObject;
  private boolean missing;

  private static final class MapData {
    final Map<Integer, Region> regions = new HashMap<>();
    final Map<Integer, List<Location>> locations = new HashMap<>();
    final Map<Integer, Integer> colours = new HashMap<>();
    final Map<Integer, OverlayDefinition> overlays = new HashMap<>();
    final Map<Model, Integer> meshes = new IdentityHashMap<>();
  }

  ReplayLand(SceneModels bank, CacheRequest.TerrainMap request, ReplayEngine.Assets assets, int index) {
    this(bank, request, assets, index, new MapData(), -1);
  }

  ReplayLand lower(int plane) {
    if (plane < 0 || plane >= request.lowerPlanes) throw new IllegalArgumentException();
    return new ReplayLand(bank, request, assets, index, data, plane);
  }

  private ReplayLand(SceneModels bank, CacheRequest.TerrainMap request, ReplayEngine.Assets assets,
      int index, MapData data, int backgroundPlane) {
    this.bank = bank;
    this.request = request;
    this.assets = assets;
    this.index = index;
    this.data = data;
    this.backgroundPlane = backgroundPlane;
    bridgeTiles = backgroundPlane < 0 ? request.bridgeTiles : null;
    if (backgroundPlane >= 0 && request.instance != null) {
      tiles = ReplayScene.tiles(request, request.instance.chunks[backgroundPlane], backgroundPlane, false);
    } else {
      tiles = request.tiles;
      if (backgroundPlane >= 0) regionIds = new int[0];
    }
    this.minimap = request.minimap && backgroundPlane < 0 ? new PovMapArt() : null;
    startX = request.x - ReplayGround.RADIUS;
    startY = request.y - ReplayGround.RADIUS;
    int mapped = 0;
    for (int x = 0; x < SIZE; x++) for (int y = 0; y < SIZE; y++) {
      int i = x * (SIZE + 1) + y;
      if (tiles[i] != null || bridgeTiles != null && bridgeTiles[i] != null) mapped++;
    }
    cells = mapped;
    for (int[] row : floor) Arrays.fill(row, -1);
    for (int[] row : top) Arrays.fill(row, -1);
    for (int[] row : texture) Arrays.fill(row, -1);
  }

  static final class Scenery {
    int id, type, rotation, x, y, templateRotation, contour = -1;
    int shiftX, shiftY;
    double centerX, centerY, shadow;
    Integer mesh;
    boolean absent, below, bridge, mapped;
  }

  private Region region(int id, boolean allowPartial) {
    if (data.regions.containsKey(id)) return data.regions.get(id);
    net.runelite.api.IndexDataBase maps = bank.client.getIndex(5);
    if (maps == null) return null;
    int[] files = maps.getFileIds(id);
    if (files == null || Arrays.binarySearch(files, 0) < 0) {
      data.regions.put(id, null);
      return null;
    }
    byte[] terrain = maps.loadData(id, 0);
    if (terrain == null) return null;
    byte[] locs = null;
    if (Arrays.binarySearch(files, 1) >= 0) {
      locs = maps.loadData(id, 1);
      if (locs == null && !allowPartial) return null;
    }
    Region region = decodeRegion(id, terrain, locs);
    if (region == null && locs != null) region = decodeRegion(id, terrain, null);
    if (region == null) {
      data.regions.put(id, null);
      return null;
    }
    for (Location l : region.getLocations()) {
      Position pos = l.getPosition();
      data.locations
          .computeIfAbsent(key(pos.getX(), pos.getY(), pos.getZ()), k -> new ArrayList<>())
          .add(l);
    }
    data.regions.put(id, region);
    return region;
  }

  private static Region decodeRegion(int id, byte[] terrain, byte[] locs) {
    try {
      return Region.read(id, terrain, locs);
    } catch (java.nio.BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException unreadable) {
      org.slf4j.LoggerFactory.getLogger(ReplayLand.class).debug("Cannot decode region {}", id, unreadable);
      return null;
    }
  }

  private static int key(int x, int y, int plane) {
    return plane << 28 | x << 14 | y;
  }

  private boolean matches(ReplayArena.PropKey landmark, int x, int y, int plane) {
    List<Location> list = data.locations.get(key(x, y, plane));
    if (list == null) return false;
    for (Location object : list)
      if (object.getId() == landmark.id && object.getType() == landmark.type) return true;
    return false;
  }

  enum Progress { YIELD, WAIT, READY }

  private static int regionId(int[] t) {
    return (t[0] >> 6) << 8 | t[1] >> 6;
  }

  private boolean waitForRegion(int id) {
    if (backgroundPlane >= 0) return true;
    if (request.instance == null || request.instance.ordinary()) {
      if (regionRetries < EDGE_RETRIES) return true;
      int margin = ReplayGround.RADIUS - 20;
      for (int i = margin; i <= SIZE - margin; i++) for (int j = margin; j <= SIZE - margin; j++) {
        int[] tile = tiles[i * (SIZE + 1) + j];
        if (tile != null && id == regionId(tile)) return true;
      }
      return false;
    }
    int[] focus = tiles[CENTER];
    if (focus == null && bridgeTiles != null) focus = bridgeTiles[CENTER];
    if (focus != null && id == regionId(focus)) return true;
    if (assets != null && bridgeTiles != null && bridgeTiles[CENTER] != null
        && id == regionId(bridgeTiles[CENTER])) return true;
    return (nextRegion <= tileRegions || assets != null) && regionRetries < EDGE_RETRIES;
  }

  Progress prepare(long deadline) {
    return prepare(deadline, true, false);
  }

  Progress prepare(long deadline, boolean waitForCache, boolean waitingForPlayer) {
    boolean retry = waitForCache || waitingForPlayer;
    Progress tiles = prepareTiles(deadline, retry, waitingForPlayer);
    return tiles == Progress.READY ? prepareScenery(deadline, retry) : tiles;
  }

  Progress prepareTiles(long deadline, boolean waitForCache) {
    return prepareTiles(deadline, waitForCache, false);
  }

  private Progress prepareTiles(long deadline, boolean waitForCache, boolean waitingForPlayer) {
    if (regionIds == null) {
      Set<Integer> ids = new LinkedHashSet<>();
      if (tiles[CENTER] != null) ids.add(regionId(tiles[CENTER]));
      for (int[] t : tiles) if (t != null) ids.add(regionId(t));
      tileRegions = ids.size();
      if (bridgeTiles != null)
        for (int[] t : bridgeTiles) if (t != null) ids.add(regionId(t));
      if (request.instance != null && !request.instance.ordinary()) {
        addCornerRegions(ids, tiles, backgroundPlane < 0 ? request.instance.plane : backgroundPlane);
        if (bridgeTiles != null) addCornerRegions(ids, bridgeTiles, request.instance.plane + 1);
      }
      regionIds = ids.stream().mapToInt(Integer::intValue).toArray();
    }
    while (nextRegion < regionIds.length) {
      int id = regionIds[nextRegion++];
      boolean retry = waitForCache && (waitingForPlayer || waitForRegion(id));
      region(id, !retry);
      if (!data.regions.containsKey(id)) {
        if (retry) missing = true;
        else if (nextRegion > tileRegions && System.nanoTime() < deadline) region(id, true);
      } else if (backgroundPlane < 0 && regionIds.length == 1 && !request.landmarks.isEmpty())
        ReplayInstanceAlignment.align(request, this::matches);
      if (System.nanoTime() >= deadline) return Progress.YIELD;
    }
    if (missing && nextRow == 0 && nextObject == 0 && waitForCache) {
      regionRetries++;
      nextRegion = 0;
      missing = false;
      return Progress.WAIT;
    }
    while (nextRow <= SIZE) {
      int i = nextRow++;
      for (int j = 0; j <= SIZE; j++) prepareTile(i, j);
      if (System.nanoTime() >= deadline) return Progress.YIELD;
    }
    if (missing && nextObject == 0 && waitForCache) {
      nextRow = 0;
      scenery.clear();
      missing = false;
      return Progress.WAIT;
    }
    if (request.instance != null && data.regions.size() > 4) {
      data.regions.clear();
      data.locations.clear();
    }
    return Progress.READY;
  }

  private void prepareTile(int i, int j) {
    int index = i * (SIZE + 1) + j;
    int[] t = tiles[index], deck = bridgeTiles == null ? null : bridgeTiles[index];
    ReplayInstance instance = request.instance;
    boolean inferred = backgroundPlane >= 0 && instance == null;
    if (inferred && (t == null || t[2] != request.lowerPlanes)) return;
    Region region = t == null ? null : data.regions.get(regionId(t));
    Region above = deck == null ? null : data.regions.get(regionId(deck));
    int plane = inferred ? backgroundPlane : t == null ? 0 : t[2];
    int x = t == null ? 0 : t[0] & 63, y = t == null ? 0 : t[1] & 63;
    int wx = startX + i, wy = startY + j;
    int h = region == null ? 0 : -region.getTileHeight(plane, x, y);
    if (instance != null) {
      int z = backgroundPlane < 0 ? instance.plane : backgroundPlane;
      int recorded = instance.height(z, wx, wy, ReplayInstance.UNKNOWN);
      h = recorded != ReplayInstance.UNKNOWN ? recorded : cornerHeight(tiles, i, j, h);
    }
    heights[i][j] = h;
    if (backgroundPlane < 0) {
      int upper = above != null ? -above.getTileHeight(deck[2], deck[0] & 63, deck[1] & 63)
          : region == null ? 0 : -region.getTileHeight(Math.min(3, plane + 1), x, y);
      if (instance != null && bridgeTiles != null) {
        int recorded = instance.height(instance.plane + 1, wx, wy, ReplayInstance.UNKNOWN);
        upper = recorded != ReplayInstance.UNKNOWN ? recorded : cornerHeight(bridgeTiles, i, j, upper);
      }
      bridgeHeights[i][j] = upper;
    }
    if (i == SIZE || j == SIZE || region == null && above == null) return;
    if (request.openChunks != -1) {
      int bit = 1 << request.chunkAt(wx, wy);
      if (inferred) {
        if ((request.openChunks & bit) == 0) return;
      } else if (plane == request.lowerPlanes && region.getUnderlayId(plane, x, y) == 0
          && region.getOverlayId(plane, x, y) == 0) request.openChunks |= bit;
    }
    boolean useCacheFlag = instance == null || instance.bridges == null && instance.plane == plane;
    boolean bridge = above != null || backgroundPlane < 0 && useCacheFlag && plane < 3
        && (region.getTileSetting(1, x, y) & 2) != 0;
    int[] surface = above != null ? deck : t;
    int z = above != null ? deck[2] : bridge ? plane + 1 : plane;
    bridges[i * SIZE + j] = bridge;
    boolean ready = paintTile(above != null ? above : region, surface[0] & 63, surface[1] & 63,
        z, i, j, surface[3]);
    boolean showsBelow = bridge && region != null && floor[i][j] == -1 && top[i][j] == -1 && texture[i][j] == -1;
    paintsBelow[i * SIZE + j] = showsBelow;
    if (showsBelow) ready = paintTile(region, x, y, plane, i, j, t[3]);
    if (!ready) missing = true;
    if (showsBelow) collectScenery(t, plane, i, j, true, false);
    collectScenery(surface, z, i, j, false, bridge);
  }

  private void addCornerRegions(Set<Integer> ids, int[][] layer, int z) {
    for (int i = 0; i < layer.length; i++) {
      int[] tile = layer[i];
      if (tile == null) continue;
      boolean east = (tile[0] & 63) == 63 && tile[0] < 16383;
      boolean north = (tile[1] & 63) == 63 && tile[1] < 16383;
      if (!east && !north) continue;
      int x = startX + i / (SIZE + 1), y = startY + i % (SIZE + 1);
      ReplayInstance instance = request.instance;
      if (instance.height(z,x,y,ReplayInstance.UNKNOWN) != ReplayInstance.UNKNOWN
          && instance.height(z,x+1,y,ReplayInstance.UNKNOWN) != ReplayInstance.UNKNOWN
          && instance.height(z,x,y+1,ReplayInstance.UNKNOWN) != ReplayInstance.UNKNOWN
          && instance.height(z,x+1,y+1,ReplayInstance.UNKNOWN) != ReplayInstance.UNKNOWN) continue;
      int id = regionId(tile);
      if (east) ids.add(id + 256);
      if (north) ids.add(id + 1);
      if (east && north) ids.add(id + 257);
    }
  }

  private int cornerHeight(int[][] layer, int i, int j, int fallback) {
    for (int dx = 0; dx <= 1 && dx <= i; dx++) for (int dy = 0; dy <= 1 && dy <= j; dy++) {
      int[] tile = layer[(i - dx) * (SIZE + 1) + j - dy];
      if (tile == null) continue;
      int u = dx, v = dy;
      for (int turn = 0; turn < tile[3]; turn++) {
        int x = u;
        u = 1 - v;
        v = x;
      }
      int x = tile[0] + u, y = tile[1] + v;
      Region source = data.regions.get((x >> 6) << 8 | y >> 6);
      if (source != null) return -source.getTileHeight(tile[2], x & 63, y & 63);
      source = data.regions.get(regionId(tile));
      if (source != null) return -source.getTileHeight(tile[2], tile[0] & 63, tile[1] & 63);
    }
    return fallback;
  }

  Progress prepareScenery(long deadline, boolean waitForCache) {
    while (nextObject < scenery.size()) {
      if (assets != null && !assets.canLoad()) return Progress.WAIT;
      if (!prepareObject(scenery.get(nextObject++))) missing = true;
      if (System.nanoTime() >= deadline) return Progress.YIELD;
    }
    if (!missing || !waitForCache) return Progress.READY;
    nextObject = 0;
    missing = false;
    return Progress.WAIT;
  }

  private boolean prepareObject(Scenery p) {
    if (p.absent || p.mesh != null) return true;
    ObjectDefinition def = bank.object(p.id);
    if (def == null) return false;
    double dx = (p.rotation % 2 == 0 ? def.getSizeX() : def.getSizeY()) * .5 - .5;
    double dy = (p.rotation % 2 == 0 ? def.getSizeY() : def.getSizeX()) * .5 - .5;
    for (int j = 0; j < p.templateRotation; j++) {
      double v = dx;
      dx = dy;
      dy = -v;
    }
    p.centerX = startX + p.x + .5 + dx;
    p.centerY = startY + p.y + .5 + dy;
    p.shiftX = (int) Math.min(0, 2 * dx);
    p.shiftY = (int) Math.min(0, 2 * dy);
    if (minimap != null && !p.mapped && !p.below) {
      minimap.add(bank.client, def, p.centerX - startX, p.centerY - startY,
          p.x + p.shiftX + .5, p.y + p.shiftY + .5);
      p.mapped = true;
    }
    if (bank.objectParts(def, p.type) == null) {
      p.absent = true;
      return true;
    }
    Model model = bank.prop(def, p.type);
    if (model == null) return false;
    p.mesh = data.meshes.get(model);
    if (p.mesh == null) {
      int key = (index + 1) * 100_000 + data.meshes.size();
      if (!bank.sendMesh(assets, key, model)) return false;
      data.meshes.put(model, key);
      p.mesh = key;
    }
    p.contour = def.getContouredGround();
    if (def.isShadow() && p.type != 22) {
      float height = 0;
      for (int v = 0; v < model.getVerticesCount(); v++)
        height = Math.max(height, -model.getVerticesY()[v]);
      if (height >= 32) p.shadow = Math.min(2.4, .45 + height / 230.0);
    }
    return true;
  }

  private void collectScenery(int[] tile, int plane, int x, int y, boolean below, boolean bridge) {
    List<Location> list = data.locations.get(key(tile[0], tile[1], plane));
    if (list == null) return;
    for (Location location : list) {

      if (location.getType() >= 12 && location.getType() <= 17) continue;
      Scenery prop = new Scenery();
      prop.x = x;
      prop.y = y;
      prop.id = location.getId();
      prop.type = location.getType();
      prop.rotation = location.getOrientation();
      prop.templateRotation = tile[3];
      prop.below = below || backgroundPlane >= 0;
      prop.bridge = bridge;
      scenery.add(prop);
    }
  }

  private boolean paintTile(Region region, int x, int y, int plane, int i, int j, int rotation) {
    int overlayId = region.getOverlayId(plane, x, y);
    floor[i][j] = colour(region.getUnderlayId(plane, x, y), false);
    top[i][j] = colour(overlayId, true);
    OverlayDefinition overlay = data.overlays.get(overlayId);
    texture[i][j] = overlay == null ? -1 : overlay.getTexture();
    shape[i][j] = region.getOverlayPath(plane, x, y) << 2
        | (region.getOverlayRotation(plane, x, y) + rotation & 3);
    return floor[i][j] != -2 && top[i][j] != -2
        && (texture[i][j] < 0 || bank.sendTexture(assets, texture[i][j]));
  }

  private int colour(int id, boolean overlay) {
    if (id <= 0) return -1;
    int key = id | (overlay ? 65536 : 0);
    Integer cached = data.colours.get(key);
    if (cached != null) return cached;
    byte[] bytes = bank.config(overlay ? 4 : 1, id - 1);
    if (bytes == null) return -2;
    int rgb;
    if (overlay) {
      OverlayDefinition d = new OverlayLoader().load(bytes);
      data.overlays.put(id, d);
      rgb = d.getRgbColor();
      if (d.getTexture() >= 0) {
        int[] pixels = bank.client.getTextureProvider().load(d.getTexture());
        if (pixels != null && pixels.length > 0) {
          int r = 0, g = 0, b = 0, n = 0;
          for (int i = 0; i < pixels.length; i += 17)
            if (pixels[i] != 0) {
              r += pixels[i] >> 16 & 255;
              g += pixels[i] >> 8 & 255;
              b += pixels[i] & 255;
              n++;
            }
          if (n > 0) rgb = (r / n) << 16 | (g / n) << 8 | b / n;
        }
      }
      if (d.getTexture() >= 0 && rgb == 0xff00ff) rgb = d.getSecondaryRgbColor();
      if (rgb == 0xff00ff) rgb = -1;
    } else rgb = new UnderlayLoader().load(bytes).getColor();
    data.colours.put(key, rgb);
    return rgb;
  }

  static class Terrain {
    int index, cells;
    boolean background;
    transient PovMapArt minimap;
    int[] heights, bridgeHeights, floor, top, shape, texture;
    boolean[] bridges, paintsBelow;
    List<TerrainProp> props = new ArrayList<>();
  }

  static final class TerrainProp {
    final Integer mesh;
    final int yaw, contour;
    final ReplayArena.PropKey key;
    final float x, y, shadow;
    final boolean below, bridge;

    TerrainProp(Scenery prop, int startX, int startY) {
      mesh = prop.mesh;
      key = new ReplayArena.PropKey(startX + prop.x + prop.shiftX, startY + prop.y + prop.shiftY, prop.id, prop.type);
      yaw = ((prop.rotation + prop.templateRotation) & 3) * 512;
      contour = prop.contour;
      x = (float) prop.centerX;
      y = (float) prop.centerY;
      shadow = (float) prop.shadow;
      below = prop.below;
      bridge = prop.bridge;
    }
  }

  private static int[] flatten(int[][] matrix) {
    return Arrays.stream(matrix).flatMapToInt(Arrays::stream).toArray();
  }

  Terrain terrain() {
    Terrain t = new Terrain();
    t.index = index;
    t.cells = cells;
    t.background = backgroundPlane >= 0;
    t.minimap = minimap;
    t.heights = flatten(heights);
    t.bridgeHeights = t.background ? t.heights : flatten(bridgeHeights);
    t.bridges = bridges.clone();
    t.paintsBelow = paintsBelow.clone();
    t.floor = flatten(floor);
    t.top = flatten(top);
    t.shape = flatten(shape);
    t.texture = flatten(texture);
    for (Scenery p : scenery) if (p.mesh != null) t.props.add(new TerrainProp(p, startX, startY));
    return t;
  }
}
