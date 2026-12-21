package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

final class ReplayMesh {
  private static final int FACE_FIELDS = 8;
  private static final int[] PALETTE = new int[65536];
  static {
    for (int i = 0; i < PALETTE.length; i++) PALETTE[i] = palette(i);
  }

  final float[] vertices;
  private final int[] faces;
  private final float[][][] textureCoordinates;
  final float radius, height;
  private final int topology;
  private final int sharedFaceBytes;

  static final class FaceCache {
    private final Map<FaceKey, int[]> faces = new HashMap<>();

    private int[] scratch;

    private int[] acquire(int length) {
      if (scratch == null || scratch.length != length) return new int[length];
      int[] result = scratch;
      scratch = null;
      return result;
    }

    private int[] share(int[] data) {
      int[] stored = faces.computeIfAbsent(new FaceKey(data), key -> key.data);
      // The worker may reuse only a duplicate, never the canonical array owned by a mesh.
      if (stored != data && data.length <= 32 * 1024) scratch = data;
      return stored;
    }
  }

  private static final class FaceKey {
    private final int[] data;
    private final int hash;

    private FaceKey(int[] data) {
      this.data = data;
      hash = Arrays.hashCode(data);
    }

    @Override public int hashCode() { return hash; }
    @Override public boolean equals(Object other) {
      return other instanceof FaceKey && Arrays.equals(data, ((FaceKey) other).data);
    }
  }

  static final class Texture {
    final int side;
    final int[] pixels;

    private final Texture smaller;
    private final boolean filtered;
    private static final int CYCLE = 128 * 20;
    private final int scrollU, scrollV;
    final boolean animated;

    Texture(int side, int[] pixels) {
      this(side, pixels, 0, 0);
    }

    Texture(int side, int[] pixels, int direction, int speed) {
      this(side, pixels, false, direction, speed);
    }

    private Texture(int side, int[] pixels, boolean filtered, int direction, int speed) {
      // The client expresses speed in 1/128th of a tile per 20 ms game cycle.
      scrollU = direction == 2 ? -speed : direction == 4 ? speed : 0;
      scrollV = direction == 1 ? -speed : direction == 3 ? speed : 0;
      animated = scrollU != 0 || scrollV != 0;
      this.side = side;
      this.pixels = pixels;
      this.filtered = filtered;
      smaller = side >= 16 && side % 2 == 0 ? new Texture(side / 2, downsample(), true, direction, speed) : null;
    }

    static long estimatedBytes(int side) {
      long bytes = 0;
      while (true) {
        bytes += 64L + (long) side * side * Integer.BYTES;
        if (side < 16 || side % 2 != 0) return bytes;
        side /= 2;
      }
    }

    // Keep coverage across levels. Transparent texels must not darken leaf edges.
    private int[] downsample() {
      int[] result = new int[side * side / 4];
      int i = 0;
      for (int y = 0; y < side; y += 2) {
        for (int x = 0; x < side; x += 2) {
          int weight = 0, r = 0, g = 0, b = 0;
          for (int k = 0; k < 4; k++) {
            int pixel = pixels[(y + k / 2) * side + x + (k & 1)];
            int alpha = filtered ? pixel >>> 24 : (pixel & 0xffffff) == 0 ? 0 : 255;
            weight += alpha;
            r += (pixel >> 16 & 255) * alpha;
            g += (pixel >> 8 & 255) * alpha;
            b += (pixel & 255) * alpha;
          }
          if (weight != 0)
            result[i] = (weight + 2) / 4 << 24 | r / weight << 16 | g / weight << 8 | b / weight;
          i++;
        }
      }
      return result;
    }

    Texture forTriangle(float[][] uv, float screenArea) {
      float uvArea = (uv[1][0] - uv[0][0]) * (uv[2][1] - uv[0][1])
          - (uv[1][1] - uv[0][1]) * (uv[2][0] - uv[0][0]);
      float texels = Math.abs(uvArea) * side * side;
      float threshold = 2 * Math.abs(screenArea);
      Texture level = this;
      while (level.smaller != null && texels > threshold) {
        level = level.smaller;
        threshold *= 4;
      }
      return level;
    }

    int sample(float u, float v, int time) {
      if (!animated) return sample(u, v);
      // Wrap before converting to float so every loop has exactly the same sampling positions.
      u += (scrollU * time % CYCLE) / (float) CYCLE;
      v += (scrollV * time % CYCLE) / (float) CYCLE;
      float x = u * side - .5f, y = v * side - .5f;
      int ix = (int)Math.floor(x), iy = (int)Math.floor(y);
      int mask = side - 1;
      int x0 = (side & mask) == 0 ? ix & mask : Math.floorMod(ix, side);
      int y0 = (side & mask) == 0 ? iy & mask : Math.floorMod(iy, side);
      int x1 = x0 + 1 == side ? 0 : x0 + 1, y1 = y0 + 1 == side ? 0 : y0 + 1;
      int a = pixels[y0 * side + x0], b = pixels[y0 * side + x1];
      int c = pixels[y1 * side + x0], d = pixels[y1 * side + x1];
      if (transparent(a) || transparent(b) || transparent(c) || transparent(d))
        return sample(u, v);
      int dx = (int)((x - ix) * 256), dy = (int)((y - iy) * 256);
      return lerp(lerp(a, b, dx), lerp(c, d, dx), dy);
    }

    private boolean transparent(int pixel) {
      return filtered ? (pixel >>> 24) < 128 : (pixel & 0xffffff) == 0;
    }

    private static int lerp(int a, int b, int t) {
      int rb = (a & 0xff00ff) * (256 - t) + (b & 0xff00ff) * t;
      int g = (a & 0xff00) * (256 - t) + (b & 0xff00) * t;
      return (rb >>> 8 & 0xff00ff) | (g >>> 8 & 0xff00);
    }

    int sample(float u, float v) {
      int x = Math.min(side - 1, (int) ((u - Math.floor(u)) * side));
      int y = Math.min(side - 1, (int) ((v - Math.floor(v)) * side));
      int pixel = pixels[y * side + x];
      return filtered && (pixel >>> 24) < 128 ? 0 : pixel & 0xffffff;
    }
  }

  ReplayMesh(ByteBuffer buffer) {
    this(buffer, null);
  }

  ReplayMesh(ByteBuffer buffer, FaceCache faceCache) {
    int n = buffer.getInt(), count = buffer.getInt();
    if (n < 0 || n > 65536 || count < 0 || count > 100000 || buffer.remaining() < n * 12 + count * 28)
      throw new IllegalArgumentException("Invalid replay mesh");
    vertices = new float[n * 3];
    float r = 0, h = 0;
    for (int i = 0; i < vertices.length; i += 3) {
      float x = vertices[i] = buffer.getFloat();
      float y = vertices[i + 1] = buffer.getFloat();
      float z = vertices[i + 2] = buffer.getFloat();
      r = Math.max(r, x * x + y * y + z * z);
      h = Math.max(h, -y);
    }
    radius = (float) Math.sqrt(r);
    height = h;
    int hash = 1;
    int[] visible = faceCache == null ? new int[count * FACE_FIELDS] : faceCache.acquire(count * FACE_FIELDS);
    float[][][] uv = null;
    int length = 0;
    for (int i = 0; i < count; i++) {
      int a = buffer.getInt(), b = buffer.getInt(), c = buffer.getInt();
      int red = buffer.getInt(), green = buffer.getInt(), blue = buffer.getInt();
      int flags = buffer.getInt(), material = ((flags >>> 8) & 0x1ffff) - 1;
      int transparency = flags & 255;
      boolean hidden = blue == -2 || transparency == 255;
      if (material >= 0) {
        int p = buffer.getInt(), q = buffer.getInt(), s = buffer.getInt();
        if (!hidden) {
          if (uv == null) uv = new float[count][][];
          uv[length / FACE_FIELDS] = textureUv(a, b, c, p, q, s);
        }
      }
      if (hidden) continue;
      hash = 31 * (31 * (31 * hash + a) + b) + c;
      int first = color(red, material), second = blue < 0 ? first : color(green, material);
      int third = blue < 0 ? first : color(blue, material);
      visible[length++] = a;
      visible[length++] = b;
      visible[length++] = c;
      visible[length++] = material;
      visible[length++] = transparency | (flags >>> 25) << 8;
      visible[length++] = first;
      visible[length++] = second;
      visible[length++] = third;
    }
    if (buffer.hasRemaining()) throw new IllegalArgumentException("Trailing mesh data");
    int[] packed = length == visible.length ? visible : Arrays.copyOf(visible, length);
    faces = faceCache == null ? packed : faceCache.share(packed);
    sharedFaceBytes = faces == packed ? 0 : faces.length * Integer.BYTES;
    textureCoordinates = uv;
    topology = hash;
  }

  int sharedFaceBytes() { return sharedFaceBytes; }

  boolean compatible(ReplayMesh next) {
    if (next == null || vertices.length != next.vertices.length || faces.length != next.faces.length
        || topology != next.topology) return false;
    if (faces == next.faces) return true;
    for (int i = 0; i < faces.length; i += FACE_FIELDS) {
      if (faces[i] != next.faces[i] || faces[i + 1] != next.faces[i + 1]
          || faces[i + 2] != next.faces[i + 2]) return false;
    }
    return true;
  }

  int vertexCount() { return vertices.length / 3; }
  int faceCount() { return faces.length / FACE_FIELDS; }
  int a(int face) { return faces[face * FACE_FIELDS]; }
  int b(int face) { return faces[face * FACE_FIELDS + 1]; }
  int c(int face) { return faces[face * FACE_FIELDS + 2]; }
  int material(int face) { return faces[face * FACE_FIELDS + 3]; }
  int transparency(int face) { return faces[face * FACE_FIELDS + 4] & 255; }
  int priority(int face) { return faces[face * FACE_FIELDS + 4] >>> 8; }

  void colors(int face, int[] out, ReplayMesh other, float fraction) {
    colors(face, out);
    if (other == null || other.faces == faces || other.material(face) != material(face)) return;
    int t = Math.round(fraction * 256), index = face * FACE_FIELDS + 5;
    for (int i = 0; i < 3; i++)
      if (out[i] != other.faces[index + i]) out[i] = Texture.lerp(out[i], other.faces[index + i], t);
  }
  void colors(int face, int[] out) { System.arraycopy(faces, face * FACE_FIELDS + 5, out, 0, 3); }
  float[][] uv(int face) { return textureCoordinates == null ? null : textureCoordinates[face]; }

  static long estimatedBytes(int vertices, int faces, int textured) {
    return 256L + vertices * 12L + faces * FACE_FIELDS * 4L
        + (textured == 0 ? 0 : faces * 4L + textured * 112L);
  }

  private static int color(int value, int material) {
    if (material < 0) return paletteColor(value);
    // RuneLite's linear texture lighting maps 7-bit face light to 0..1. Our raster uses 128 as unity.
    return Math.round((value & 127) * (128f / 127f)) * 0x10101;
  }

  private static float dot(float[] a, float[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }

  private float[][] textureUv(int a, int b, int c, int p, int q, int s) {
    int origin = p * 3, alongU = q * 3, alongV = s * 3;
    float[] u = new float[3], v = new float[3];
    for (int i = 0; i < 3; i++) {
      u[i] = vertices[alongU + i] - vertices[origin + i];
      v[i] = vertices[alongV + i] - vertices[origin + i];
    }
    float uu = dot(u, u), vv = dot(v, v), uv = dot(u, v), det = uu * vv - uv * uv;
    if (Math.abs(det) < .001f) return new float[][] {{0, 0}, {1, 0}, {0, 1}};
    float[][] result = new float[3][2];
    float[] d = new float[3];
    int index = 0;
    for (int point : new int[] {a * 3, b * 3, c * 3}) {
      for (int i = 0; i < 3; i++) d[i] = vertices[point + i] - vertices[origin + i];
      float du = dot(d, u), dv = dot(d, v);
      result[index][0] = (du * vv - dv * uv) / det;
      result[index++][1] = (dv * uu - du * uv) / det;
    }
    return result;
  }

  static int paletteColor(int hsl) { return PALETTE[hsl & 65535]; }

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
