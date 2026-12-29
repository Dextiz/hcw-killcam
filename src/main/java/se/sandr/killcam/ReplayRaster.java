package se.sandr.killcam;

import static java.lang.Math.*;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;

final class ReplayRaster {
  static final int WIDTH = 708, HEIGHT = 408;
  static final float FOCAL = 892.5f, ANGLE = (float) PI / 1024;
  private static final float NEAR = 48;
  enum Pass { SINGLE, FOCUS, COMPANION }
  Pass pass = Pass.SINGLE;
  boolean alternate;
  java.util.function.IntPredicate smoothing;
  ReplayTargets targets;
  final AtomicInteger pendingClockCommands;
  final ReplayResolution resolution;
  final ByteBuffer header = ByteBuffer.allocate(12);
  final int[] rgb;
  private final float[] depth;
  BufferedImage minimap;
  int width, height, time;
  float focal;
  private float ox, oy, oz, sy, cy, sp, cp, distance;
  private ReplayHd light;
  private ReplayRaster sun;
  private float offX, offY, texel;
  private Vertex[] vertices = new Vertex[0];
  private final Vertex left = new Vertex(), right = new Vertex(), center = new Vertex();
  private static final int PAGE = 4096, FACE_BYTES = 3 * 24 + 4;
  private final ByteBuffer[] pages = new ByteBuffer[16];
  private long[] order = new long[0];
  private Pattern[] textures = new Pattern[0];
  private int count;

  private ByteBuffer face(int index) {
    int page = index / PAGE;
    if (pages[page] == null) {
      pages[page] = ByteBuffer.allocate(PAGE * FACE_BYTES);
      order = Arrays.copyOf(order, index + PAGE);
      textures = Arrays.copyOf(textures, order.length);
    }
    return pages[page].position(index % PAGE * FACE_BYTES);
  }

  void finish() {
    illuminate();
    if (count == 0) return;
    Arrays.sort(order, 0, count);
    int n = count;
    count = -1;
    for (int i = 0; i < n; i++) {
      int index = (int) order[i];
      ByteBuffer face = face(index);
      left.read(face);
      right.read(face);
      center.read(face);
      fill(left, right, center, 0, face.getInt(), textures[index]);
      textures[index] = null;
    }
    count = 0;
  }

  static float clamp(float x, float lo, float hi) { return max(lo, min(hi, x)); }
  static float mix(float a, float b, float t) { return a + (b - a) * t; }

  static int capacity(PovTrack tape, boolean interactive) {
    return max(interactive ? ReplayResolution.MAX_DETAIL : WIDTH * HEIGHT, PovProjection.capacity(tape));
  }

  ReplayRaster(int capacity, ReplayResolution resolution, AtomicInteger commands) {
    this.resolution = resolution;
    pendingClockCommands = commands;
    rgb = new int[capacity];
    depth = new float[capacity];
    targets = new ReplayTargets(capacity);
  }

  ReplayRaster(int side) {
    width = height = side;
    depth = new float[side*side];
    rgb = null;
    resolution = null;
    pendingClockCommands = null;
  }

  void light(ReplayScene.World world, ReplayGround land, float x, float y) {
    light = world.enabled != null && world.enabled.getAsBoolean() ? land.light : null;
    Arrays.fill(rgb, 0, width * height, light == null ? 0x242b2a : light.sky);
    sun = light == null ? null : world.shadow;
    if (sun == null) return;
    Arrays.fill(sun.depth, Float.NEGATIVE_INFINITY);
    float h = land.height(x,y);
    texel = 2048f/sun.width;
    offX = sun.width/2 + (ox + light.dx*oz)/texel - round((x*128 + light.dx*h)/texel);
    offY = sun.width/2 - (oy + light.dy*oz)/texel + round((y*128 + light.dy*h)/texel);
  }

  void illuminate() {
    if (light == null) return;
    // Reconstruct visible points from inverse depth before drawing any interface.
    for (int y = 0, i = 0; y < height; y++) for (int x = 0; x < width; x++, i++) {
      if (depth[i] == 0 || rgb[i] >>> 24 == 1) continue;
      int k = 16;
      if (sun != null) {
        float d = 1/depth[i], unit = d/focal;
        float vx = (x + .5f - width*.5f)*unit, vy = (height*.5f - y - .5f)*unit;
        float away = vy*sp + (d-distance)*cp, z = vy*cp - (d-distance)*sp;
        float sx = offX + (vx*cy-away*sy+light.dx*z)/texel - .5f;
        float row = offY - (vx*sy+away*cy+light.dy*z)/texel - .5f;
        int u = (int) sx, v = (int) row, n = sun.width;
        if (sx >= 0 && row >= 0 && u < n-1 && v < n-1) {
          int j = v*n+u;
          float[] map = sun.depth;
          float bias = z+2*texel;
          k = round(mix(mix(map[j]>bias?0:16, map[j+1]>bias?0:16, sx-u),
              mix(map[j+n]>bias?0:16, map[j+n+1]>bias?0:16, sx-u), row-v));
        }
      }
      rgb[i] = light.shade(rgb[i], k);
    }
  }

  void size(int w, int h, int logical, boolean resizable) {
    int requested = resolution == null ? w : resolution.width(w, h, logical, rgb.length, resizable);
    width = max(1, min(requested, (int) sqrt((double) rgb.length * w / h)));
    height = min(rgb.length / width, max(1, round(width * (float) h / w)));
  }

  void reset(float x, float y, float z, float yaw, float pitch, float distance) {
    ox = x * 128;
    oy = y * 128;
    oz = z;
    sy = (float) sin(yaw * ANGLE);
    cy = (float) cos(yaw * ANGLE);
    sp = (float) sin(pitch * ANGLE);
    cp = (float) cos(pitch * ANGLE);
    this.distance = distance;
    focal = FOCAL * width / WIDTH;
    Arrays.fill(depth, 0, width * height, 0);
    count = 0;
    targets.reset(width * height);
  }

  static final class Vertex {
    Vertex shadow;
    float x, y, z, u, v, d, tu, tv;
    int tint, splats, bar;

    void write(ByteBuffer out) {
      out.putFloat(x).putFloat(y).putFloat(z).putInt(tint).putFloat(tu).putFloat(tv);
    }

    void read(ByteBuffer in) {
      x = in.getFloat();
      y = in.getFloat();
      z = in.getFloat();
      tint = in.getInt();
      uv(in.getFloat(), in.getFloat());
    }

    void uv(float s, float t) { tu = s; tv = t; }

    void screen(float u, float v, float d, int w, int h) {
      this.u = u;
      this.v = v;
      this.d = d;
      z = 1 / max(d, NEAR);
      x = w * .5f + u * z;
      y = h * .5f - v * z;
    }
  }

  Vertex project(Vertex p, float x, float y, float z) {
    x -= ox;
    y -= oy;
    z -= oz;
    float away = y * cy - x * sy;
    p.screen((x * cy + y * sy) * focal, (away * sp + z * cp) * focal,
        distance + away * cp - z * sp, width, height);
    return p;
  }

  @RequiredArgsConstructor
  static final class Mesh {
    final short[] xyz, indices;
    final int[] colors;
    final int height, radius;
    final Mapping[] maps;
  }

  @RequiredArgsConstructor
  static final class Pattern {
    final int fallback;
    private int[] pixels;
    private int side;
    private float du, dv;
    private Pattern smaller;
    Pattern hd, flow;
    float flowU, flowV, strength;
    boolean unlit;

    void replace(int[] pixels, boolean unlit, float[] scroll) {
      hd = new Pattern(fallback);
      hd.load(pixels, 0, 0);
      for (Pattern p = hd; p != null; p = p.smaller) {
        p.unlit = unlit;
        p.du = scroll == null ? du : scroll[0]*2.56f;
        p.dv = scroll == null ? dv : scroll[1]*2.56f;
      }
    }

    void load(int[] pixels, int direction, int speed) {
      this.pixels = pixels;
      side = (int) sqrt(pixels.length);
      du = direction == 2 ? -speed : direction == 4 ? speed : 0;
      dv = direction == 1 ? -speed : direction == 3 ? speed : 0;
      if (side <= 8) return;
      var next = new int[pixels.length / 4];
      for (int i = 0; i < next.length; i++) {
        int j = i / (side/2) * side * 2 + i * 2 % side, rb = 0, g = 0, count = 0;
        for (int k = 0; k < 4; k++) {
          int p = pixels[j + k/2*side + (k&1)] & 0xffffff;
          if (p == 0) continue;
          rb += p & 0xff00ff;
          g += p & 0xff00;
          count++;
        }
        if (count >= 2) next[i] = ((rb >>> 16) / count << 16) | (g / count & 0xff00) | (rb & 1023) / count;
      }
      smaller = new Pattern(fallback);
      smaller.load(next, direction, speed);
    }

    int pixel(float u, float v) {
      if (pixels == null) return fallback;
      int mask = side - 1;
      float x = u * side - .5f, y = v * side - .5f;
      int ix = (int) floor(x), iy = (int) floor(y);
      int l = ix & mask, r = ix+1 & mask, t = (iy & mask)*side, b = (iy+1 & mask)*side;
      int a = pixels[t+l], c = pixels[t+r], d = pixels[b+l], e = pixels[b+r];
      if (a == 0 || c == 0 || d == 0 || e == 0)
        return pixels[(y-iy < .5f ? t : b) + (x-ix < .5f ? l : r)] & 0xffffff;
      int f = (int) ((x-ix)*256);
      return blend(blend(a,c,f), blend(d,e,f), (int) ((y-iy)*256));
    }
  }

  @lombok.Value
  static class Mapping {
    int offset;
    Pattern texture;
    int a, b, c;
  }

  private float dot(Vertex o, Vertex a, Vertex b) {
    return ((a.u-o.u)*(b.u-o.u) + (a.v-o.v)*(b.v-o.v)) / (focal*focal) + (a.d-o.d)*(b.d-o.d);
  }

  private void map(Mapping m, Vertex a, Vertex b, Vertex c) {
    Vertex o = vertices[m.a], s = vertices[m.b], t = vertices[m.c];
    float ss = dot(o, s, s), st = dot(o, s, t), tt = dot(o, t, t);
    float det = ss*tt - st*st;
    if (det < .001f || o == a && s == b && t == c) {
      a.uv(0, 0); b.uv(1, 0); c.uv(0, 1);
      return;
    }
    for (int i = 0; i < 3; i++) {
      Vertex p = i == 0 ? a : i == 1 ? b : c;
      float ps = dot(o, p, s), pt = dot(o, p, t);
      p.uv((ps*tt - pt*st) / det, (pt*ss - ps*st) / det);
    }
  }

  void draw(Mesh mesh, Mesh next, float t, float x, float y, float z, float yaw, int pick) {
    if (mesh == null) return;
    project(center, x, y, z);
    float margin = mesh.radius * focal / max(NEAR, center.d - mesh.radius);
    if (center.d + mesh.radius < NEAR || center.x < -margin || center.x > width + margin
        || center.y < -margin || center.y > height + margin) return;
    float s = (float) sin(yaw * ANGLE), c = (float) cos(yaw * ANGLE);
    short[] a = mesh.xyz;
    short[] b = next != null && next.indices == mesh.indices && next.xyz.length == a.length ? next.xyz : a;
    int count = a.length / 3;
    if (vertices.length < count) {
      vertices = new Vertex[count];
      Arrays.setAll(vertices, i -> new Vertex());
    }
    for (int i = 0, j = 0; i < count; i++, j += 3) {
      float u = mix(a[j], b[j], t), v = mix(a[j + 2], b[j + 2], t);
      float px = x + u*c + v*s, py = y + v*c - u*s, pz = z - mix(a[j+1], b[j+1], t);
      Vertex p = project(vertices[i], px, py, pz);
      if (sun != null) {
        if (p.shadow == null) p.shadow = new Vertex();
        p.shadow.x = offX + (px-ox + (pz-oz)*light.dx)/texel;
        p.shadow.y = offY - (py-oy + (pz-oz)*light.dy)/texel;
        p.shadow.z = pz-oz;
      }
    }
    short[] idx = mesh.indices;
    int mapped = 0;
    int[] tint = b == a || next.colors == mesh.colors ? null : next.colors;
    for (int j = 0; j < mesh.colors.length; j += 3) {
      if (mesh.colors[j] == 0) continue;
      Vertex p = vertices[idx[j] & 65535], q = vertices[idx[j+1] & 65535], v = vertices[idx[j+2] & 65535];
      p.tint = mesh.colors[j];
      if (tint != null && (p.tint ^ tint[j]) >>> 24 != 0)
        p.tint = (p.tint & 0xffffff) | round(mix(p.tint >>> 24, tint[j] >>> 24, t)) << 24;
      q.tint = mesh.colors[j+1];
      v.tint = mesh.colors[j+2];
      Pattern texture = null;
      if (mesh.maps != null && mapped < mesh.maps.length && mesh.maps[mapped].offset == j) {
        var m = mesh.maps[mapped++];
        map(m, p, q, v);
        texture = m.texture;
      }
      if (sun != null && p.tint >>> 24 == 255) sun.fill(p.shadow, q.shadow, v.shadow, -1, 0, null);
      triangle(p, q, v, 0, pick, texture);
    }
  }

  void mid(Vertex out, Vertex a, Vertex b) {
    out.uv((a.tu+b.tu)*.5f, (a.tv+b.tv)*.5f);
    out.screen((a.u+b.u)*.5f, (a.v+b.v)*.5f, (a.d+b.d)*.5f, width, height);
    out.tint = 0xff000000 | blend(a.tint, b.tint, 128);
  }

  private void cut(Vertex a, Vertex b, Vertex out) {
    float t = (NEAR - a.d) / (b.d - a.d);
    out.uv(mix(a.tu, b.tu, t), mix(a.tv, b.tv, t));
    out.tint = (a.tint & 0xff000000) | blend(a.tint, b.tint, round(256*t));
    out.screen(mix(a.u, b.u, t), mix(a.v, b.v, t), NEAR, width, height);
  }

  void triangle(Vertex a, Vertex b, Vertex c, int color, int pick, Pattern texture) {
    if (a.d >= NEAR && b.d >= NEAR && c.d >= NEAR) {
      fill(a, b, c, color, pick, texture);
      return;
    }
    if (a.d < NEAR && b.d < NEAR && c.d < NEAR) return;
    while ((a.d < NEAR) == (b.d < NEAR) || (a.d < NEAR) == (c.d < NEAR)) {
      Vertex v = a; a = b; b = c; c = v;
    }
    cut(a, b, left);
    cut(a, c, right);
    if (a.d >= NEAR) fill(a, left, right, color, pick, texture);
    else {
      fill(left, b, c, color, pick, texture);
      fill(left, c, right, color, pick, texture);
    }
  }

  private void fill(Vertex a, Vertex b, Vertex c, int color, int pick, Pattern texture) {
    float dx = b.x - a.x, dy = b.y - a.y, ex = c.x - a.x, ey = c.y - a.y;
    float area = dx * ey - dy * ex;
    if (area >= -.001f) {
      if (area > .001f && color == 0 && a.tint >>> 24 < 255) fill(a, c, b, 0, pick, texture);
      return;
    }
    int x0 = max(0, (int) ceil(min(a.x, min(b.x, c.x)) - .5f));
    int x1 = min(width - 1, (int) floor(max(a.x, max(b.x, c.x)) - .5f));
    int y0 = max(0, (int) ceil(min(a.y, min(b.y, c.y)) - .5f));
    int y1 = min(height - 1, (int) floor(max(a.y, max(b.y, c.y)) - .5f));
    if (x1 < x0 || y1 < y0) return;
    float dz = (b.z - a.z) / area, ez = (c.z - a.z) / area, sx = x0 + .5f - a.x;
    int ca = color == 0 ? a.tint : color, cb = color == 0 ? b.tint : color, cc = color == 0 ? c.tint : color;
    int alpha = ca >>> 24;
    if (alpha < 255 && color == 0 && count >= 0 && count < pages.length * PAGE) {
      ByteBuffer face = face(count);
      a.write(face);
      b.write(face);
      c.write(face);
      face.putInt(pick);
      textures[count] = texture;
      // Positive inverse depth sorts back to front, with draw order breaking ties.
      order[count] = (long) Float.floatToIntBits(a.z + b.z + c.z) << 32 | count;
      count++;
      return;
    }
    boolean smooth = ca != cb || cb != cc;
    float scale = 256 / area, s = 0, t = 0, ds = 0, dt = 0, es = 0, et = 0, scrollX = 0, scrollY = 0;
    Pattern current = light != null && texture != null && texture.flow != null ? texture : null;
    if (texture != null) {
      if (light != null && texture.hd != null) texture = texture.hd;
      else if (texture.fallback < 0) texture = null;
    }
    boolean emissive = light != null && texture != null && texture.unlit;
    if (texture != null) {
      float span = abs((b.tu-a.tu)*(c.tv-a.tv) - (b.tv-a.tv)*(c.tu-a.tu));
      while (texture.smaller != null && span * texture.side * texture.side > -2*area)
        texture = texture.smaller;
      s = a.tu * a.z;
      t = a.tv * a.z;
      ds = (b.tu * b.z - s) / area;
      dt = (b.tv * b.z - t) / area;
      es = (c.tu * c.z - s) / area;
      et = (c.tv * c.z - t) / area;
      scrollX = texture.du * time / (128 * 20f);
      scrollY = texture.dv * time / (128 * 20f);
    }
    for (int y = y0; y <= y1; y++) {
      float sy = y + .5f - a.y, u = sx * ey - sy * ex, v = sy * dx - sx * dy;
      for (int i = y * width + x0, end = y * width + x1; i <= end; i++, u += ey, v -= dy) {
        if (u > 0 || v > 0 || u + v < area) continue;
        float z = a.z + u * dz + v * ez;
        if (z <= depth[i] * (rgb == null ? 1 : 1.000004f)) continue;
        if (rgb == null) { depth[i] = z; continue; }
        int shade = ca;
        if (smooth) {
          int wb = (int) (u * scale), wc = (int) (v * scale), wa = 256 - wb - wc;
          shade = (((ca & 0xff00ff) * wa + (cb & 0xff00ff) * wb + (cc & 0xff00ff) * wc & 0xff00ff00)
              | ((ca & 0xff00) * wa + (cb & 0xff00) * wb + (cc & 0xff00) * wc & 0xff0000)) >>> 8;
        }
        if (texture != null) {
          float d = 1 / z, tx = (s + ds*u + es*v)*d + scrollX, ty = (t + dt*u + et*v)*d + scrollY;
          if (current != null) {
            int drift = current.flow.pixel(tx-time*current.flowU, ty-time*current.flowV);
            tx += (drift >> 16 & 255)*current.strength;
            ty += (drift >> 8 & 255)*current.strength;
          }
          int pixel = texture.pixel(tx, ty);
          if (pixel == 0) continue;
          if (texture.fallback < 0) {
            int gain = 128 + (pixel >> 8 & 255);
            shade = min(255, (shade>>16&255)*gain>>8)<<16 | min(255, (shade>>8&255)*gain>>8)<<8
                | min(255, (shade&255)*gain>>8);
          } else shade = emissive ? pixel | 1<<24 : blend(0, pixel, shade & 255);
        }
        rgb[i] = alpha == 255 ? shade : blend(rgb[i], shade, alpha);
        if (alpha == 255) depth[i] = z;
        if (alpha >= 128 && (pick != 0 || alpha == 255)) targets.pixels[i] = (short) pick;
      }
    }
  }

  static int blend(int bg, int fg, int a) {
    int b = 256 - a;
    return (((bg & 0xff00ff) * b + (fg & 0xff00ff) * a & 0xff00ff00)
        | ((bg & 0xff00) * b + (fg & 0xff00) * a & 0xff0000)) >>> 8;
  }
}
