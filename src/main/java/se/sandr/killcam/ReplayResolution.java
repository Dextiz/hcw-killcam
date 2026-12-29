package se.sandr.killcam;

import static java.lang.Math.*;

final class ReplayResolution {
  static final int FIXED_W = 4 + 512, FIXED_H = 4 + 334, MAX_DETAIL = FIXED_W * FIXED_H * 4;
  static final int EXPANDED_H = 4 + PovProjection.EXPANDED_HEIGHT, EXPANDED_DETAIL = FIXED_W * EXPANDED_H * 4;
  private static final int[] BUDGETS = {
    ReplayRaster.WIDTH * ReplayRaster.HEIGHT, 456_000, MAX_DETAIL
  };
  private int level = 2, slow, fast, warmup = 10;
  private int width, lastWidth;
  private long lastRender;
  private boolean paused, lastPaused, matched;

  boolean update(int target, boolean paused, long now) {
    this.paused = paused;
    width = min(16384, max(0, target));
    return paused
        && width > 0
        && (width != lastWidth || !lastPaused)
        && (now < lastRender || now - lastRender >= 80);
  }

  void rendered(long now, long nanos) {
    lastWidth = width;
    lastRender = now;
    lastPaused = paused;
    if (paused || width == 0 || warmup > 0) {
      if (!paused && width != 0) warmup--;
      slow = fast = 0;
      return;
    }
    long budget = matched ? 30_000_000L : 24_000_000L;
    slow = level > 0 && nanos > budget ? slow + 1 : max(0, slow - 2);
    fast = level < BUDGETS.length - 1 && nanos < 14_000_000L ? fast + 1 : max(0, fast - 2);
    if (slow >= 7 || fast >= 40) {
      level += slow >= 7 ? -1 : 1;
      slow = fast = 0;
    }
  }

  int width(int w, int h, int logicalWidth, int capacity, boolean resizable) {
    int target = (int) round((double) width * w / logicalWidth);
    int requested = width == 0 ? w : target;
    int detail = paused ? 2 : level;
    int budget = min(capacity, detail == 2 && !resizable && h == PovProjection.EXPANDED_HEIGHT
        ? EXPANDED_DETAIL : BUDGETS[detail]);
    if (resizable) {
      int nativeWidth = min(w, (int) sqrt((double) capacity * w / h));
      if (requested < nativeWidth) {
        int extra = requested * detail / 8;
        requested = min(nativeWidth, max((nativeWidth + 1) / 2, requested + extra));
      }
      budget = detail == 0 ? min(capacity, MAX_DETAIL) : capacity;
    } else {
      requested = max(w, min(2 * w, requested));
    }
    if (detail == 2 && target >= w * 3 / 4)
      requested = max(requested, resizable || w == ReplayRaster.WIDTH ? w * 3 / 2 : 2 * w);
    int limit = (int) sqrt((double) budget * w / h), result = max(1, min(requested, limit));
    while (result > 1 && (long) result * max(1, round((double) result * h / w)) > budget)
      result--;
    matched = result == target;
    return result;
  }
}
