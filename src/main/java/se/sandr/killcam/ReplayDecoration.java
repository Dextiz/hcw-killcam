package se.sandr.killcam;

import java.awt.Rectangle;
import java.util.Map;

final class ReplayDecoration {
  static final class Placement {
    private final Rectangle[] boxes;
    private final int[] actors;
    private int size, visibleLeft, visibleTop;
    private int visibleRight = Integer.MAX_VALUE, visibleBottom = Integer.MAX_VALUE;

    Placement(int limit) {
      boxes = new Rectangle[limit];
      actors = new int[limit];
    }

    void clear() {
      size = visibleLeft = visibleTop = 0;
      visibleRight = visibleBottom = Integer.MAX_VALUE;
    }

    void viewport(double left, double top, double right, double bottom) {
      visibleLeft = (int) Math.ceil(left);
      visibleTop = (int) Math.ceil(top);
      visibleRight = (int) Math.floor(right);
      visibleBottom = (int) Math.floor(bottom);
    }

    boolean outside(int x, int y, int w, int h) {
      return x >= visibleRight || y >= visibleBottom || x + w <= visibleLeft || y + h <= visibleTop;
    }

    int place(int actor, int x, int y, int w, int h, int height, boolean above) {
      if (size == boxes.length || y >= height || outside(x, y, w, h)) return y;
      Rectangle box = add(actor, x, y, w, h);
      settle(size - 1, 0, height, above);
      return box.y;
    }

    int size() { return size; }

    Rectangle add(int actor, int x, int y, int w, int h) {
      if (boxes[size] == null) boxes[size] = new Rectangle();
      Rectangle box = boxes[size];
      box.setBounds(x, y, w, h);
      actors[size++] = actor;
      return box;
    }

    void reserve(ReplayRaster raster, int width, int height) {
      Placement overheads = raster.overheads;
      double sx = width / (double) raster.width, sy = height / (double) raster.height;
      float grid = raster.spriteScale();
      if (overheads.visibleBottom != Integer.MAX_VALUE)
        viewport(overheads.visibleLeft * grid * sx, overheads.visibleTop * grid * sy,
            overheads.visibleRight * grid * sx, overheads.visibleBottom * grid * sy);
      for (int i = 0; i < overheads.size; i++) {
        Rectangle r = overheads.boxes[i];
        int x = (int) Math.floor(Math.round(r.x * grid) * sx);
        int y = (int) Math.floor(Math.round(r.y * grid) * sy);
        int endX = (int) Math.ceil(Math.round((r.x + r.width) * grid) * sx);
        int endY = (int) Math.ceil(Math.round((r.y + r.height) * grid) * sy);
        if (x < width && y < height && endX > 0 && endY > 0)
          add(-1, x, y, endX - x, endY - y);
      }
    }

    boolean settle(int first, int width, int height, boolean above) {
      height = Math.min(height, visibleBottom);
      width = Math.min(width, visibleRight);
      int delta = fit(first, height, above, false);
      if (delta == Integer.MIN_VALUE) delta = fit(first, height, !above, false);
      boolean sideways = delta == Integer.MIN_VALUE && width > 0;
      if (sideways) {
        int top = height, bottom = 0;
        for (int i = first; i < size; i++) {
          top = Math.min(top, boxes[i].y);
          bottom = Math.max(bottom, boxes[i].y + boxes[i].height);
        }
        if (bottom - top > height - visibleTop) return false;
        int offset = Math.max(visibleTop - top, Math.min(0, height - bottom));
        if (offset != 0) for (int i = first; i < size; i++) boxes[i].y += offset;
        delta = fit(first, width, false, true);
        if (delta == Integer.MIN_VALUE) delta = fit(first, width, true, true);
      }
      if (delta == Integer.MIN_VALUE) return false;
      if (delta != 0) for (int i = first; i < size; i++)
        boxes[i].translate(sideways ? delta : 0, sideways ? 0 : delta);
      return true;
    }

    void resetTo(int first) { size = first; }

    private int fit(int first, int limit, boolean before, boolean sideways) {
      int delta = 0;
      for (int pass = 0; pass <= Math.min(first * (size - first), 12); pass++) {
        int start = delta;
        for (int j = first; j < size; j++) {
          Rectangle a = boxes[j];
          for (int i = 0; i < first; i++) {
            if (actors[j] >= 0 && actors[i] == actors[j]) continue;
            Rectangle b = boxes[i];
            if (!b.intersects(a.x + (sideways ? delta : 0), a.y + (sideways ? 0 : delta),
                a.width, a.height)) continue;
            int edge = sideways ? b.x - a.x : b.y - a.y;
            delta = before ? edge - (sideways ? a.width : a.height) - 2
                : edge + (sideways ? b.width : b.height) + 2;
          }
        }
        if (delta != 0) for (int j = first; j < size; j++) {
          Rectangle a = boxes[j];
          int at = (sideways ? a.x : a.y) + delta;
          if (at < (sideways ? visibleLeft : visibleTop) || at + (sideways ? a.width : a.height) > limit)
            return Integer.MIN_VALUE;
        }
        if (start == delta) return delta;
      }
      return Integer.MIN_VALUE;
    }
  }

  static final class Sprite {
    final int width, height, x, y, advance;
    final int[] pixels;

    Sprite(int width, int height, int x, int y, int advance, int[] pixels) {
      this.width = width;
      this.height = height;
      this.x = x;
      this.y = y;
      this.advance = advance;
      this.pixels = pixels.clone();
    }

    void draw(ReplayRaster raster, int x, int y, int tint, int opacity) {
      for (int i = 0; i < pixels.length; i++) {
        int pixel = pixels[i];
        if (pixel == 0) continue;
        int alpha = pixel >>> 24;
        raster.spritePixel(x + i % width, y + i / width, tint < 0 ? pixel & 0xffffff : tint,
            alpha == 0 ? opacity : alpha * opacity / 255);
      }
    }
  }

  static void overheads(ReplayRaster raster, Map<Integer, Sprite> sprites, float[] pos, float h,
      int[][] icons, int hp, int max) {
    if ((icons == null || icons.length == 0) && (hp < 0 || max <= 0)) return;
    float[] p = raster.spritePoint(pos[0] * 128, pos[1] * 128, h + 15);
    if (p[2] <= 0) return;
    int center = (int) p[0], top = (int) p[1];
    int w = 30, height = hp >= 0 && max > 0 ? 5 : 0;
    if (icons != null) for (int[] key : icons) {
      Sprite icon = sprites.get(0x80000000 | key[0] << 8 | key[1]);
      if (icon == null || icon.width == 0) continue;
      w = Math.max(w, icon.width);
      height += icon.height + (height > 0 ? 2 : 0);
    }
    if (height == 0) return;
    top = raster.overheads.place(-1, center - w / 2, top - height, w, height,
        (int)(raster.height / raster.spriteScale()), true) + height;
    if (hp >= 0 && max > 0) {
      int fill = Math.max(hp > 0 ? 1 : 0, Math.min(hp, max) * 30 / max);
      top -= 5;
      raster.healthBar(center - 15, top, fill);
      top -= 2;
    }
    if (icons == null) return;
    for (int[] key : icons) {
      Sprite icon = sprites.get(0x80000000 | key[0] << 8 | key[1]);
      if (icon == null || icon.width == 0) continue;
      top -= icon.height;
      icon.draw(raster, center - icon.width / 2, top, -1, 255);
      top -= 2;
    }
  }

  static boolean hit(ReplayRaster raster, Map<Integer, Sprite> sprites, ReplaySprites.Style style,
      float x, float y, int amount, int elapsed, int slot) {
    boolean added = raster.hits.add(sprites, style, x, y, amount, elapsed, slot, 0);
    raster.hits.finish(raster);
    return added;
  }
}
