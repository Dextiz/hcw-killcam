package se.sandr.killcam;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.awt.image.DirectColorModel;
import java.awt.image.Raster;
import java.util.Arrays;

final class ReplayScale {
  static final int MAX_PIXELS = 1920 * 1080;
  private final Grid world = new Grid(), ui = new Grid();
  private BufferedImage chrome;
  private PovMinimap.FixedClips fixedClips;
  private int[] hudPixels, reduced;
  private static final int[] RGB_MASKS = {0xff0000, 0xff00, 0xff};
  private static final DirectColorModel RGB = new DirectColorModel(24, RGB_MASKS[0], RGB_MASKS[1], RGB_MASKS[2]);
  private static final int[] MASKS = {0xff0000, 0xff00, 0xff, 0xff000000};
  private static final DirectColorModel ARGB_PRE =
      new DirectColorModel(
          ColorSpace.getInstance(ColorSpace.CS_sRGB),
          32,
          MASKS[0],
          MASKS[1],
          MASKS[2],
          MASKS[3],
          true,
          DataBuffer.TYPE_INT);

  static int capacity(int pixels) {
    int limit = pixels <= MAX_PIXELS / 2 ? MAX_PIXELS / 2 : MAX_PIXELS;
    return Math.min(limit, ((pixels + 8 + 65535) & ~65535) - 8);
  }

  static int fixedWidth(int w) {
    return (int) Math.round(w * (double) ReplayResolution.FIXED_W / PovProjection.FIXED_WIDTH);
  }

  static int fixedHeight(int h, int bottom) {
    return (int) Math.round(h * (double) bottom / PovProjection.FIXED_HEIGHT);
  }

  void compose(
      ReplayRaster r, BufferedImage image, int[] pixels, PovHud hud, PovLayout layout, int time) {
    int w = image.getWidth(), h = image.getHeight();
    if (layout != null
        && w < layout.width()
        && r.width == layout.width()
        && r.height == layout.height()
        && r.hits.empty()) {
      ensureChrome(r.width, r.height);
      for (int i = 0; i < r.width * r.height; i++) hudPixels[i] = 0xff000000 | r.rgb[i];
      paint(hud, chrome, layout, r.targets, time, false);
      resize(world, hudPixels, r.width, r.height, pixels, w, w, h);
      return;
    }
    int viewW = w, viewH = h;
    if (r.fixedWorld) {
      viewW = fixedWidth(w);
      viewH = fixedHeight(h, r.targets.fixedBottom);
      Arrays.fill(pixels, 0, w * h, 0);
    }
    resize(world, r.rgb, r.width, r.height, pixels, w, viewW, viewH);
    r.hits.paint(r, pixels, w, viewW, viewH);
    if (hud == null) return;
    int cw = layout == null ? PovProjection.FIXED_WIDTH : layout.width();
    int ch = layout == null ? PovProjection.FIXED_HEIGHT : layout.height();
    if (layout != null && ((w == cw && h == ch) || (long) cw * ch > PovProjection.MAX_PIXELS)) {
      paint(hud, image, layout, r.targets, time, false);
      return;
    }
    ensureChrome(cw, ch);
    if (layout == null) {
      if (fixedClips == null) fixedClips = new PovMinimap.FixedClips(chrome);
      hud.composeFixed(chrome, null, r.targets, time, fixedClips);
    } else paint(hud, chrome, layout, r.targets, time, true);
    resize(ui, hudPixels, cw, ch, pixels, w, w, h);
  }

  void releaseClips() {
    if (fixedClips == null) return;
    fixedClips.close();
    fixedClips = null;
  }

  private void ensureChrome(int cw, int ch) {
    if (chrome == null || chrome.getWidth() != cw || chrome.getHeight() != ch) {
      releaseClips();
      if (hudPixels == null || hudPixels.length < cw * ch)
        hudPixels = new int[Math.min(capacity(cw * ch), PovProjection.MAX_PIXELS)];
      chrome = packedImage(hudPixels, cw, ch, true);
    }
  }

  static BufferedImage packedImage(int[] pixels, int w, int h, boolean alpha) {
    var buffer = Raster.createPackedRaster(new DataBufferInt(pixels, pixels.length), w, h, w,
        alpha ? MASKS : RGB_MASKS, null);
    return new BufferedImage(alpha ? ARGB_PRE : RGB, buffer, alpha, null);
  }

  private void resize(Grid grid, int[] src, int sw, int sh, int[] dst, int stride, int dw, int dh) {
    if (dw < 1 || dh < 1) return;
    while (sw > 2 * dw && sh > 2 * dh) {
      int nextW = (sw + 1) / 2, nextH = (sh + 1) / 2;
      if (reduced == null || reduced.length < nextW * nextH)
        reduced = new int[capacity(nextW * nextH)];
      for (int row = 0; row < nextH; row++) {
        int top = 2 * row * sw, bottom = Math.min(2 * row + 1, sh - 1) * sw;
        for (int col = 0; col < nextW; col++) {
          int l = 2 * col, r = Math.min(l + 1, sw - 1);
          int a = Grid.mix(src[top + l], src[top + r], 128);
          int b = Grid.mix(src[bottom + l], src[bottom + r], 128);
          reduced[row * nextW + col] = Grid.mix(a, b, 128);
        }
      }
      src = reduced;
      sw = nextW;
      sh = nextH;
    }
    grid.draw(src, sw, sh, dst, stride, dw, dh, grid == ui);
  }

  private static void paint(
      PovHud hud,
      BufferedImage target,
      PovLayout layout,
      ReplayTargets targets,
      int time,
      boolean clear) {
    Graphics2D g = target.createGraphics();
    try {
      if (clear) {
        g.setComposite(AlphaComposite.Clear);
        g.fillRect(0, 0, target.getWidth(), target.getHeight());
        g.setComposite(AlphaComposite.SrcOver);
      }
      hud.paintResizable(g, target.getWidth(), target.getHeight(), time, targets, layout);
    } finally {
      g.dispose();
    }
  }

  static final class Axis {
    int[] at = new int[0], weight = new int[0];
    private int source, dest;

    void map(int sw, int dw, boolean pixelArt) {
      if (sw == source && dw == dest) return;
      source = sw;
      dest = dw;
      if (at.length < dw) {
        int capacity = Math.max(dw, at.length * 2);
        at = new int[capacity];
        weight = new int[capacity];
      }
      double step = sw / (double) dw;
      double span = pixelArt ? Math.max(1, 1 / step) : 1;
      for (int x = 0; x < dw; x++) {
        double pos = Math.max(0, (x + .5) * step - .5);
        int i = at[x] = Math.min(sw - 1, (int) pos);
        double part = (pos - i - .5) * span + .5;
        int f = i == sw - 1 ? 0 : (int) Math.round(256 * Math.max(0, Math.min(1, part)));
        if (f == 256) at[x]++;
        weight[x] = f == 256 ? 0 : f;
      }
    }
  }

  static final class Grid {
    private final Axis x = new Axis(), y = new Axis();
    private final int[][] lines = {new int[0], new int[0]};
    private final int[] cached = new int[2];
    private static final int RB = 0xff00ff;

    private int[] line(int[] src, int sw, int row, int from, int to) {
      int slot = row & 1;
      if (cached[slot] != row) {
        if (lines[slot].length < to) lines[slot] = new int[Math.max(to, lines[slot].length * 2)];
        int offset = sw * row;
        for (int col = from; col < to; col++) {
          int a = offset + x.at[col], f = x.weight[col];
          lines[slot][col] = f == 0 ? src[a] : mix(src[a], src[a + 1], f);
        }
        cached[slot] = row;
      }
      return lines[slot];
    }

    static int mix(int a, int b, int f) {
      if (a == b || f == 0) return a;
      if (f == 256) return b;
      int rb = (a & RB) * (256 - f) + (b & RB) * f + 0x800080;
      int ag = ((a >>> 8) & RB) * (256 - f) + ((b >>> 8) & RB) * f + 0x800080;
      return ((rb >>> 8) & RB) | (ag & 0xff00ff00);
    }

    static int over(int background, int fg) {
      int alpha = fg >>> 24;
      if (alpha == 0) return background;
      if (alpha == 255) return fg;
      int factor = 255 - alpha;
      int rb = (background & RB) * factor + 0x800080;
      int g = ((background >>> 8) & 255) * factor + 128;
      return fg + (((rb + ((rb >>> 8) & RB)) >>> 8) & RB) + ((g + (g >>> 8)) & 0xff00);
    }

    static int sample(int[] src, int stride, int a, int fx, int fy) {
      int rgb = fx == 0 ? src[a] : mix(src[a], src[a + 1], fx);
      if (fy == 0) return rgb;
      int b = a + stride;
      return mix(rgb, fx == 0 ? src[b] : mix(src[b], src[b + 1], fx), fy);
    }

    void draw(int[] src, int sw, int sh, int[] dst, int stride, int dw, int dh, boolean layer) {
      if (sw == dw && sh == dh && !layer) {
        if (stride == dw) System.arraycopy(src, 0, dst, 0, dw * dh);
        else for (int i = 0; i < dh; i++) System.arraycopy(src, sw * i, dst, stride * i, dw);
        return;
      }
      if (layer && dw == 2 * sw && dh == 2 * sh) {
        for (int row = 0; row < sh; row++) {
          int a = row * sw, out = row * 2 * stride;
          for (int col = 0; col < sw; col++, out += 2) {
            int fg = src[a + col];
            if (fg == 0) continue;
            if ((fg >>> 24) == 255) {
              dst[out] = dst[out + 1] = dst[out + stride] = dst[out + stride + 1] = fg;
            } else {
              dst[out] = over(dst[out], fg);
              dst[out + 1] = over(dst[out + 1], fg);
              dst[out + stride] = over(dst[out + stride], fg);
              dst[out + stride + 1] = over(dst[out + stride + 1], fg);
            }
          }
        }
        return;
      }
      blit(src, sw, sh, dst, stride, 0, 0, dw, dh, dw, dh, layer, 255, -1);
    }

    void blit(int[] src, int sw, int sh, int[] dst, int stride, int left, int top,
        int dw, int dh, int viewportW, int viewportH, boolean layer, int opacity, int mask) {
      x.map(sw, dw, layer);
      y.map(sh, dh, layer);
      boolean reuse = dh > sh && dw >= 128 && src != dst;
      int from = Math.max(0, -left), to = Math.min(dw, viewportW - left);
      if (from >= to) return;
      cached[0] = cached[1] = -1;
      for (int row = Math.max(0, -top); row < Math.min(dh, viewportH - top); row++) {
        int source = sw * y.at[row], fy = y.weight[row], out = (row + top) * stride + left;
        int[] a = reuse ? line(src, sw, y.at[row], from, to) : null;
        int[] b = reuse && fy != 0 ? line(src, sw, y.at[row] + 1, from, to) : null;
        for (int col = from; col < to; col++) {
          int rgb = !reuse ? sample(src, sw, source + x.at[col], x.weight[col], fy)
              : fy == 0 ? a[col] : mix(a[col], b[col], fy);
          if (opacity < 255) rgb = mix(0, rgb, opacity);
          if (!layer) dst[out + col] = rgb;
          else if (rgb != 0) dst[out + col] = over(dst[out + col], rgb) & mask;
        }
      }
    }
  }
}
