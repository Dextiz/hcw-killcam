package se.sandr.killcam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

final class ReplayGround {
  static final int RADIUS = 20;
  static final int SIDE = 2 * RADIUS + 1;
  static final int GRID = SIDE + 1;
  private static final float[][] UV = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
  private static final int[][] FACES = {{0, 1, 2}, {0, 2, 3}};

  final List<Triangle> triangles = new ArrayList<>();
  final ReplayLand.Terrain map;

  static final class Triangle {
    final float[][] points = new float[3][3];
    final float[][] uv = new float[3][2];
    final int[] color = new int[3], light = new int[3];
    final int texture;

    Triangle(Corner a, Corner b, Corner c, int x, int y, float[] uniform, int texture) {
      this.texture = texture;
      Corner[] corners = {a, b, c};
      for (int i = 0; i < corners.length; i++) {
        Corner p = corners[i];
        points[i][0] = (x + p.x) * 128;
        points[i][1] = (y + p.y) * 128;
        points[i][2] = p.z;
        uv[i][0] = x + p.x;
        uv[i][1] = -y - p.y;
        float[] rgb = uniform == null ? p.rgb : uniform;
        color[i] = rgb(rgb[0] * p.light, rgb[1] * p.light, rgb[2] * p.light);
        light[i] = rgb(p.light * 128, p.light * 128, p.light * 128);
      }
    }
  }

  private static final class Corner {
    final float x, y, z, light;
    final float[] rgb;

    Corner(float x, float y, float z, float light, float[] rgb) {
      this.x = x;
      this.y = y;
      this.z = z;
      this.light = light;
      this.rgb = rgb;
    }

    Corner at(float[] uv, int height) {
      return new Corner(uv[0], uv[1], height, light, rgb);
    }

    Corner between(Corner other, float t) {
      return new Corner(mix(x, other.x, t), mix(y, other.y, t), mix(z, other.z, t),
          mix(light, other.light, t), new float[] {mix(rgb[0], other.rgb[0], t),
            mix(rgb[1], other.rgb[1], t), mix(rgb[2], other.rgb[2], t)});
    }
  }

  ReplayGround(ReplayLand.Terrain map, ReplayClip.Location location) {
    this.map = map;
    float[] shadows = shadows(location);
    Corner[] grid = new Corner[GRID * GRID];
    float[][] floors = new float[map.floor.length][];
    for (int i = 0; i < floors.length; i++) floors[i] = rgbChannels(map.floor[i]);
    for (int x = 0; x < GRID; x++) {
      for (int y = 0; y < GRID; y++) {
        float[] rgb = new float[3];
        float total = 0;
        for (int i = Math.max(0, x - 4); i < Math.min(SIDE, x + 4); i++) {
          for (int j = Math.max(0, y - 4); j < Math.min(SIDE, y + 4); j++) {
            int tile = i * SIDE + j;
            if (map.floor[tile] < 0) continue;
            float w = (4.5f - Math.abs(x - i - .5f)) * (4.5f - Math.abs(y - j - .5f));
            total += w;
            for (int channel = 0; channel < 3; channel++) rgb[channel] += w * floors[tile][channel];
          }
        }
        for (int channel = 0; channel < 3; channel++) rgb[channel] /= Math.max(1, total);
        float dx = (heightAt(Math.min(SIDE, x + 1), y) - heightAt(Math.max(0, x - 1), y)) / 256;
        float dy = (heightAt(x, Math.min(SIDE, y + 1)) - heightAt(x, Math.max(0, y - 1))) / 256;
        float sun = (.79f + .44f * dx + .42f * dy) / (float) Math.sqrt(1 + dx * dx + dy * dy);
        int index = x * GRID + y;
        grid[index] = new Corner(0, 0, heightAt(x, y), (.60f + .56f * Math.max(0, sun)) * shadows[index], rgb);
      }
    }
    for (int x = 0; x < SIDE; x++) {
      for (int y = 0; y < SIDE; y++) {
        int i = x * GRID + y, tile = x * SIDE + y;
        int[] heights = map.paintsBelow[tile] ? map.lowerHeights : map.heights;
        Corner[] corners = {grid[i].at(UV[0], heights[i]), grid[i + GRID].at(UV[1], heights[i + GRID]),
            grid[i + GRID + 1].at(UV[2], heights[i + GRID + 1]), grid[i + 1].at(UV[3], heights[i + 1])};
        int texture = map.texture[tile];
        boolean overlay = map.top[tile] >= 0 || texture >= 0;
        boolean underlay = map.floor[tile] >= 0;
        float[] color = map.top[tile] >= 0 ? rgbChannels(map.top[tile]) : new float[] {115, 118, 108};
        for (int[] indices : FACES) {
          Corner a = corners[indices[0]], b = corners[indices[1]], c = corners[indices[2]];
          if (overlay) {
            Corner[] face = {a, b, c};
            float[] distance = new float[3];
            for (int d = 0; d < 3; d++) distance[d] = overlayDistance(map.shape[tile], face[d]);
            addClipped(face, distance, 1, x, y, color, texture);
            if (underlay) addClipped(face, distance, -1, x, y, null, -1);
          } else if (underlay) {
            triangles.add(new Triangle(a, b, c, x, y, null, -1));
          }
        }
      }
    }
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

  private void addClipped(Corner[] face, float[] distance, int side, int x, int y, float[] color, int texture) {
    Corner[] polygon = new Corner[4];
    int count = 0;
    for (int i = 0; i < 3; i++) {
      int next = (i + 1) % 3;
      float a = distance[i] * side, b = distance[next] * side;
      if (a >= 0) polygon[count++] = face[i];
      if (a * b < 0) polygon[count++] = face[i].between(face[next], a / (a - b));
    }
    for (int i = 1; i + 1 < count; i++)
      triangles.add(new Triangle(polygon[0], polygon[i], polygon[i + 1], x, y, color, texture));
  }

  private static float overlayDistance(int shape, Corner p) {
    int path = shape >> 2, turn = 0;
    if (path == 9) { path = 1; turn = 1; }
    else if (path == 10) { path = 1; turn = 3; }
    else if (path == 11) { path = 8; turn = 3; }
    float x = p.x, y = 1 - p.y;
    for (int i = 0; i < ((shape + turn) & 3); i++) {
      float previous = x;
      x = y;
      y = 1 - previous;
    }
    switch (path) {
      case 1: return y - x;
      case 2: return (1 - y) * .5f - x;
      case 3: return x - .5f - y * .5f;
      case 4: return x - (1 - y) * .5f;
      case 5: return .5f + y * .5f - x;
      case 6: return .5f - x;
      case 7: return y - x - .5f;
      case 8: return x - y + .5f;
      default: return 1;
    }
  }

  private float heightAt(int x, int y) { return map.heights[x * GRID + y]; }

  float height(float x, float y) { return height(x, y, false); }

  float height(float x, float y, boolean below) {
    x = clamp(x, 0, SIDE - .001f);
    y = clamp(y, 0, SIDE - .001f);
    int i = (int) x, j = (int) y;
    float u = x - i, v = y - j;
    int[] heights = below ? map.lowerHeights : map.heights;
    int corner = i * GRID + j;
    float sw = heights[corner], ne = heights[corner + GRID + 1];
    if (u >= v) return sw * (1 - u) + heights[corner + GRID] * (u - v) + ne * v;
    return sw * (1 - v) + heights[corner + 1] * (v - u) + ne * u;
  }

  float contourHeight(float x, float y, boolean below) {
    x = clamp(x, 0, SIDE - .001f);
    y = clamp(y, 0, SIDE - .001f);
    int i = (int) x, j = (int) y;
    int corner = i * GRID + j;
    int[] heights = below ? map.lowerHeights : map.heights;
    float south = mix(heights[corner], heights[corner + GRID], x - i);
    float north = mix(heights[corner + 1], heights[corner + GRID + 1], x - i);
    return mix(south, north, y - j);
  }

  static int rgb(float r, float g, float b) {
    return (int) clamp(r, 0, 255) << 16 | (int) clamp(g, 0, 255) << 8 | (int) clamp(b, 0, 255);
  }

  private static float[] rgbChannels(int rgb) {
    return new float[] {rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255};
  }
}
