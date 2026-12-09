package se.sandr.killcam;

import java.util.Arrays;
import java.util.Map;
import static se.sandr.killcam.ReplayMotion.ANGLE;
import static se.sandr.killcam.ReplayMotion.mix;

/** Perspective projection and depth-tested rendering of local cache assets. */
final class ReplayRaster {
  static final int WIDTH = ReplayWindow.WIDTH, HEIGHT = ReplayWindow.HEIGHT;
  static final float FOCAL = 595 * 1.5f;
  private static final int[] SCENE_BRIGHTNESS = new int[256];
  static {
    for (int i = 0; i < SCENE_BRIGHTNESS.length; i++) {
      SCENE_BRIGHTNESS[i] = (int) Math.round(255 * Math.pow(i / 255.0, 0.84));
    }
  }
  final int[] rgb = new int[WIDTH * HEIGHT];
  private final float[] depth = new float[rgb.length];
  private final float[] a = new float[3], b = new float[3], c = new float[3];
  private float[][] projected = new float[0][];
  private float focusX, focusY, height, sy, cy, sp, cp, distance;

  void reset(float x, float y, float height, float yaw, float pitch, float distance) {
    Arrays.fill(rgb, 0x242b2a);
    Arrays.fill(depth, 0);
    focusX = x * 128;
    focusY = y * 128;
    this.height = height;
    sy = (float) Math.sin(yaw * ANGLE);
    cy = (float) Math.cos(yaw * ANGLE);
    sp = (float) Math.sin(pitch * ANGLE);
    cp = (float) Math.cos(pitch * ANGLE);
    this.distance = distance;
  }

  void brightenScene() {
    for (int i = 0; i < rgb.length; i++) {
      int pixel = rgb[i];
      rgb[i] = SCENE_BRIGHTNESS[pixel >> 16 & 255] << 16
          | SCENE_BRIGHTNESS[pixel >> 8 & 255] << 8 | SCENE_BRIGHTNESS[pixel & 255];
    }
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
    out[0] = WIDTH * .5f + right * FOCAL / z;
    out[1] = HEIGHT * .5f - (away * sp + up * cp) * FOCAL / z;
    out[2] = z > 48 ? 1 / z : 0;
  }

  void ground(ReplayGround ground, Map<Integer, ReplayMesh.Texture> textures) {
    for (ReplayGround.Triangle tile : ground.triangles) {
      float[][] p = tile.points;
      project(p[0][0], p[0][1], p[0][2], a);
      project(p[1][0], p[1][1], p[1][2], b);
      project(p[2][0], p[2][1], p[2][2], c);
      ReplayMesh.Texture texture = tile.texture < 0 ? null : textures.get(tile.texture);
      triangle(a, b, c, texture == null ? tile.color : tile.light, texture, tile.uv);
    }
  }

  void mesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, ReplayMesh.Texture> textures,
      float x, float y, float h, float yaw, float tilt) {
    project(x * 128, y * 128, h, a);
    float radius = tween == null ? mesh.radius : Math.max(mesh.radius, tween.radius);
    float margin = 2 * radius * FOCAL * a[2];
    if (a[2] > 0 && (a[0] < -margin || a[0] > WIDTH + margin || a[1] < -margin || a[1] > HEIGHT + margin))
      return;
    float sin = (float) Math.sin(yaw * ANGLE), cos = (float) Math.cos(yaw * ANGLE);
    float st = (float) Math.sin(tilt), ct = (float) Math.cos(tilt);
    if (projected.length < mesh.vertices.length) projected = new float[mesh.vertices.length][3];
    for (int i = 0; i < mesh.vertices.length; i++) {
      float[] p = mesh.vertices[i];
      float vx = p[0], vy = p[1], vz = p[2];
      if (tween != null) {
        float[] q = tween.vertices[i];
        vx = mix(vx, q[0], blend);
        vy = mix(vy, q[1], blend);
        vz = mix(vz, q[2], blend);
      }
      float forward = vz * ct + vy * st;
      project(x * 128 + vx * cos + forward * sin, y * 128 + forward * cos - vx * sin,
          h + vz * st - vy * ct, projected[i]);
    }
    for (ReplayMesh.Face face : mesh.faces) {
      ReplayMesh.Texture texture = face.material < 0 ? null : textures.get(face.material);
      triangle(projected[face.a], projected[face.b], projected[face.c], face.colors, texture, face.uv);
    }
  }

  private void triangle(float[] a, float[] b, float[] c, int[] colors, ReplayMesh.Texture texture, float[][] uv) {
    if (a[2] == 0 || b[2] == 0 || c[2] == 0) return;
    float det = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
    if (Math.abs(det) < .01f) return;
    int minX = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
    int maxX = Math.min(WIDTH, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
    int minY = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
    int maxY = Math.min(HEIGHT, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
    if (minX >= maxX || minY >= maxY) return;
    float du = (b[1] - c[1]) / det, dv = (c[1] - a[1]) / det;
    float duY = (c[0] - b[0]) / det, dvY = (a[0] - c[0]) / det;
    float xx = minX + .5f - c[0];
    int ca = colors[0], cb = colors[1], cc = colors[2];
    boolean flat = ca == cb && cb == cc;
    for (int y = minY; y < maxY; y++) {
      float yy = y + .5f - c[1];
      float u = xx * du + yy * duY, v = xx * dv + yy * dvY;
      for (int x = minX, i = y * WIDTH + x; x < maxX; x++, i++, u += du, v += dv) {
        float w = 1 - u - v;
        if (u < -.0001f || v < -.0001f || w < -.0001f) continue;
        float ua = a[2] * u, vb = b[2] * v, wc = c[2] * w, z = ua + vb + wc;
        if (z <= depth[i]) continue;
        int color;
        if (texture != null) {
          int pixel = texture.sample((ua * uv[0][0] + vb * uv[1][0] + wc * uv[2][0]) / z,
              (ua * uv[0][1] + vb * uv[1][1] + wc * uv[2][1]) / z);
          if (pixel == 0) continue;
          color = darken(pixel, light(ca, cb, cc, 0, u, v, w) / 128);
        } else if (flat) {
          color = ca;
        } else {
          color = ReplayGround.rgb(light(ca, cb, cc, 16, u, v, w), light(ca, cb, cc, 8, u, v, w),
              light(ca, cb, cc, 0, u, v, w));
        }
        depth[i] = z;
        rgb[i] = color;
      }
    }
  }

  private static float light(int a, int b, int c, int shift, float u, float v, float w) {
    return (a >> shift & 255) * u + (b >> shift & 255) * v + (c >> shift & 255) * w;
  }

  void contactShadow(ReplayGround ground, float x, float y) {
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
    if (point[2] <= 0) return;
    for (int y = -radius; y <= radius; y++) {
      for (int x = -radius; x <= radius; x++) {
        if (x * x + y * y <= radius * radius) put((int) point[0] + x, (int) point[1] + y, color, 255);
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
