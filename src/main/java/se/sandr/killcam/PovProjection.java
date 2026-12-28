package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.ReplayMotion.*;

final class PovProjection {
  static final int FIXED_WIDTH = 765, FIXED_HEIGHT = 503;
  static final int EXPANDED_HEIGHT = 476;
  static final int MAX_PIXELS = 1280 * 1024;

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
    int capacity = ReplayRaster.WIDTH * ReplayRaster.HEIGHT;
    if (track != null)
      for (Row row : track.rows(CAM)) {
        int[] c = row.v;
        if (resizable(c)) capacity = Math.max(capacity, Math.min(MAX_PIXELS, c[10] * c[11]));
        else if (expanded(c)) capacity = Math.max(capacity, ReplayResolution.EXPANDED_DETAIL);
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

  static boolean expanded(int[] cam) {
    return fixed(cam) && cam[9] == EXPANDED_HEIGHT;
  }

  static int fixedBottom(int[] cam) {
    return expanded(cam) ? ReplayResolution.EXPANDED_H : ReplayResolution.FIXED_H;
  }

  static final class Fit {
    final float scale, x, y;

    Fit(int[] camera, int width, int height) {
      if (fixed(camera)) {
        scale = 1;
        x = 0;
        y = 0;
        return;
      }
      scale = Math.min(width / (float) camera[10], height / (float) camera[11]);
      x = (width - camera[10] * scale) * .5f;
      y = (height - camera[11] * scale) * .5f;
    }
  }

  private static float interp(int[] a, int[] b, int slot, float t) {
    return mix(a[slot], b[slot], t);
  }

  static float wrap(int a, int b, float t) {
    return a + (((b - a + 8192) & 16383) - 8192) * t;
  }

  static boolean apply(
      ReplayClip clip, ReplayRaster raster, int time, float x, float y, float ground) {
    PovTrack tape = clip.pov;
    if (tape == null) return false;
    int index = tape.index(CAM, time);
    if (index < 0) return false;
    Row row = tape.rows(CAM).get(index);
    int[] a = row.v;
    if (a.length != 12) return false;
    Row next = following(clip, tape, index, row);
    int[] b = next.v;
    float f = fraction(row, next, time);
    Fit fit = new Fit(a, raster.width, raster.height);
    raster.reset(
        x + interp(a, b, 0, f) / 512f,
        y + interp(a, b, 1, f) / 512f,
        ground + interp(a, b, 2, f) * .25f,
        wrap(a[3], b[3], f) / 8f,
        wrap(a[4], b[4], f) / 8f,
        0f);
    float scale = fit.scale * raster.fixedScale();
    if (resizable(a) && (a[6] != 0 || a[7] != 0 || a[8] != a[10] || a[9] != a[11])) {
      float grid = raster.spriteScale();
      raster.overheads.viewport((fit.x + scale * a[6]) / grid, (fit.y + scale * a[7]) / grid,
          (fit.x + scale * (a[6] + a[8])) / grid, (fit.y + scale * (a[7] + a[9])) / grid);
    }
    raster.povFocal = scale * interp(a, b, 5, f);
    raster.povCenterX = fit.x + scale * (a[6] + a[8] * .5f);
    raster.povCenterY = fit.y + scale * (a[7] + a[9] * .5f);
    return true;
  }

  private static Row following(ReplayClip clip, PovTrack tape, int index, Row row) {
    if (index + 1 >= tape.total(CAM)) return row;
    Row next = tape.rows(CAM).get(index + 1);
    int[] a = row.v;
    return next.t - row.t > 0 && next.t - row.t <= 85
        && next.v.length == 12 && clip.sceneAt(row.t) == clip.sceneAt(next.t)
        && a[8] == next.v[8] && a[9] == next.v[9]
        && Math.abs(a[0] - next.v[0]) < 4096
        && Math.abs(a[1] - next.v[1]) < 4096
        && Math.abs(a[2] - next.v[2]) < 4096 ? next : row;
  }

  private static float fraction(Row row, Row next, int time) {
    return next == row ? 0 : (time - row.t) / (float) (next.t - row.t);
  }

  static ReplayPlayback.Camera manual(ReplayClip clip, int time) {
    PovTrack tape = clip.pov;
    if (tape == null) return null;
    int index = tape.index(CAM, time);
    if (index < 0) return null;
    Row row = tape.rows(CAM).get(index);
    if (row.v.length != 12) return null;
    Row next = following(clip, tape, index, row);
    return manual(row.v, next.v, fraction(row, next, time));
  }

  static ReplayPlayback.Camera manual(int[] a) {
    return manual(a, a, 0);
  }

  private static ReplayPlayback.Camera manual(int[] a, int[] b, float t) {
    float yaw = wrap(a[3], b[3], t) / 8f, pitch = wrap(a[4], b[4], t) / 8f;
    yaw -= 2048 * (float) Math.floor(yaw / 2048);
    float az = yaw * ANGLE, elev = pitch * ANGLE;
    float ahead = (float) (interp(a, b, 0, t) * Math.sin(az) - interp(a, b, 1, t) * Math.cos(az)) * .25f;
    float depth = (float) (ahead * Math.cos(elev) + (interp(a, b, 2, t) * .25f - 95) * Math.sin(elev));
    Fit fit = new Fit(a, ReplayRaster.WIDTH, ReplayRaster.HEIGHT);
    return new ReplayPlayback.Camera(
        yaw, pitch, clamp(depth * ReplayRaster.FOCAL / (fit.scale * interp(a, b, 5, t)), 360, 5400));
  }
}
