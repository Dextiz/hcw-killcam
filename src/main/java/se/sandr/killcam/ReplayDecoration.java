package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ReplayDecoration {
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
        raster.put(x + i % width, y + i / width, tint < 0 ? pixel & 0xffffff : tint,
            alpha == 0 ? opacity : alpha * opacity / 255);
      }
    }
  }

  static void overheads(ReplayRaster raster, Map<Integer, Sprite> sprites, float[] pos, float h,
      int[][] icons, int hp, int max) {
    if ((icons == null || icons.length == 0) && (hp < 0 || max <= 0)) return;
    float[] p = raster.project(pos[0] * 128, pos[1] * 128, h + 15);
    if (p[2] <= 0) return;
    int center = (int) p[0], top = (int) p[1];
    if (hp >= 0 && max > 0) {
      int fill = Math.max(hp > 0 ? 1 : 0, Math.min(hp, max) * 30 / max);
      top -= 5;
      for (int y = top; y < top + 5; y++) {
        for (int x = 0; x < 30; x++)
          raster.put(center - 15 + x, y, x < fill ? 0x00ff00 : 0xff0000, 255);
      }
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
      float x, float y, int amount, int elapsed) {
    float cycle = elapsed / 20f;
    if (cycle >= style.cycles) return false;
    List<Sprite> glyphs = new ArrayList<>();
    int text = 0;
    for (char c : style.format.replace("%1", Integer.toString(amount)).toCharArray()) {
      Sprite glyph = c <= 255 ? sprites.get(0x40000000 | style.font << 8 | c) : null;
      if (glyph == null) continue;
      glyphs.add(glyph);
      text += glyph.advance;
    }
    Sprite icon = sprites.get(style.sprites[0]), cap = sprites.get(style.sprites[1]);
    Sprite middle = sprites.get(style.sprites[2]), end = sprites.get(style.sprites[3]);
    int repeat = middle == null ? 0 : cap == null && end == null ? 1 : text / Math.max(1, middle.width) + 1;
    int band = repeat == 0 ? text : width(middle) * repeat;
    int gap = icon == null ? 0 : 2;
    int total = width(icon) + gap + width(cap) + band + width(end);
    float progress = cycle / style.cycles;
    int opacity = style.fade >= 0 && cycle > style.fade
        ? (int) (255 * (style.cycles - cycle) / Math.max(1, style.cycles - style.fade)) : 255;
    int start = (int) (x + style.dx * progress) - total / 2;
    int top = (int) (y - style.dy * progress) - 12;
    int offset = append(raster, icon, start, top, 1, opacity) + gap;
    offset = append(raster, cap, offset, top, 1, opacity);
    int textX = offset + (band - text) / 2;
    if (repeat != 0) offset = append(raster, middle, offset, top, repeat, opacity);
    else offset += band;
    append(raster, end, offset, top, 1, opacity);
    for (Sprite glyph : glyphs) {
      glyph.draw(raster, textX + glyph.x, top + 3 + style.baseline + glyph.y, style.color, opacity);
      textX += glyph.advance;
    }
    return total > 0;
  }

  private static int width(Sprite sprite) { return sprite == null ? 0 : sprite.width; }

  private static int append(ReplayRaster raster, Sprite sprite, int x, int y, int count, int opacity) {
    if (sprite == null) return x;
    for (int i = 0; i < count; i++) {
      sprite.draw(raster, x - sprite.x, y, -1, opacity);
      x += sprite.width;
    }
    return x;
  }
}
