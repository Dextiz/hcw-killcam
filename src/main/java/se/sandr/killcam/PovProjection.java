package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.ReplayRaster.*;

final class PovProjection {
  static final int FIXED_WIDTH = 765, FIXED_HEIGHT = 503, EXPANDED_HEIGHT = 476, MAX_PIXELS = 1280 * 1024;

  static boolean resizable(int[] cam) {
    return cam.length == 12
        && !fixed(cam)
        && cam[10] >= 320
        && cam[11] >= 240
        && cam[10] <= 16384
        && cam[11] <= 16384
        && cam[6] >= 0
        && cam[7] >= 0
        && cam[8] > 0
        && cam[9] > 0
        && cam[6] + cam[8] <= cam[10]
        && cam[7] + cam[9] <= cam[11];
  }

  static int capacity(PovTrack track) {
    int capacity = WIDTH * HEIGHT;
    if (track != null)
      for (Row row : track.rows(CAM)) {
        int[] c = row.v;
        if (resizable(c)) capacity = max(capacity, min(MAX_PIXELS, c[10] * c[11]));
        else if (expanded(c)) capacity = max(capacity, ReplayResolution.EXPANDED_DETAIL);
      }
    return capacity;
  }

  static boolean fixed(int[] cam) {
    return cam.length == 12 && fixed(cam[6], cam[7], cam[8], cam[9], cam[10], cam[11]);
  }

  static boolean fixed(int x, int y, int w, int h, int cw, int ch) {
    return cw == FIXED_WIDTH && ch == FIXED_HEIGHT && x == 4 && y == 4 && w == 512
        && (h == 334 || h == EXPANDED_HEIGHT);
  }

  static boolean expanded(int[] cam) { return fixed(cam) && cam[9] == EXPANDED_HEIGHT; }

  static final class Fit {
    final float scale;
    private final int[] camera;
    private int[] next;
    private float fraction;

    Fit(int[] camera, int width, int height) {
      this.camera = next = camera;
      boolean nativeSize = fixed(camera);
      scale = nativeSize ? 1 : min(width / (float) camera[10], height / (float) camera[11]);
    }

    private float value(int slot) { return mix(camera[slot], next[slot], fraction); }

    private float angle(int slot) { return wrap(camera[slot], next[slot], fraction) / 8f; }
  }

  private static Fit sample(ReplayClip clip, int time, int width, int height) {
    PovTrack tape = clip.pov;
    int index = tape == null ? -1 : tape.index(CAM, time);
    if (index < 0) return null;
    Row row = tape.rows(CAM).get(index);
    int[] a = row.v;
    if (a.length != 12) return null;
    var fit = new Fit(a, width, height);
    if (++index < tape.total(CAM)) {
      Row next = tape.rows(CAM).get(index);
      int[] b = next.v;
      int span = next.t - row.t;
      if (span > 0 && span <= 85 && b.length == 12 && clip.sceneAt(row.t) == clip.sceneAt(next.t)
          && a[8] == b[8] && a[9] == b[9]
          && abs(a[0] - b[0]) < 4096
          && abs(a[1] - b[1]) < 4096
          && abs(a[2] - b[2]) < 4096) {
        fit.next = b;
        fit.fraction = (time - row.t) / (float) span;
      }
    }
    return fit;
  }

  static float wrap(int a, int b, float t) { return a + (((b - a + 8192) & 16383) - 8192) * t; }

  static boolean apply(
      ReplayClip clip, ReplayRaster raster, int time, float x, float y, float ground) {
    Fit fit = sample(clip, time, raster.width, raster.height);
    if (fit == null) return false;
    int[] a = fit.camera;
    raster.size(a[8], a[9], a[10], resizable(a));
    raster.reset(
        x + fit.value(0) / 512f,
        y + fit.value(1) / 512f,
        ground + fit.value(2) * .25f,
        fit.angle(3),
        fit.angle(4),
        0f);
    raster.focal = raster.width * fit.value(5) / a[8];
    return true;
  }

  static ReplayPlayback.Camera manual(ReplayClip clip, int time) {
    return manual(sample(clip, time, WIDTH, HEIGHT));
  }

  private static ReplayPlayback.Camera manual(Fit fit) {
    if (fit == null) return null;
    float yaw = fit.angle(3), pitch = fit.angle(4);
    yaw -= 2048 * (float) floor(yaw / 2048);
    float az = yaw * ANGLE, elev = pitch * ANGLE;
    float ahead = (float) (fit.value(0) * sin(az) - fit.value(1) * cos(az)) * .25f;
    float depth = (float) (ahead * cos(elev) + (fit.value(2) * .25f - 95) * sin(elev));
    return new ReplayPlayback.Camera(
        yaw, pitch, clamp(depth * FOCAL / (fit.scale * fit.value(5)), 360, 5400));
  }
}
