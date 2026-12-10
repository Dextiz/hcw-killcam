package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class ReplayMesh {
  private static final int[] PALETTE = new int[65536];
  static {
    for (int i = 0; i < PALETTE.length; i++) PALETTE[i] = palette(i);
  }

  final float[][] vertices;
  final Face[] faces;
  final float radius, height;
  private final int topology;

  static final class Face {
    final int a, b, c, material, transparency;
    final float[][] uv;
    final int[] colors;

    Face(int a, int b, int c, int material, int transparency, float[][] uv, int[] colors) {
      this.a = a;
      this.b = b;
      this.c = c;
      this.material = material;
      this.transparency = transparency;
      this.uv = uv;
      this.colors = colors;
    }
  }

  static final class Texture {
    final int side;
    final int[] pixels;

    Texture(int side, int[] pixels) {
      this.side = side;
      this.pixels = pixels;
    }

    int sample(float u, float v) {
      int x = Math.min(side - 1, (int) ((u - Math.floor(u)) * side));
      int y = Math.min(side - 1, (int) ((v - Math.floor(v)) * side));
      return pixels[y * side + x] & 0xffffff;
    }
  }

  ReplayMesh(ByteBuffer buffer) {
    int n = buffer.getInt(), count = buffer.getInt();
    if (n < 0 || n > 65536 || count < 0 || count > 100000 || buffer.remaining() < n * 12 + count * 28)
      throw new IllegalArgumentException("Invalid replay mesh");
    vertices = new float[n][3];
    float r = 0, h = 0;
    for (float[] p : vertices) {
      for (int i = 0; i < 3; i++) p[i] = buffer.getFloat();
      r = Math.max(r, dot(p, p));
      h = Math.max(h, -p[1]);
    }
    radius = (float) Math.sqrt(r);
    height = h;
    int hash = 1;
    List<Face> visible = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      int a = buffer.getInt(), b = buffer.getInt(), c = buffer.getInt();
      int red = buffer.getInt(), green = buffer.getInt(), blue = buffer.getInt();
      int flags = buffer.getInt(), material = (flags >>> 8) - 1;
      int transparency = flags & 255;
      float[][] uv = null;
      if (material >= 0) {
        float[] p = vertices[buffer.getInt()], q = vertices[buffer.getInt()], s = vertices[buffer.getInt()];
        uv = textureUv(vertices[a], vertices[b], vertices[c], p, q, s);
      }
      if (blue == -2 || transparency == 255) continue;
      hash = 31 * (31 * (31 * hash + a) + b) + c;
      int first = color(red, material), second = blue < 0 ? first : color(green, material);
      int third = blue < 0 ? first : color(blue, material);
      visible.add(new Face(a, b, c, material, transparency, uv, new int[] {first, second, third}));
    }
    if (buffer.hasRemaining()) throw new IllegalArgumentException("Trailing mesh data");
    faces = visible.toArray(new Face[0]);
    topology = hash;
  }

  boolean compatible(ReplayMesh next) {
    if (next == null || vertices.length != next.vertices.length || faces.length != next.faces.length
        || topology != next.topology) return false;
    for (int i = 0; i < faces.length; i++) {
      Face a = faces[i], b = next.faces[i];
      if (a.a != b.a || a.b != b.b || a.c != b.c) return false;
    }
    return true;
  }

  private static int color(int value, int material) {
    return material < 0 ? PALETTE[value & 65535] : Math.max(28, Math.min(220, (value & 127) * 2)) * 0x10101;
  }

  private static float dot(float[] a, float[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }

  private static float[][] textureUv(float[] a, float[] b, float[] c, float[] p, float[] q, float[] s) {
    float[] u = {q[0] - p[0], q[1] - p[1], q[2] - p[2]};
    float[] v = {s[0] - p[0], s[1] - p[1], s[2] - p[2]};
    float uu = dot(u, u), vv = dot(v, v), uv = dot(u, v), det = uu * vv - uv * uv;
    if (Math.abs(det) < .001f) return new float[][] {{0, 0}, {1, 0}, {0, 1}};
    float[][] result = new float[3][2];
    float[] d = new float[3];
    int index = 0;
    for (float[] point : Arrays.asList(a, b, c)) {
      for (int i = 0; i < 3; i++) d[i] = point[i] - p[i];
      float du = dot(d, u), dv = dot(d, v);
      result[index][0] = (du * vv - dv * uv) / det;
      result[index++][1] = (dv * uu - du * uv) / det;
    }
    return result;
  }

  private static int palette(int h) {
    float hue = ((h >> 10) + .5f) * 6 / 64;
    float saturation = ((h >> 7 & 7) + .5f) / 8;
    float light = (h & 127) / 128f;
    float c = (1 - Math.abs(2 * light - 1)) * saturation;
    float x = c * (1 - Math.abs(hue % 2 - 1)), m = light - c / 2;
    float r = 0, g = 0, b = 0;
    switch ((int) hue) {
      case 0: r = c; g = x; break;
      case 1: r = x; g = c; break;
      case 2: g = c; b = x; break;
      case 3: g = x; b = c; break;
      case 4: r = x; b = c; break;
      default: r = c; b = x; break;
    }
    return ReplayGround.rgb(255 * (r + m), 255 * (g + m), 255 * (b + m));
  }
}
