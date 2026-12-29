package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayRaster.*;
import java.util.*;
import java.awt.image.BufferedImage;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;
import se.sandr.killcam.cache.io.InputStream;
import se.sandr.killcam.cache.definitions.TileColour;
import se.sandr.killcam.cache.region.Location;
import se.sandr.killcam.cache.region.Region;

final class ReplayGround {
  static final int RADIUS = 29, SIDE = 59, GRID = 60, MAP_SIZE = SIDE * 4;
  private int mapProps;
  int[] center;
  ReplayHd light;
  private static final int SIZE = GRID * GRID;

  @RequiredArgsConstructor
  static final class Prop {
    final int id, type, yaw;
    final float x, y;
    float z;
  }

  private static final class Layer {
    final int[] heights = new int[SIZE], overlay = new int[SIZE];
    final byte[] shape = new byte[SIZE];
    final int[] tint = new int[SIZE];
    final Pattern[] textures = new Pattern[SIZE], under = new Pattern[SIZE];
    boolean painted;

    Layer() { Arrays.fill(overlay, 1); }

    void shade() {
      if (!painted) return;
      var materials = new HashMap<Integer, TileColour>();
      TileColour[] paint = new TileColour[SIZE], strip = new TileColour[GRID];
      Arrays.setAll(strip, i -> new TileColour());
      for (int i = 0; i < SIZE; i++) if (tint[i] != 0)
        paint[i] = materials.computeIfAbsent(tint[i], color -> new TileColour(color, true));
      for (int x = -4; x < GRID; x++) {
        for (int y = 0; y < GRID; y++) {
          if (x + 4 < SIDE) strip[y].add(paint[(x+4)*GRID+y], 1);
          if (x >= 6) strip[y].add(paint[(x-6)*GRID+y], -1);
        }
        if (x < 0) continue;
        var sum = new TileColour();
        for (int y = -4; y < GRID; y++) {
          if (y + 4 < SIDE) sum.add(strip[y+4], 1);
          if (y >= 6) sum.add(strip[y-6], -1);
          if (y < 0) continue;
          int i = x*GRID+y, hsl = sum.packed();
          int rise = heights[i] - heights[i - (x > 0 ? GRID : 0)] + heights[i] - heights[i - (y > 0 ? 1 : 0)];
          int light = max(50, min(125, 86 + rise/4));
          tint[i] = 0xff000000 | SceneArt.palette((hsl & 0xff80) | max(2, (hsl & 127)*light/128));
        }
      }
    }

    float height(float x, float y) {
      x = clamp(x, 0, SIDE);
      y = clamp(y, 0, SIDE);
      int i = min(SIDE - 1, (int) x), j = min(SIDE - 1, (int) y), sw = i * GRID + j;
      return mix(mix(heights[sw], heights[sw + GRID], x - i),
          mix(heights[sw + 1], heights[sw + GRID + 1], x - i), y - j);
    }
  }

  private static final class Area {
    final Region terrain;
    final Map<Integer, List<Location>> objects = new HashMap<>();

    Area(Region terrain) {
      this.terrain = terrain;
      for (Location object : terrain.getLocations()) {
        var p = object.getPosition();
        objects.computeIfAbsent(index(p.getX(), p.getY(), p.getZ()), k -> new ArrayList<>()).add(object);
      }
    }

    private static int index(int x, int y, int z) { return (z << 28) | (x << 14) | y; }

    List<Location> at(int x, int y, int z) { return objects.getOrDefault(index(x, y, z), List.of()); }

    boolean contains(ReplayArena.PropKey key, int x, int y, int z) {
      for (var object : at(x, y, z))
        if (key.id == object.getId() && key.type == object.getType()) return true;
      return false;
    }
  }

  final List<Prop> props = new ArrayList<>();
  private final int left, bottom, surface;
  private final ReplayClip.Location origin;
  private final ReplayInstance instance;
  private final Layer[] layers = new Layer[4];
  private final BitSet bridges = new BitSet(SIZE);
  private final Vertex[] strip = new Vertex[2 * GRID];
  private final CacheRequest.TerrainMap map = new CacheRequest.TerrainMap();
  private final Map<Integer, Area> cache = new LinkedHashMap<>();
  private final Map<Integer, Integer> colors = new HashMap<>();
  private final Map<Integer, Pattern> patterns = new HashMap<>();
  final Map<Integer, Pattern> surfaces = new HashMap<>();
  private final Map<Integer, List<Integer>> jobs = new LinkedHashMap<>();
  private Iterator<Map.Entry<Integer, List<Integer>>> pending;
  private Map.Entry<Integer, List<Integer>> job;
  private int plane, cursor, progress, retries, settled;

  ReplayGround(ReplayClip clip, int sceneIndex) {
    origin = clip.location(sceneIndex);
    instance = origin.instance;
    plane = surface = origin.plane;
    left = origin.x - RADIUS;
    bottom = origin.y - RADIUS;
    map.x = origin.x;
    map.y = origin.y;
    map.tiles = new int[SIZE][];
    if (instance == null && ReplayInstanceAlignment.contiguous(origin.chunks)) {
      for (var frame : clip.arena.frames)
        if (clip.sceneAt(frame.time) == sceneIndex && frame.snapshot.props.size() >= 3) {
          map.landmarks = frame.snapshot.props;
          break;
        }
    }
    layers[plane] = new Layer();
    Arrays.setAll(strip, i -> new Vertex());
  }

  // The template transform maps world cells into their source chunk. The inverse
  // transform is applied to an object's footprint after reading its orientation.
  private int[] source(int x, int y) {
    if (x < 0 || y < 0 || x >= 16384 || y >= 16384) return null;
    int[] chunks = instance == null ? origin.chunks : instance.chunks[plane];
    if (chunks == null) return new int[]{x, y, plane, 0};
    int index = instance == null ? map.chunkAt(x, y) : instance.chunkAt(x, y);
    if (index < 0 || index >= chunks.length) return null;
    int chunk = chunks[index];
    if (chunk >>> 26 != 0) return null;
    int z = chunk >>> 24, rotation = chunk >> 1 & 3;
    if (instance == null && plane != surface) {
      if (plane < surface && z != surface) return null;
      z += plane - surface;
      if (z > 3) return null;
    }
    int u = x & 7, v = y & 7;
    for (int i = 0; i < rotation; i++) {
      int old = u;
      u = 7 - v;
      v = old;
    }
    return new int[]{(chunk >> 14 & 1023) * 8 + u, (chunk >> 3 & 2047) * 8 + v, z, rotation};
  }

  private void plan(int i) {
    int x = left + i / GRID, y = bottom + i % GRID;
    if (instance != null) {
      layers[plane].heights[i] = instance.height(plane, x, y, 0);
      if (plane == surface && instance.bridge(x, y)) bridges.set(i);
    }
    int[] tile = map.tiles[i] = source(x, y);
    if (tile == null) return;
    int region = (tile[0] >> 6) * 256 + (tile[1] >> 6);
    jobs.computeIfAbsent(region, k -> new ArrayList<>()).add(i);
  }

  private Area read(Client client, int id) {
    try {
      var index = client.getIndex(5);
      if (index == null) return null;
      var files = index.getFileIds(id);
      if (files == null || Arrays.binarySearch(files, 0) < 0) return null;
      var land = index.loadData(id, 0);
      boolean hasObjects = Arrays.binarySearch(files, 1) >= 0;
      byte[] objects = hasObjects ? index.loadData(id, 1) : null;
      if (land == null || hasObjects && objects == null && retries < 5) return null;
      if (objects != null) try {
        return new Area(Region.read(id, land, objects));
      } catch (RuntimeException missingObjects) {
        // Terrain can still be displayed on its own.
      }
      return new Area(Region.read(id, land, null));
    } catch (RuntimeException missingRegion) {
      return null;
    }
  }

  boolean load(Client client, long deadlineNanos, SceneArt art) {
    while (plane >= 0) {
      if (System.nanoTime() >= deadlineNanos) return false;
      if (cursor < SIZE) {
        plan(cursor++);
        continue;
      }
      if (pending == null) pending = jobs.entrySet().iterator();
      if (job == null) {
        if (!pending.hasNext()) {
          if (settled < props.size()) {
            Prop prop = props.get(settled++);
            prop.z = layers[plane].height(prop.x - left, prop.y - bottom);
            continue;
          }
          layers[plane].shade();
          if (plane >= surface) mapProps = props.size();
          jobs.clear();
          pending = null;
          cursor = 0;
          plane = plane == surface && surface < 3 && !bridges.isEmpty() ? surface + 1
              : plane > surface ? surface - 1 : plane - 1;
          if (plane >= 0) layers[plane] = new Layer();
          continue;
        }
        job = pending.next();
        progress = retries = 0;
      }
      int id = job.getKey();
      Area area = cache.get(id);
      if (area == null) {
        area = read(client, id);
        if (area == null) {
          if (++retries <= 5) return false;
          job = null;
          continue;
        }
        if (cache.size() == 6) cache.remove(cache.keySet().iterator().next());
        cache.put(id, area);
        if (plane == surface && jobs.size() == 1 && !map.landmarks.isEmpty())
          ReplayInstanceAlignment.align(map, area::contains);
        continue;
      }
      int cell = job.getValue().get(progress++);
      build(client, area, cell, art);
      if (progress == job.getValue().size()) job = null;
    }
    cache.clear();
    colors.clear();
    patterns.clear();
    map.tiles = null;
    return true;
  }

  private void build(Client client, Area area, int cell, SceneArt art) {
    int[] source = map.tiles[cell];
    if (plane == surface && cell == RADIUS * (GRID+1)) center = source;
    int u = source[0] & 63, v = source[1] & 63, z = source[2], rotation = source[3];
    int x = cell / GRID, y = cell % GRID;
    Region data = area.terrain;
    Layer layer = layers[plane];
    int level = -data.getTileHeight(z, min(63, u + (rotation == 1 || rotation == 2 ? 1 : 0)),
        min(63, v + (rotation >= 2 ? 1 : 0)));
    layer.heights[cell] = instance == null ? level : instance.height(plane, left + x, bottom + y, level);
    if (x >= SIDE || y >= SIDE) return;
    if (plane == surface && (instance == null || instance.bridges == null)
        && z < 3 && (data.getTileSetting(1, u, v) & 2) != 0) bridges.set(cell);
    if (plane > surface && !bridges.get(cell)) return;

    int id = data.getUnderlayId(z, u, v), base = color(client, id, art);
    int key = -data.getOverlayId(z, u, v), top = color(client, key, art);
    Pattern texture = patterns.get(key);
    if (base != 0) layer.under[cell] = surfaces.computeIfAbsent(id, k -> new Pattern(-1));
    if (texture != null) layer.textures[cell] = texture;
    else if (top != 0) layer.textures[cell] = surfaces.computeIfAbsent(key, k -> new Pattern(-1));
    int shape = data.getOverlayPath(z, u, v), turn = data.getOverlayRotation(z, u, v) + rotation & 3;
    layer.tint[cell] = base;
    if (top != 0 || base != 0) {
      layer.painted = true;
      layer.overlay[cell] = top;
      if (top != 0 && base != 0) layer.shape[cell] = (byte) (min(shape, 11) * 4 + turn);
    }
    for (var object : area.at(source[0], source[1], z)) {
      int type = object.getType();
      if (type >= 12 && type <= 17 || props.size() >= 4000) continue;
      int orientation = object.getOrientation();
      float dx = 0, dy = 0;
      try {
        var definition = client.getObjectDefinition(object.getId());
        boolean swap = (orientation & 1) != 0;
        dx = ((swap ? definition.getSizeY() : definition.getSizeX()) - 1) * .5f;
        dy = ((swap ? definition.getSizeX() : definition.getSizeY()) - 1) * .5f;
      } catch (RuntimeException unavailable) {}
      for (int t = 0; t < rotation; t++) {
        float old = dx;
        dx = dy;
        dy = -old;
      }
      int yaw = ((orientation + rotation) & 3) * 512 + (type == 11 ? 256 : 0);
      props.add(new Prop(object.getId(), type, yaw, left + x + .5f + dx, bottom + y + .5f + dy));
    }
  }

  // Positive keys are underlays, negative keys are overlays. Zero is transparent.
  private int color(Client client, int key, SceneArt art) {
    if (key == 0) return 0;
    Integer old = colors.get(key);
    if (old != null) return old;
    int rgb = -1, texture = -1, secondary = -1;
    try {
      byte[] raw = client.getIndexConfig().loadData(key > 0 ? 1 : 4, abs(key) - 1);
      if (raw == null) return 0;
      var input = new InputStream(raw);
      for (int tag; (tag = input.readUnsignedByte()) != 0; ) {
        if (tag == 1) rgb = input.readUnsigned24BitInt();
        else if (tag == 2) texture = input.readUnsignedByte();
        else if (tag == 7) secondary = input.readUnsigned24BitInt();
      }
      if (texture >= 0) {
        Pattern image = art.texture(texture);
        rgb = image.fallback;
        patterns.put(key, image);
      }
    } catch (RuntimeException missing) {}
    if (key < 0 && rgb == 0xff00ff) rgb = texture >= 0 ? secondary : -1;
    if (key < 0 && rgb >= 0) {
      int hsl = new TileColour(rgb, false).packed();
      rgb = SceneArt.palette((hsl & 0xff80) | max(2, (hsl & 127)*86/128));
    }
    int color = rgb < 0 ? 0 : rgb | 0xff000000;
    colors.put(key, color);
    return color;
  }

  float height(float x, float y) {
    x -= left;
    y -= bottom;
    int cell = (int) clamp(x, 0, SIDE - 1) * GRID + (int) clamp(y, 0, SIDE - 1);
    return floor(cell).height(x, y);
  }

  private Layer floor(int cell) {
    Layer deck = surface < 3 && bridges.get(cell) ? layers[surface + 1] : null;
    return deck == null ? layers[surface] : deck;
  }

  // Each face gives a material and three corners, ordered from southwest.
  private static final int[][] SHAPES = PovLabels.positions("tile-faces", 12);
  private final Vertex[] corners = {null, null, null, null, new Vertex(), new Vertex()};
  private final Vertex middle = new Vertex();

  private void tile(ReplayRaster r, int pick, int shape, int color, Pattern texture, Pattern base, Vertex sw, Vertex se, Vertex ne, Vertex nw) {
    var v = corners;
    int path = shape >> 2;
    v[shape & 3] = sw;
    v[shape+1 & 3] = se;
    v[shape+2 & 3] = ne;
    v[shape+3 & 3] = nw;
    if (path >= 9) {
      r.mid(middle, sw, ne);
      if (path == 11) {
        r.mid(v[4], v[0], middle);
        r.mid(v[5], v[1], middle);
      } else {
        r.mid(v[4], v[0], v[3]);
        r.mid(v[5], v[2], v[3]);
        r.mid(v[4], v[4], middle);
        r.mid(v[5], v[5], middle);
      }
    } else if (path >= 6) {
      r.mid(v[4], v[0], v[1]);
      r.mid(v[5], path == 6 ? v[2] : v[0], v[3]);
    } else if (path >= 2) r.mid(v[4], v[2], v[3]);
    int[] faces = SHAPES[path];
    for (int i = 0; i < faces.length; i += 4)
      r.triangle(v[faces[i+1]], v[faces[i+2]], v[faces[i+3]], faces[i] == 0 ? 0 : color, pick,
          faces[i] == 0 || color == 0 ? base : texture);
  }

  private static int lit(int color, int rise) {
    if (color == 0) return 0;
    int light = max(135, min(256, 256 + rise / 2));
    return 0xff000000 | ((color & 0xff00ff) * light >>> 8 & 0xff00ff)
        | ((color & 0xff00) * light >>> 8 & 0xff00);
  }

  BufferedImage minimap() {
    var r = new ReplayRaster(MAP_SIZE * MAP_SIZE, null, null);
    r.width = r.height = MAP_SIZE;
    draw(r, true);
    var image = new BufferedImage(MAP_SIZE, MAP_SIZE, BufferedImage.TYPE_INT_RGB);
    image.setRGB(0, 0, MAP_SIZE, MAP_SIZE, r.rgb, 0, MAP_SIZE);
    var g = image.createGraphics();
    try {
      g.setColor(java.awt.Color.LIGHT_GRAY);
      for (int i = 0; i < mapProps; i++) {
        Prop p = props.get(i);
        int x = 4 * (int) (p.x - left), y = MAP_SIZE - 4 * ((int) (p.y - bottom) + 1), dir = p.yaw >> 9 & 3;
        if (p.type == 9) {
          int d = (dir & 1) * 3;
          g.drawLine(x, y + 3 - d, x + 3, y + d);
        } else if (p.type <= 3) {
          for (int j = 0; j <= (p.type == 2 ? 1 : 0); j++) {
            int side = dir + j & 3;
            int dx = side == 1 || side == 2 ? 3 : 0, dy = side < 2 ? 0 : 3;
            if ((p.type & 1) != 0) g.fillRect(x + dx, y + dy, 1, 1);
            else if ((side & 1) == 0) g.fillRect(x + dx, y, 1, 4);
            else g.fillRect(x, y + dy, 4, 1);
          }
        }
      }
    } finally { g.dispose(); }
    return image;
  }

  void draw(ReplayRaster r, boolean overhead) {
    for (int level = overhead ? surface : 0; level < layers.length; level++) {
      var layer = layers[level];
      if (layer == null || !layer.painted) continue;
      int[] z = layer.heights;
      // Only two adjacent projected columns are needed at any time.
      for (int x = 0; x <= SIDE; x++) {
        int next = (x & 1) * GRID, prev = GRID - next;
        for (int y = 0; y <= SIDE; y++) {
          int index = x * GRID + y;
          Vertex vertex = strip[next + y];
          if (overhead) {
            float d = 128 - level;
            vertex.screen((4*x - MAP_SIZE/2)*d, (4*y - MAP_SIZE/2)*d, d, MAP_SIZE, MAP_SIZE);
          } else r.project(vertex, (left + x) * 128, (bottom + y) * 128, z[index]);
          vertex.tint = layer.tint[index];
          vertex.uv(x, -y);
          if (x == 0 || y == 0) continue;
          int cell = index - GRID - 1;
          if (layer.overlay[cell] == 1) continue;
          Vertex sw = strip[prev + y - 1], se = strip[next + y - 1],
              ne = strip[next + y], nw = strip[prev + y];
          int slope = z[index - 1] - z[cell + 1];
          Pattern texture = overhead ? null : layer.textures[cell];
          int shade = lit(texture == null || texture.fallback < 0 ? layer.overlay[cell] : 0xffacacac, slope);
          int pick = layer == floor(cell) ? ~((x-1)*SIDE + y-1) : 0;
          tile(r, pick, layer.shape[cell], shade, texture, overhead ? null : layer.under[cell], sw, se, ne, nw);
        }
      }
    }
  }
}
