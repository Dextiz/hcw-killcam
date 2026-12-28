package se.sandr.killcam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import se.sandr.killcam.cache.definitions.OverlayDefinition;
import se.sandr.killcam.cache.definitions.UnderlayDefinition;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

final class ReplayGround {
  static final int RADIUS = 29;
  static final int SIDE = 2 * RADIUS + 1;
  static final int GRID = SIDE + 1;
  private final int[] tileStart = new int[SIDE * SIDE + 1];
  final List<Triangle> triangles = new ArrayList<>();
  static final int RUN = 4;
  final List<Strip> strips = new ArrayList<>();
  final ReplayLand.Terrain map;
  ReplayGround below;

  static final class Strip {
    final int start, end;
    final float x, y, z, halfHeight;

    Strip(int x, int y, int start, int end, float low, float high) {
      this.start = start;
      this.end = end;
      this.x = x * 128 + 64;
      this.y = y * 128 + RUN * 64;
      z = (low + high) * .5f;
      halfHeight = (high - low) * .5f;
    }
  }

  static final class Triangle {
    final float[][] points = new float[3][3];
    final float[][] uv;
    final int[] color = new int[3], light;
    final int texture;

    Triangle(Corner a, Corner b, Corner c, int x, int y, int hsl, int texture) {
      this.texture = texture;
      uv = texture < 0 ? null : new float[3][2];
      light = texture < 0 ? null : new int[3];
      vertex(0, a, x, y, hsl);
      vertex(1, b, x, y, hsl);
      vertex(2, c, x, y, hsl);
    }

    private void vertex(int i, Corner p, int x, int y, int hsl) {
      points[i][0] = (x + p.x) * 128;
      points[i][1] = (y + p.y) * 128;
      points[i][2] = p.z;
      color[i] = hsl < 0 ? p.floor : litColor(hsl, p.light);
      if (texture >= 0) {
        uv[i][0] = x + p.x;
        uv[i][1] = -y - p.y;
        light[i] = Math.round(p.light * (128f / 127f)) * 0x10101;
      }
    }
  }

  private static final class Corner {
    final float x, y, z;
    final int light, floor;

    Corner(float x, float y, float z, int light, int floor) {
      this.x = x;
      this.y = y;
      this.z = z;
      this.light = light;
      this.floor = floor;
    }

    Corner inset() {
      return new Corner(.25f + .5f * x, .25f + .5f * y, z, light, floor);
    }

    Corner midpoint(Corner other) {
      int color = (floor & other.floor) + (((floor ^ other.floor) & 0xfefefe) >> 1);
      return new Corner((x + other.x) / 2, (y + other.y) / 2, (z + other.z) / 2,
          (light + other.light) / 2, color);
    }
  }

  ReplayGround(ReplayLand.Terrain map, ReplayClip.Location location) {
    this.map = map;
    float[] shadows = shadows(location);
    int[] lower = lighting(map.heights, shadows);
    int[] upper = null;
    Map<Integer, UnderlayDefinition> floors = new HashMap<>();
    Map<Integer, Integer> overlays = new HashMap<>();
    UnderlayDefinition[] materials = new UnderlayDefinition[map.floor.length];
    for (int i = 0; i < materials.length; i++) {
      if (map.floor[i] >= 0) materials[i] = floors.computeIfAbsent(map.floor[i], ReplayGround::underlay);
    }
    int[] tint = blend(materials);
    for (int x = 0; x < SIDE; x++) {
      for (int y = 0; y < SIDE; y++) {
        int i = x * GRID + y, tile = x * SIDE + y;
        tileStart[tile] = triangles.size();
        int texture = map.texture[tile];
        boolean overlay = map.top[tile] >= 0 || texture >= 0;
        if (!overlay && materials[tile] == null) continue;
        int[] heights = map.heights, lights = lower;
        if (paintedBridge(tile)) {
          if (upper == null) upper = lighting(map.bridgeHeights, shadows);
          heights = map.bridgeHeights;
          lights = upper;
        }
        Corner[] corners = {corner(0, 0, i, heights, lights, tint), corner(1, 0, i + GRID, heights, lights, tint),
            corner(1, 1, i + GRID + 1, heights, lights, tint), corner(0, 1, i + 1, heights, lights, tint)};
        int color = overlay ? overlays.computeIfAbsent(map.top[tile], ReplayGround::overlay) : -1;
        new Tile(x, y, color, texture, materials[tile] != null).draw(corners, map.shape[tile], overlay);
      }
    }
    tileStart[SIDE * SIDE] = triangles.size();
    for (int x = 0; x < SIDE; x++) for (int y = 0; y < SIDE; y += RUN) {
      int start = tileStart[x * SIDE + y], end = tileStart[x * SIDE + Math.min(SIDE, y + RUN)];
      if (start == end) continue;
      float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
      for (int k = start; k < end; k++) for (float[] point : triangles.get(k).points) {
        low = Math.min(low, point[2]);
        high = Math.max(high, point[2]);
      }
      strips.add(new Strip(x, y, start, end, low, high));
    }
  }

  private static Corner corner(int x, int y, int i, int[] heights, int[] lights, int[] tint) {
    return new Corner(x, y, heights[i], lights[i], litColor(tint[i], lights[i]));
  }

  private static int litColor(int hsl, int light) {
    int l = Math.max(2, Math.min(126, (hsl & 127) * light / 128));
    return ReplayMesh.paletteColor((hsl & 0xff80) | l);
  }

  private static UnderlayDefinition underlay(int rgb) {
    UnderlayDefinition def = new UnderlayDefinition();
    def.setColor(rgb);
    def.calculateHsl();
    return def;
  }

  private static int overlay(int rgb) {
    OverlayDefinition def = new OverlayDefinition();
    def.setRgbColor(rgb < 0 ? 0x73766c : rgb);
    def.calculateHsl();
    return pack(def.getHue(), def.getSaturation(), def.getLightness());
  }

  private static int[] blend(UnderlayDefinition[] materials) {
    int[] tint = new int[GRID * GRID];
    Blend[] columns = new Blend[SIDE];
    Arrays.setAll(columns, i -> new Blend());
    for (int x = -4; x < GRID; x++) {
      for (int y = 0; y < SIDE; y++) {
        if (x + 4 < SIDE) columns[y].add(materials[(x + 4) * SIDE + y], 1);
        if (x >= 6) columns[y].add(materials[(x - 6) * SIDE + y], -1);
      }
      if (x < 0) continue;
      Blend row = new Blend();
      for (int y = -4; y < GRID; y++) {
        if (y + 4 < SIDE) row.add(columns[y + 4], 1);
        if (y >= 6) row.add(columns[y - 6], -1);
        if (y >= 0 && row.count > 0) tint[x * GRID + y] = row.color();
      }
    }
    return tint;
  }

  private static final class Blend {
    int hue, weight, saturation, lightness, count;

    void add(UnderlayDefinition floor, int sign) {
      if (floor == null) return;
      hue += sign * floor.getHue();
      weight += sign * floor.getHueMultiplier();
      saturation += sign * floor.getSaturation();
      lightness += sign * floor.getLightness();
      count += sign;
    }

    void add(Blend column, int sign) {
      hue += sign * column.hue;
      weight += sign * column.weight;
      saturation += sign * column.saturation;
      lightness += sign * column.lightness;
      count += sign * column.count;
    }

    int color() { return pack(hue * 256 / weight, saturation / count, lightness / count); }
  }

  private static int pack(int hue, int saturation, int lightness) {
    if (lightness > 179) saturation >>= 1;
    if (lightness > 192) saturation >>= 1;
    if (lightness > 217) saturation >>= 1;
    if (lightness > 243) saturation >>= 1;
    return (hue / 4 & 63) << 10 | (saturation / 32) << 7 | lightness / 2;
  }

  private static int[] lighting(int[] heights, float[] shadows) {
    int[] light = new int[GRID * GRID];
    for (int x = 0; x < GRID; x++) {
      for (int y = 0; y < GRID; y++) {
        int i = x * GRID + y;
        int dx = heights[x == SIDE ? i : i + GRID] - heights[x == 0 ? i : i - GRID];
        int dy = heights[y == SIDE ? i : i + 1] - heights[y == 0 ? i : i - 1];
        int length = (int) Math.sqrt((double) dx * dx + (double) dy * dy + 65536);
        int nx = dx * 256 / length, ny = dy * 256 / length, up = 65536 / length;
        int diffuse = 96 + (50 * nx + 50 * ny - 10 * up) / 213;
        light[i] = Math.max(2, Math.min(126, Math.round(diffuse * shadows[i])));
      }
    }
    return light;
  }

  private float[] shadows(ReplayClip.Location location) {
    float[] light = new float[GRID * GRID];
    Arrays.fill(light, 1);
    for (ReplayLand.TerrainProp prop : map.props) {
      float radius = prop.shadow;
      if (radius <= 0) continue;
      float x = prop.x - location.x + RADIUS + radius * .22f;
      float y = prop.y - location.y + RADIUS + radius * .20f;
      float extent = radius * 1.35f;
      for (int i = Math.max(0, (int) Math.floor(x - extent)); i <= Math.min(SIDE, (int) Math.ceil(x + extent)); i++) {
        for (int j = Math.max(0, (int) Math.floor(y - extent)); j <= Math.min(SIDE, (int) Math.ceil(y + extent)); j++) {
          float dx = (i - x) / extent, dy = (j - y) / extent;
          float weight = Math.max(0, 1 - dx * dx - dy * dy);
          int index = i * GRID + j;
          light[index] = Math.max(.68f, light[index] - .18f * weight * weight);
        }
      }
    }
    return light;
  }

  private final class Tile {
    final int x, y, texture;
    final int color;
    final boolean underlay;

    Tile(int x, int y, int color, int texture, boolean underlay) {
      this.x = x;
      this.y = y;
      this.texture = texture;
      this.color = color;
      this.underlay = underlay;
    }

    void face(boolean top, Corner a, Corner b, Corner c) {
      if (top || underlay) triangles.add(new Triangle(a, b, c, x, y, top ? color : -1, top ? texture : -1));
    }

    void draw(Corner[] corners, int shape, boolean overlay) {
      int turn = shape & 3, path = shape >> 2;
      if (!overlay || path == 0) {
        face(overlay, corners[0], corners[1], corners[3]);
        face(overlay, corners[1], corners[2], corners[3]);
        return;
      }
      Corner sw = corners[-turn & 3], se = corners[1 - turn & 3];
      Corner ne = corners[2 - turn & 3], nw = corners[3 - turn & 3];
      if (path == 1) {
        face(true, sw, se, nw);
        face(false, se, ne, nw);
      } else if (path <= 5) {
        Corner north = nw.midpoint(ne);
        boolean west = path == 2 || path == 5;
        boolean east = path == 3 || path == 4;
        face(west, sw, north, nw);
        face(path >= 4, sw, se, north);
        face(east, se, ne, north);
      } else if (path == 6) {
        Corner south = sw.midpoint(se), north = nw.midpoint(ne);
        face(true, sw, south, nw);
        face(true, south, north, nw);
        face(false, south, se, north);
        face(false, se, ne, north);
      } else if (path <= 8) {
        Corner south = sw.midpoint(se), west = sw.midpoint(nw);
        face(path == 7, sw, south, west);
        face(path == 8, west, south, nw);
        face(path == 8, south, ne, nw);
        face(path == 8, south, se, ne);
      } else if (path <= 10) {
        Corner west = sw.midpoint(nw).inset();
        Corner north = nw.midpoint(ne).inset();
        face(path == 9, sw, west, nw);
        face(path == 9, nw, west, north);
        face(path == 9, nw, north, ne);
        face(path == 10, sw, se, west);
        face(path == 10, west, se, north);
        face(path == 10, north, se, ne);
      } else {
        Corner left = sw.inset(), right = se.inset();
        face(true, sw, se, right);
        face(true, sw, right, left);
        face(false, sw, left, nw);
        face(false, nw, left, right);
        face(false, nw, right, ne);
        face(false, se, ne, right);
      }
    }
  }

  private boolean paintedBridge(int tile) {
    return map.bridges[tile] && !map.paintsBelow[tile];
  }

  float height(float x, float y) {
    int tile = (int) clamp(x, 0, SIDE - .001f) * SIDE + (int) clamp(y, 0, SIDE - .001f);
    return surfaceHeight(x, y, map.bridges[tile]);
  }

  float surfaceHeight(float x, float y, boolean bridge) {
    x = clamp(x, 0, SIDE - .001f);
    y = clamp(y, 0, SIDE - .001f);
    int i = (int) x, j = (int) y;
    float u = x - i, v = y - j;
    int[] heights = bridge ? map.bridgeHeights : map.heights;
    int corner = i * GRID + j;
    float sw = heights[corner], se = heights[corner + GRID];
    float nw = heights[corner + 1], ne = heights[corner + GRID + 1];
    if (sw == se && sw == nw && sw == ne) return sw;
    int tile = i * SIDE + j;
    if (paintedBridge(tile) == bridge && map.shape[tile] >= 4) {
      for (int k = tileStart[tile]; k < tileStart[tile + 1]; k++) {
        float[][] face = triangles.get(k).points;
        float[] a = face[0], b = face[1], c = face[2];
        float dx = x * 128 - a[0], dy = y * 128 - a[1];
        float bx = b[0] - a[0], by = b[1] - a[1], cx = c[0] - a[0], cy = c[1] - a[1];
        float area = bx * cy - by * cx;
        float one = dx * cy - dy * cx, two = bx * dy - by * dx;
        if (one >= 0 && two >= 0 && one + two <= area)
          return a[2] + (one * (b[2] - a[2]) + two * (c[2] - a[2])) / area;
      }
    }
    if (u + v <= 1) return sw * (1 - u - v) + se * u + nw * v;
    return ne * (u + v - 1) + se * (1 - v) + nw * (1 - u);
  }

  float contourHeight(float x, float y, boolean bridge) {
    x = clamp(x, 0, SIDE - .001f);
    y = clamp(y, 0, SIDE - .001f);
    int i = (int) x, j = (int) y;
    int corner = i * GRID + j;
    int[] heights = bridge ? map.bridgeHeights : map.heights;
    float south = mix(heights[corner], heights[corner + GRID], x - i);
    float north = mix(heights[corner + 1], heights[corner + GRID + 1], x - i);
    return mix(south, north, y - j);
  }

  static int rgb(float r, float g, float b) {
    return (int) clamp(r, 0, 255) << 16 | (int) clamp(g, 0, 255) << 8 | (int) clamp(b, 0, 255);
  }
}
