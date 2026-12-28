package se.sandr.killcam;

final class ReplayResolution {
  static final int FIXED_W = 4 + 512, FIXED_H = 4 + 334;
  static final int MAX_DETAIL = FIXED_W * FIXED_H * 4;
  static final int EXPANDED_H = 4 + PovProjection.EXPANDED_HEIGHT;
  static final int EXPANDED_DETAIL = FIXED_W * EXPANDED_H * 4;
  private static final int[] BUDGETS = {
    ReplayRaster.WIDTH * ReplayRaster.HEIGHT, 456_000, MAX_DETAIL
  };
  private int level = 2, slow, fast, warmup = 10;
  private int width, lastWidth;
  private long lastRender;
  private boolean paused, lastPaused, matched;

  boolean update(int target, boolean paused, long now) {
    this.paused = paused;
    width = Math.min(16384, Math.max(0, target));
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
    slow = level > 0 && nanos > budget ? slow + 1 : Math.max(0, slow - 2);
    fast = level < BUDGETS.length - 1 && nanos < 14_000_000L ? fast + 1 : Math.max(0, fast - 2);
    if (slow >= 7 && level > 0) {
      level--;
      slow = fast = 0;
    } else if (fast >= 40 && level < BUDGETS.length - 1) {
      level++;
      slow = fast = 0;
    }
  }

  int width(int w, int h, int logicalWidth, int capacity, boolean resizable) {
    int requested = width == 0 ? w : (int) Math.round((double) width * w / logicalWidth);
    int detail = paused ? 2 : level;
    int budget = Math.min(capacity, detail == 2 && w == FIXED_W && h == EXPANDED_H
        ? EXPANDED_DETAIL : BUDGETS[detail]);
    if (resizable) {
      int nativeWidth = Math.min(w, (int) Math.sqrt((double) capacity * w / h));
      if (requested < nativeWidth) {
        int extra = requested * (paused ? 2 : level) / 8;
        requested = Math.min(nativeWidth, Math.max((nativeWidth + 1) / 2, requested + extra));
      }
      budget = capacity;
    } else {
      requested = Math.max(w, Math.min(2 * w, requested));
    }
    int limit = (int) Math.sqrt((double) budget * w / h);
    int result = Math.max(1, Math.min(requested, limit));
    while (result > 1 && (long) result * Math.max(1, Math.round((double) result * h / w)) > budget)
      result--;
    matched = result == Math.round((double) width * w / logicalWidth);
    return result;
  }
}
