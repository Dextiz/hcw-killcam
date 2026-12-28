package se.sandr.killcam;

import java.awt.Rectangle;
import java.util.Arrays;
import java.util.Map;
import se.sandr.killcam.ReplayDecoration.Sprite;
import se.sandr.killcam.ReplayScale.Grid;
import se.sandr.killcam.ReplaySprites.Style;

final class ReplayHits {
  private final Draw[] pending = new Draw[4 * (ReplayCrowd.ACTOR_LIMIT + 2)];
  private final Draw[] groups = new Draw[ReplayCrowd.ACTOR_LIMIT + 2];
  private final ReplayDecoration.Placement placed =
      new ReplayDecoration.Placement(pending.length + ReplayCrowd.PLAYER_LIMIT + 2);
  private final Stamp[] cache = new Stamp[48];
  private final Grid compositor = new Grid();
  private int count, replace;

  private static final class Draw {
    Stamp stamp;
    Draw next;
    Rectangle bounds;
    float x, y, dx, dy;
    int opacity, target;
  }

  void clear() {
    placed.clear();
    while (count > 0) pending[--count].stamp = null;
  }

  boolean empty() {
    return count == 0;
  }

  boolean add(
      Map<Integer, Sprite> sprites,
      Style style,
      float x,
      float y,
      int amount,
      int elapsed,
      int slot,
      int target) {
    float cycle = elapsed / 20f;
    if (elapsed < 0 || cycle >= style.cycles || count == pending.length) return false;
    Stamp stamp = stamp(sprites, style, amount);
    if (stamp == null) return false;
    Draw draw = pending[count];
    if (draw == null) pending[count] = draw = new Draw();
    float progress = cycle / style.cycles;
    draw.stamp = stamp;
    draw.target = target;
    draw.x = x;
    draw.y = y;
    draw.dx = (slot == 2 ? -15 : slot == 3 ? 15 : 0) + style.dx * progress;
    draw.dy = (slot == 0 ? 0 : slot == 1 ? -20 : -10) - style.dy * progress;
    draw.opacity =
        style.fade >= 0 && cycle > style.fade
            ? (int) (255 * (style.cycles - cycle) / Math.max(1, style.cycles - style.fade))
            : 255;
    count++;
    return true;
  }

  void finish(ReplayRaster raster) {
    if (raster.resolution != null || count == 0) return;
    paint(raster, raster.rgb, raster.width, raster.width, raster.height);
    clear();
  }

  void paint(ReplayRaster raster, int[] pixels, int stride, int w, int h) {
    if (count == 0 || w < 1 || h < 1) return;
    double sx = w * (double) raster.spriteScale() / raster.width;
    double sy = h * (double) raster.spriteScale() / raster.height;
    double scale = Math.max(.75, Math.min(4, sx));
    int integer = (int) Math.round(scale);
    if (Math.abs(scale - integer) <= .125 * integer) scale = integer;
    placed.clear();
    placed.reserve(raster, w, h);
    Arrays.fill(groups, null);
    for (int i = count - 1; i >= 0; i--) {
      Draw d = pending[i];
      d.next = groups[d.target];
      groups[d.target] = d;
    }
    for (int i = 0; i < count; i++) {
      Draw head = pending[i];
      if (head != groups[head.target]) continue;
      int first = placed.size();
      if (!layout(head, w, h, sx, sy, scale)) {
        placed.resetTo(first);
        layout(head, w, h, sx, sy, scale * .7);
      }
    }
    for (int i = 0; i < count; i++) {
      Draw d = pending[i];
      Rectangle b = d.bounds;
      if (b == null) continue;
      Stamp s = d.stamp;
      compositor.blit(s.pixels, s.width, s.height, pixels, stride, b.x, b.y,
          b.width, b.height, w, h, true, d.opacity, 0xffffff);
    }
  }

  private boolean layout(Draw head, int w, int h, double sx, double sy, double scale) {
    int first = placed.size();
    for (Draw d = head; d != null; d = d.next) {
      Stamp s = d.stamp;
      int width = Math.max(1, (int) Math.round(s.width * scale));
      int height = Math.max(1, (int) Math.round(s.height * scale));
      int left = (int) Math.round(d.x * sx + (d.dx - s.center) * scale);
      int top = (int) Math.round(d.y * sy + (d.dy - s.anchor) * scale);
      d.bounds = left >= w || top >= h || placed.outside(left, top, width, height) || d.opacity <= 0
          ? null : placed.add(d.target, left, top, width, height);
    }
    return placed.settle(first, w, h, false);
  }

  private Stamp stamp(Map<Integer, Sprite> sprites, Style style, int amount) {
    for (Stamp s : cache) {
      if (s == null) break;
      if (s.style == style && s.amount == amount) return s;
    }
    Stamp s = Stamp.create(sprites, style, amount);
    if (s != null) {
      cache[replace] = s;
      replace = (replace + 1) % cache.length;
    }
    return s;
  }

  private static final class Stamp {
    final Style style;
    final int amount, width, height, center, anchor;
    final int[] pixels;

    private Stamp(Style style, int amount, int width, int height, int center, int anchor) {
      this.style = style;
      this.amount = amount;
      this.width = width;
      this.height = height;
      this.center = center;
      this.anchor = anchor;
      pixels = new int[width * height];
    }

    private static int width(Sprite s) {
      return s == null ? 0 : s.width;
    }

    static Stamp create(Map<Integer, Sprite> sprites, Style style, int amount) {
      String label = style.format.replace("%1", Integer.toString(amount));
      if (label.length() > 64) return null;
      Sprite[] glyphs = new Sprite[label.length()];
      int text = 0, right = 0, bottom = 0, top = 0;
      int base = 15 + style.baseline - style.ascent;
      for (int i = 0; i < label.length(); i++) {
        int c = label.charAt(i);
        Sprite g = glyphs[i] = c <= 255 ? sprites.get(0x40000000 | style.font << 8 | c) : null;
        if (g == null) continue;
        right = Math.max(right, text + g.x + g.width + 1);
        top = Math.min(top, base + g.y);
        bottom = Math.max(bottom, base + g.y + g.height + 1);
        text += g.advance;
      }
      Sprite icon = sprites.get(style.sprites[0]), cap = sprites.get(style.sprites[1]);
      Sprite middle = sprites.get(style.sprites[2]), end = sprites.get(style.sprites[3]);
      int repeat =
          width(middle) == 0 ? 0 : cap == null && end == null ? 1 : text / middle.width + 1;
      int band = repeat == 0 ? text : width(middle) * repeat;
      int start = width(icon) + (icon == null ? 0 : 2);
      int total = start + width(cap) + band + width(end);
      int textX = start + width(cap) + (band - text) / 2;
      for (Sprite part : new Sprite[] {icon, cap, middle, end})
        if (part != null) {
          top = Math.min(top, part.y);
          bottom = Math.max(bottom, part.y + part.height);
        }
      int left = Math.min(0, textX);
      int w = Math.max(total, textX + right) - left, h = bottom - top;
      if (w <= 0 || h <= 0 || w > 512 || h > 256 || w * h > 8192) return null;
      Stamp s = new Stamp(style, amount, w, h, total / 2 - left, 12 - top);
      s.blit(icon, -left, -top, -1);
      s.blit(cap, start - left, -top, -1);
      int x = start + width(cap) - left;
      for (int i = 0; i < repeat; i++) s.blit(middle, x + i * middle.width, -top, -1);
      s.blit(end, x + band, -top, -1);
      for (int offset = 1; offset >= 0; offset--) {
        x = textX - left + offset;
        for (Sprite g : glyphs)
          if (g != null) {
            s.blit(g, x + g.x, base - top + offset, offset == 1 ? 0 : style.color);
            x += g.advance;
          }
      }
      return s;
    }

    private void blit(Sprite sprite, int x, int y, int tint) {
      if (sprite == null) return;
      y += sprite.y;
      for (int j = 0; j < sprite.height; j++)
        for (int i = 0; i < sprite.width; i++) {
          int pixel = sprite.pixels[j * sprite.width + i];
          if (pixel == 0 || x + i < 0 || x + i >= width || y + j < 0 || y + j >= height) continue;
          int idx = (y + j) * width + x + i;
          int rgb = (tint < 0 ? pixel : tint) & 0xffffff;
          int alpha = pixel >>> 24;
          if (alpha == 0 || alpha == 255) pixels[idx] = 0xff000000 | rgb;
          else {
            int old = pixels[idx];
            int combined = alpha + ((old >>> 24) * (255 - alpha) + 127) / 255;
            int fg = Grid.mix(0, 0xff000000 | rgb, alpha + (alpha >>> 7));
            pixels[idx] = (combined << 24) | (Grid.over(old, fg) & 0xffffff);
          }
        }
    }
  }
}
