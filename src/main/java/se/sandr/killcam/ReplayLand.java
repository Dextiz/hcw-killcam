package se.sandr.killcam;

import java.util.*;
import net.runelite.api.Model;
import se.sandr.killcam.cache.definitions.*;
import se.sandr.killcam.cache.definitions.loaders.*;
import se.sandr.killcam.cache.region.*;

/** Rebuild the recorded map window from JS5 map groups on the receiving client. */
final class ReplayLand {
  static final int R = 13, SIZE = R * 2 + 1;
  final SceneModels bank;
  final CacheRequest.TerrainMap request;
  final ReplayEngine.Assets assets;
  final int startX, startY;
  private final int index;
  final int[][] heights = new int[SIZE + 1][SIZE + 1],
      floor = new int[SIZE][SIZE],
      top = new int[SIZE][SIZE],
      shape = new int[SIZE][SIZE],
      texture = new int[SIZE][SIZE];
  final List<Scenery> scenery = new ArrayList<>();
  private final Map<Integer, Region> regions = new HashMap<>();
  private final Map<Integer, List<Location>> locations = new HashMap<>();
  private final Map<Integer, Integer> colours = new HashMap<>();
  private final Map<Integer, OverlayDefinition> overlays = new HashMap<>();
  private final Map<Model, Integer> meshes = new IdentityHashMap<>();
  private boolean mapped;

  ReplayLand(SceneModels bank, CacheRequest.TerrainMap request, ReplayEngine.Assets assets, int index) {
    this.bank = bank;
    this.request = request;
    this.assets = assets;
    this.index = index;
    startX = request.x - R;
    startY = request.y - R;
    for (int[] row : floor) Arrays.fill(row, -1);
    for (int[] row : top) Arrays.fill(row, -1);
    for (int[] row : texture) Arrays.fill(row, -1);
  }

  static final class Scenery {
    int id, type, rotation, x, y, templateRotation;
    double centerX, centerY, shadow;
    Integer mesh;
    boolean absent;
  }

  private Region region(int wx, int wy) {
    int id = (wx >> 6) << 8 | wy >> 6;
    if (regions.containsKey(id)) return regions.get(id);
    net.runelite.api.IndexDataBase maps = bank.client.getIndex(5);
    if (maps == null) return null;
    byte[] terrain = maps.loadData(id, 0), locs = maps.loadData(id, 1);
    if (terrain == null || locs == null) return null;
    Region region = new Region(id);
    region.loadTerrain(new MapLoader().load(wx >> 6, wy >> 6, terrain));
    region.loadLocations(new LocationsLoader().load(wx >> 6, wy >> 6, locs));
    for (Location l : region.getLocations()) {
      Position pos = l.getPosition();
      locations
          .computeIfAbsent(key(pos.getX(), pos.getY(), pos.getZ()), k -> new ArrayList<>())
          .add(l);
    }
    regions.put(id, region);
    return region;
  }

  private static int key(int x, int y, int plane) {
    return plane << 28 | x << 14 | y;
  }

  boolean prepare() {
    if (!mapped) {
      // Prefetch all map squares before traversing them. Methods may return null on the first
      // cold-cache call.
      Set<Integer> ids = new HashSet<>();
      for (int i = 0; i <= SIZE; i++)
        for (int j = 0; j <= SIZE; j++) {
          int[] t = request.tiles[i * (SIZE + 1) + j];
          if (t != null) ids.add((t[0] >> 6) << 8 | t[1] >> 6);
        }
      boolean ready = true;
      for (int id : ids) if (region((id >> 8) << 6, (id & 255) << 6) == null) ready = false;
      if (!ready) return false;
      scenery.clear();
      for (int i = 0; i <= SIZE; i++)
        for (int j = 0; j <= SIZE; j++) {
          int[] t = request.tiles[i * (SIZE + 1) + j];
          if (t == null) continue;
          Region region = region(t[0], t[1]);
          int x = t[0] & 63, y = t[1] & 63, z = t[2];
          if (z < 3 && (region.getTileSetting(1, x, y) & 2) != 0) z++;
          heights[i][j] = -region.getTileHeight(z, x, y);
          if (i == SIZE || j == SIZE) continue;
          int u = region.getUnderlayId(z, x, y), o = region.getOverlayId(z, x, y);
          floor[i][j] = colour(u, false);
          top[i][j] = colour(o, true);
          if (floor[i][j] == -2 || top[i][j] == -2) ready = false;
          OverlayDefinition overlay = overlays.get(o);
          if (overlay != null && overlay.getTexture() >= 0) {
            texture[i][j] = overlay.getTexture();
            if (!bank.sendTexture(assets, texture[i][j])) ready = false;
          }
          shape[i][j] =
              region.getOverlayPath(z, x, y) << 2 | (region.getOverlayRotation(z, x, y) + t[3] & 3);
          List<Location> list = locations.get(key(t[0], t[1], z));
          if (list != null)
            for (Location l : list) {
              // Floors, scenery and walls on the actor's plane. Roofs would obscure the replay.
              if (l.getType() >= 12 && l.getType() <= 17) continue;
              Scenery p = new Scenery();
              p.x = i;
              p.y = j;
              p.id = l.getId();
              p.type = l.getType();
              p.rotation = l.getOrientation();
              p.templateRotation = t[3];
              scenery.add(p);
            }
        }
      if (!ready) return false;
      mapped = true;
    }
    boolean ready = true;
    for (Scenery p : scenery) {
      if (p.absent || p.mesh != null) continue;
      ObjectDefinition def = bank.object(p.id);
      if (def == null) {
        ready = false;
        continue;
      }
      if (bank.objectParts(def, p.type) == null) {
        p.absent = true;
        continue;
      }
      Model model = bank.prop(def, p.type);
      if (model == null) {
        ready = false;
        continue;
      }
      p.mesh = meshes.get(model);
      if (p.mesh == null) {
        int key = (index + 1) * 100_000 + meshes.size();
        if (!bank.sendMesh(assets, key, model)) {
          ready = false;
          continue;
        }
        meshes.put(model, key);
        p.mesh = key;
      }
      double dx = (p.rotation % 2 == 0 ? def.getSizeX() : def.getSizeY()) * .5 - .5;
      double dy = (p.rotation % 2 == 0 ? def.getSizeY() : def.getSizeX()) * .5 - .5;
      for (int j = 0; j < p.templateRotation; j++) {
        double v = dx;
        dx = dy;
        dy = -v;
      }
      p.centerX = startX + p.x + .5 + dx;
      p.centerY = startY + p.y + .5 + dy;
      if (def.isShadow() && p.type != 22) {
        float height = 0;
        for (int v = 0; v < model.getVerticesCount(); v++)
          height = Math.max(height, -model.getVerticesY()[v]);
        if (height >= 32) p.shadow = Math.min(2.4, .45 + height / 230.0);
      }
    }
    return ready;
  }

  private int colour(int id, boolean overlay) {
    if (id <= 0) return -1;
    int key = id | (overlay ? 65536 : 0);
    Integer cached = colours.get(key);
    if (cached != null) return cached;
    byte[] bytes = bank.config(overlay ? 4 : 1, id - 1);
    if (bytes == null) return -2;
    int rgb;
    if (overlay) {
      OverlayDefinition d = new OverlayLoader().load(id - 1, bytes);
      overlays.put(id, d);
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
    } else rgb = new UnderlayLoader().load(id - 1, bytes).getColor();
    colours.put(key, rgb);
    return rgb;
  }

  static class Terrain {
    int index;
    int[] heights, floor, top, shape, texture;
    List<double[]> props = new ArrayList<>();
  }

  private static int[] flatten(int[][] matrix) {
    return Arrays.stream(matrix).flatMapToInt(Arrays::stream).toArray();
  }

  Terrain terrain() {
    Terrain t = new Terrain();
    t.index = index;
    t.heights = flatten(heights);
    t.floor = flatten(floor);
    t.top = flatten(top);
    t.shape = flatten(shape);
    t.texture = flatten(texture);
    for (Scenery p : scenery)
      if (p.mesh != null)
        t.props.add(
            new double[] {
              p.mesh, p.centerX, p.centerY, ((p.rotation + p.templateRotation) & 3) * 512, p.shadow
            });
    return t;
  }
}
