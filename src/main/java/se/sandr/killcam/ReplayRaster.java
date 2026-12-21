package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import static se.sandr.killcam.ReplayMotion.ANGLE;
import static se.sandr.killcam.ReplayMotion.mix;

/** Perspective projection and depth-tested rendering of local cache assets. */
final class ReplayRaster {
  static final int WIDTH = ReplayWindow.WIDTH, HEIGHT = ReplayWindow.HEIGHT;
  static final float FOCAL = 595 * 1.5f;
  static final double DEFAULT_BRIGHTNESS = .8;
  private static final float NEAR = 48;
  private static final int MAX_TRANSLUCENT_FACES = 16_384;
  private static final float[][] NO_PROJECTED_VERTICES = new float[0][];
  final int[] rgb = new int[WIDTH * HEIGHT];
  ReplayTargets targets = new ReplayTargets();
  private final float[] depth = new float[rgb.length];
  private final int[] palette = new int[256];
  private final int[] faceColors = new int[3];
  private final float[] a = new float[6], b = new float[6], c = new float[6];
  private final TranslucentFace[] translucent = new TranslucentFace[MAX_TRANSLUCENT_FACES];
  private int faceCount;
  private boolean overflow, translucentPass;
  private float[][] projected = NO_PROJECTED_VERTICES;
  private ByteBuffer frame;
  final ByteBuffer header = ByteBuffer.allocate(12);
  private double brightness = Double.NaN;
  int textureTime;
  private final float[][] blendedUv = new float[3][2];
  private float focusX, focusY, height, sy, cy, sp, cp, distance;
  private float depthScale = 1;

  private static final class TranslucentFace {
    final float[] a = new float[3], b = new float[3], c = new float[3];
    final int[] colors = new int[3];
    ReplayMesh.Texture texture;
    float[][] uv;
    int transparency;
    float scale;
    byte actor;

    void set(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture,
        float[][] uv, int transparency) {
      System.arraycopy(a, 0, this.a, 0, 3);
      System.arraycopy(b, 0, this.b, 0, 3);
      System.arraycopy(c, 0, this.c, 0, 3);
      System.arraycopy(colors, 0, this.colors, 0, 3);
      this.texture = texture;
      this.uv = uv;
      this.transparency = transparency;
    }

    double reciprocalDepth() { return (a[2] + b[2] + c[2]) * scale; }
  }

  ReplayRaster() { setBrightness(DEFAULT_BRIGHTNESS); }

  ByteBuffer frame() {
    if (frame == null) frame = ByteBuffer.allocate(12 + rgb.length * 3);
    return frame.clear();
  }

  // Compatibility for byte consumers. The in-client overlay takes the RGB integers directly.
  byte[] packedFrame() {
    ByteBuffer out = frame();
    out.put(header.array());
    int offset = out.position();
    byte[] bytes = out.array();
    for (int pixel : rgb) {
      bytes[offset++] = (byte) pixel;
      bytes[offset++] = (byte) (pixel >> 8);
      bytes[offset++] = (byte) (pixel >> 16);
    }
    return bytes;
  }

  void release() {
    frame = null;
    faceCount = 0;
    Arrays.fill(translucent, null);
    projected = NO_PROJECTED_VERTICES;
  }

  void reset(float x, float y, float height, float yaw, float pitch, float distance) {
    overflow = translucentPass = false;
    depthScale = 1;
    targets.clear();
    Arrays.fill(rgb, 0x242b2a);
    Arrays.fill(depth, 0);
    clearFaces();
    focusX = x * 128;
    focusY = y * 128;
    this.height = height;
    sy = (float) Math.sin(yaw * ANGLE);
    cy = (float) Math.cos(yaw * ANGLE);
    sp = (float) Math.sin(pitch * ANGLE);
    cp = (float) Math.cos(pitch * ANGLE);
    this.distance = distance;
  }

  void setBrightness(double value) {
    double next = Double.isFinite(value) && value > 0 ? value : DEFAULT_BRIGHTNESS;
    if (next == brightness) return;
    brightness = next;
    for (int i = 0; i < palette.length; i++)
      palette[i] = (int) Math.round(255 * Math.pow(i / 255.0, brightness));
  }

  float[] project(float x, float y, float h) {
    float[] point = new float[3];
    project(x, y, h, point);
    return point;
  }

  private void project(float x, float y, float h, float[] out) {
    float dx = x - focusX, dy = y - focusY, up = h - height;
    float right = dx * cy + dy * sy, away = dy * cy - dx * sy;
    float z = distance + away * cp - up * sp;
    float vertical = away * sp + up * cp;
    screen(right, vertical, z, out);
    if (out.length > 3) {
      out[3] = right;
      out[4] = vertical;
      out[5] = z;
    }
  }

  private static void screen(float right, float vertical, float z, float[] out) {
    if (z < NEAR) {
      out[2] = 0;
      return;
    }
    out[0] = WIDTH * .5f + right * FOCAL / z;
    out[1] = HEIGHT * .5f - vertical * FOCAL / z;
    out[2] = 1 / z;
  }

  void ground(ReplayGround ground, Map<Integer, ReplayMesh.Texture> textures) {
    if (translucentPass) return;
    for (ReplayGround.Triangle tile : ground.triangles) {
      float[][] p = tile.points;
      project(p[0][0], p[0][1], p[0][2], a);
      project(p[1][0], p[1][1], p[1][2], b);
      project(p[2][0], p[2][1], p[2][2], c);
      ReplayMesh.Texture texture = tile.texture < 0 ? null : textures.get(tile.texture);
      face(a, b, c, texture == null ? tile.color : tile.light, texture, tile.uv, 0);
    }
  }

  void mesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, ReplayMesh.Texture> textures,
      float x, float y, float h, float yaw, float tilt) {
    mesh(mesh, tween, blend, textures, x, y, h, yaw, tilt, null, null, null, false);
  }

  void crowdMesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, ReplayMesh.Texture> textures,
      float x, float y, float h, float yaw, boolean dense) {
    mesh(mesh, tween, blend, textures, x, y, h, yaw, 0, null, null, null, dense);
  }

  /** Returns true when the scenery was hidden because it covers the player. */
  boolean scenery(ReplayMesh mesh, Map<Integer, ReplayMesh.Texture> textures, float x, float y, float h,
      float yaw, float[][] subject) {
    return mesh(mesh, null, 0, textures, x, y, h, yaw, 0, subject, null, null, false);
  }

  boolean scenery(ReplayMesh mesh, Map<Integer, ReplayMesh.Texture> textures, float x, float y,
      ReplayGround ground, ReplayLand.TerrainProp prop, float[][] subject) {
    float h = prop.contour < 0 ? ground.height(x, y, prop.below) : ground.contourHeight(x, y, prop.below);
    return mesh(mesh, null, 0, textures, x, y, h, prop.yaw, 0, subject, ground, prop, false);
  }

  private boolean mesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, ReplayMesh.Texture> textures,
      float x, float y, float h, float yaw, float tilt, float[][] subject,
      ReplayGround ground, ReplayLand.TerrainProp prop, boolean cullBackfaces) {
    project(x * 128, y * 128, h, a);
    float radius = tween == null ? mesh.radius : Math.max(mesh.radius, tween.radius);
    float margin = 2 * radius * FOCAL * a[2];
    if (a[2] > 0 && (a[0] < -margin || a[0] > WIDTH + margin || a[1] < -margin || a[1] > HEIGHT + margin))
      return false;
    float sin = (float) Math.sin(yaw * ANGLE), cos = (float) Math.cos(yaw * ANGLE);
    float st = (float) Math.sin(tilt), ct = (float) Math.cos(tilt);
    int vertices = mesh.vertexCount();
    if (projected.length < vertices) projected = new float[vertices][6];
    for (int i = 0; i < vertices; i++) {
      int offset = i * 3;
      float vx = mesh.vertices[offset], vy = mesh.vertices[offset + 1], vz = mesh.vertices[offset + 2];
      if (tween != null) {
        vx = mix(vx, tween.vertices[offset], blend);
        vy = mix(vy, tween.vertices[offset + 1], blend);
        vz = mix(vz, tween.vertices[offset + 2], blend);
      }
      float forward = vz * ct + vy * st;
      float worldX = x * 128 + vx * cos + forward * sin;
      float worldY = y * 128 + forward * cos - vx * sin;
      float worldZ = h + vz * st - vy * ct;
      if (prop != null && prop.contour >= 0) {
        float weight = prop.contour == 0 ? 1
            : Math.max(0, 1 + vy * 65536 / (Math.max(1, mesh.height) * prop.contour));
        worldZ += weight * (ground.contourHeight(worldX / 128, worldY / 128, prop.below) - h);
      }
      project(worldX, worldY, worldZ, projected[i]);
    }
    if (subject != null && obscuresSubject(mesh, textures, subject)) return true;
    for (int i = 0; i < mesh.faceCount(); i++) {
      float[] p = projected[mesh.a(i)], q = projected[mesh.b(i)], r = projected[mesh.c(i)];
      // Cache actor faces are wound towards the camera when the screen determinant is negative.
      // Never use stale screen coordinates for a vertex behind the near plane.
      if (cullBackfaces && p[2] > 0 && q[2] > 0 && r[2] > 0 && determinant(p,q,r) >= 0) continue;
      int alpha = mesh.transparency(i), material = mesh.material(i);
      if (tween != null && mesh.material(i) == tween.material(i) && alpha != tween.transparency(i))
        alpha = Math.round(mix(alpha, tween.transparency(i), blend));
      if ((translucentPass && alpha == 0) || (overflow && alpha != 0)) continue;
      ReplayMesh.Texture texture = material < 0 ? null : textures.get(material);
      // Like the client depth bias, priority breaks near-coplanar ties only.
      // Keep perspective interpolation on the unmodified depth.
      depthScale = 1 + mesh.priority(i) / (128f * NEAR);
      mesh.colors(i, faceColors, tween, blend);
      float[][] uv = mesh.uv(i);
      if (alpha == 0 && texture != null && texture.animated && tween != null && tween.material(i) == material) {
        float[][] next = tween.uv(i);
        for (int j = 0; j < 3; j++) {
          blendedUv[j][0] = mix(uv[j][0], next[j][0], blend);
          blendedUv[j][1] = mix(uv[j][1], next[j][1], blend);
        }
        uv = blendedUv;
      }
      face(p, q, r, faceColors, texture, uv, alpha);
    }
    depthScale = 1;
    return false;
  }

  private boolean obscuresSubject(ReplayMesh mesh, Map<Integer, ReplayMesh.Texture> textures, float[][] subject) {
    int coverage = 0;
    for (int face = 0; face < mesh.faceCount(); face++) {
      if (mesh.transparency(face) >= 128) continue;
      float[] a = projected[mesh.a(face)], b = projected[mesh.b(face)], c = projected[mesh.c(face)];
      if (a[2] == 0 || b[2] == 0 || c[2] == 0) continue;
      float uX = b[1] - c[1], uY = c[0] - b[0], vX = c[1] - a[1], vY = a[0] - c[0];
      float det = uX * (a[0] - c[0]) + uY * (a[1] - c[1]);
      if (Math.abs(det) < .01f) continue;
      float near = Math.max(a[2], Math.max(b[2], c[2]));
      ReplayMesh.Texture texture = null;
      boolean checkedTexture = false;
      for (int i = 0; i < subject.length; i++) {
        float[] p = subject[i];
        if ((coverage & (1 << i)) != 0 || p[2] <= 0 || near <= p[2] * 1.02f) continue;
        float dx = p[0] - c[0], dy = p[1] - c[1];
        float u = (uX * dx + uY * dy) / det, v = (vX * dx + vY * dy) / det, w = 1 - u - v;
        if (u < 0 || v < 0 || w < 0) continue;
        float ua = a[2] * u, vb = b[2] * v, wc = c[2] * w, z = ua + vb + wc;
        if (z <= p[2] * 1.02f) continue;
        if (!checkedTexture) {
          int material = mesh.material(face);
          texture = material < 0 ? null : textures.get(material);
          if (texture != null) texture = texture.forTriangle(mesh.uv(face), det);
          checkedTexture = true;
        }
        if (texture != null && sample(texture, mesh.uv(face), ua, vb, wc, z) == 0) continue;
        coverage |= 1 << i;
        if (Integer.bitCount(coverage) >= 2) return true;
      }
    }
    return false;
  }

  private void face(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture,
      float[][] uv, int transparency) {
    if (a[2] > 0 && b[2] > 0 && c[2] > 0) {
      submit(a, b, c, colors, texture, uv, transparency);
    } else if (a[2] > 0 || b[2] > 0 || c[2] > 0) {
      clipFace(a, b, c, colors, texture, uv, transparency);
    }
  }

  private void clipFace(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture,
      float[][] uv, int transparency) {
    float[][] vertices = {a, b, c}, clipped = new float[4][];
    int[] shades = new int[4];
    float[][] coordinates = texture == null ? null : new float[4][];
    int count = 0;
    for (int i = 0; i < 3; i++) {
      int next = (i + 1) % 3;
      float[] from = vertices[i], to = vertices[next];
      boolean inside = from[2] > 0;
      if (inside) {
        clipped[count] = from;
        shades[count] = colors[i];
        if (coordinates != null) coordinates[count] = uv[i];
        count++;
      }
      if (inside != (to[2] > 0)) {
        float t = (NEAR - from[5]) / (to[5] - from[5]);
        float[] point = new float[3];
        screen(mix(from[3], to[3], t), mix(from[4], to[4], t), NEAR, point);
        clipped[count] = point;
        shades[count] = mixColor(colors[i], colors[next], t);
        if (coordinates != null) {
          coordinates[count] = new float[] {mix(uv[i][0], uv[next][0], t), mix(uv[i][1], uv[next][1], t)};
        }
        count++;
      }
    }
    for (int i = 1; i + 1 < count; i++) {
      int[] triangleColors = {shades[0], shades[i], shades[i + 1]};
      float[][] triangleUv = coordinates == null ? null : new float[][] {coordinates[0], coordinates[i], coordinates[i + 1]};
      submit(clipped[0], clipped[i], clipped[i + 1], triangleColors, texture, triangleUv, transparency);
    }
  }

  private void submit(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture,
      float[][] uv, int transparency) {
    if (transparency == 0) {
      triangle(a, b, c, colors, texture, uv, 0);
      return;
    }
    if (overflow || Math.abs(determinant(a, b, c)) < .01f
        || Math.max(a[0], Math.max(b[0], c[0])) <= 0 || Math.min(a[0], Math.min(b[0], c[0])) >= WIDTH
        || Math.max(a[1], Math.max(b[1], c[1])) <= 0 || Math.min(a[1], Math.min(b[1], c[1])) >= HEIGHT) return;
    if (faceCount == MAX_TRANSLUCENT_FACES) {
      if (!translucentPass) {
        overflow = true;
        return;
      }
      drawTranslucentFaces();
    }
    if (translucent[faceCount] == null) translucent[faceCount] = new TranslucentFace();
    translucent[faceCount].actor = targets.current;
    translucent[faceCount].scale = depthScale;
    translucent[faceCount++].set(a, b, c, colors, texture, uv, transparency);
  }

  private void clearFaces() {
    // Reuse the vertex and color arrays within this replay without pinning textures.
    while (faceCount > 0) {
      TranslucentFace face = translucent[--faceCount];
      face.texture = null;
      face.uv = null;
    }
  }

  // Dense scenes replay transparency in bounded batches against the finished opaque depth buffer.
  boolean repeatForTransparency() {
    if (!overflow) return false;
    clearFaces();
    overflow = false;
    translucentPass = true;
    targets.repeat();
    return true;
  }

  void drawTranslucentFaces() {
    byte previous = targets.current;
    float savedScale = depthScale;
    Arrays.sort(translucent, 0, faceCount, Comparator.comparingDouble(TranslucentFace::reciprocalDepth));
    for (int i = 0; i < faceCount; i++) {
      TranslucentFace face = translucent[i];
      targets.current = face.actor;
      depthScale = face.scale;
      triangle(face.a, face.b, face.c, face.colors, face.texture, face.uv, face.transparency);
    }
    targets.current = previous;
    depthScale = savedScale;
    clearFaces();
  }

  private static float determinant(float[] a, float[] b, float[] c) {
    return (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
  }

  private void triangle(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture,
      float[][] uv, int transparency) {
    // Nothing to cover during terrain and scenery. Avoid writing a second full screen of zeroes.
    byte[] pick = targets.hasActors() ? targets.pixels : null;
    byte tag = targets.current;
    float det = determinant(a, b, c);
    if (Math.abs(det) < .01f) return;
    int minX = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
    int maxX = Math.min(WIDTH, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
    int minY = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
    int maxY = Math.min(HEIGHT, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
    if (minX >= maxX || minY >= maxY) return;
    float du = (b[1] - c[1]) / det, dv = (c[1] - a[1]) / det;
    float duY = (c[0] - b[0]) / det, dvY = (a[0] - c[0]) / det;
    if (texture != null) texture = texture.forTriangle(uv, det);
    boolean ownsU = transparency == 0 || ownsEdge(b, c, det);
    boolean ownsV = transparency == 0 || ownsEdge(c, a, det);
    boolean ownsW = transparency == 0 || ownsEdge(a, b, det);
    float xx = minX + .5f - c[0];
    int ca = colors[0], cb = colors[1], cc = colors[2];
    boolean flat = ca == cb && cb == cc;
    for (int y = minY; y < maxY; y++) {
      float yy = y + .5f - c[1];
      float u = xx * du + yy * duY, v = xx * dv + yy * dvY;
      for (int x = minX, i = y * WIDTH + x; x < maxX; x++, i++, u += du, v += dv) {
        float w = 1 - u - v;
        if (u < -.0001f || v < -.0001f || w < -.0001f) continue;
        if ((!ownsU && u <= .0001f) || (!ownsV && v <= .0001f) || (!ownsW && w <= .0001f)) continue;
        float ua = a[2] * u, vb = b[2] * v, wc = c[2] * w, z = ua + vb + wc;
        float depthWithPriority = z * depthScale;
        if (depthWithPriority <= depth[i]) continue;
        int color;
        if (texture != null) {
          int pixel = sample(texture, uv, ua, vb, wc, z);
          if (pixel == 0) continue;
          color = darken(pixel, light(ca, cb, cc, 0, u, v, w) / 128);
        } else if (flat) {
          color = ca;
        } else {
          color = ReplayGround.rgb(light(ca, cb, cc, 16, u, v, w), light(ca, cb, cc, 8, u, v, w),
              light(ca, cb, cc, 0, u, v, w));
        }
        int lit = texture == null ? shade(color) : color;
        if (transparency == 0) {
          depth[i] = depthWithPriority;
          rgb[i] = lit;
          if (pick != null) pick[i] = tag;
        } else {
          if (tag != 0 && transparency < 224) pick[i] = tag;
          rgb[i] = mixColor(lit, rgb[i], transparency / 256f);
        }
      }
    }
  }

  private static boolean ownsEdge(float[] start, float[] end, float det) {
    float dy = end[1] - start[1], dx = end[0] - start[0];
    return det > 0 ? dy > 0 || dy == 0 && dx < 0 : dy < 0 || dy == 0 && dx > 0;
  }

  private static int mixColor(int a, int b, float t) {
    return ReplayGround.rgb(mix(a >> 16 & 255, b >> 16 & 255, t), mix(a >> 8 & 255, b >> 8 & 255, t),
        mix(a & 255, b & 255, t));
  }

  private int sample(ReplayMesh.Texture texture, float[][] uv, float a, float b, float c, float depth) {
    return texture.sample((a * uv[0][0] + b * uv[1][0] + c * uv[2][0]) / depth,
        (a * uv[0][1] + b * uv[1][1] + c * uv[2][1]) / depth, textureTime);
  }

  private int shade(int rgb) {
    return palette[rgb >> 16 & 255] << 16 | palette[rgb >> 8 & 255] << 8 | palette[rgb & 255];
  }

  private static float light(int a, int b, int c, int shift, float u, float v, float w) {
    return (a >> shift & 255) * u + (b >> shift & 255) * v + (c >> shift & 255) * w;
  }

  void contactShadow(ReplayGround ground, float x, float y) {
    if (translucentPass) return;
    float[] center = groundPoint(ground, x + .12f, y + .10f);
    float[] px = groundPoint(ground, x + .60f, y + .10f), py = groundPoint(ground, x + .12f, y + .48f);
    if (center[2] <= 0 || px[2] <= 0 || py[2] <= 0) return;
    float ax = px[0] - center[0], ay = px[1] - center[1], bx = py[0] - center[0], by = py[1] - center[1];
    float det = ax * by - ay * bx;
    if (Math.abs(det) < .5f) return;
    float rx = (float) Math.hypot(ax, bx), ry = (float) Math.hypot(ay, by);
    int x0 = Math.max(0, (int) Math.floor(center[0] - rx)), x1 = Math.min(WIDTH, (int) Math.ceil(center[0] + rx));
    int y0 = Math.max(0, (int) Math.floor(center[1] - ry)), y1 = Math.min(HEIGHT, (int) Math.ceil(center[1] + ry));
    for (int j = y0; j < y1; j++) {
      for (int i = x0; i < x1; i++) {
        int offset = j * WIDTH + i;
        float dx = i + .5f - center[0], dy = j + .5f - center[1];
        float u = (by * dx - bx * dy) / det, v = (ax * dy - ay * dx) / det;
        float falloff = 1 - u * u - v * v;
        if (depth[offset] > 0 && falloff > 0) rgb[offset] = darken(rgb[offset], 1 - .39f * falloff * falloff);
      }
    }
  }

  private float[] groundPoint(ReplayGround ground, float x, float y) {
    return project(x * 128, y * 128, ground.height(x, y));
  }

  private static int darken(int rgb, float light) {
    return ReplayGround.rgb((rgb >> 16 & 255) * light, (rgb >> 8 & 255) * light, (rgb & 255) * light);
  }

  void dot(float[] point, int radius, int color) {
    if (translucentPass) return;
    if (point[2] <= 0) return;
    for (int y = -radius; y <= radius; y++) {
      for (int x = -radius; x <= radius; x++) {
        if (x * x + y * y > radius * radius) continue;
        int px = (int) point[0] + x, py = (int) point[1] + y;
        if (px < 0 || py < 0 || px >= WIDTH || py >= HEIGHT) continue;
        put(px, py, color, 255);
        if (targets.current != 0) targets.pixels[py * WIDTH + px] = targets.current;
      }
    }
  }

  void put(int x, int y, int color, int alpha) {
    if (x < 0 || y < 0 || x >= WIDTH || y >= HEIGHT) return;
    int i = y * WIDTH + x;
    if (alpha >= 255) {
      rgb[i] = color;
    } else {
      int old = rgb[i], value = 0;
      for (int shift = 0; shift <= 16; shift += 8)
        value |= (((old >> shift & 255) * (255 - alpha) + (color >> shift & 255) * alpha + 127) / 255) << shift;
      rgb[i] = value;
    }
  }
}
