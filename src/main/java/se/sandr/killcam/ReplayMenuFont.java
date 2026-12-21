package se.sandr.killcam;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.SpritePixels;
import se.sandr.killcam.cache.IndexType;

/** The game's bold menu typeface. Keep just the advances and opaque pixel coordinates. */
final class ReplayMenuFont {
  private static final int BOLD_12 = 496;
  private final byte[] advances;
  private final short[][] points = new short[256][];
  final int ascent;

  static ReplayMenuFont load(Client client) {
    var fonts = client.getIndex(IndexType.FONTS.getNumber());
    var sprites = client.getIndexSprites();
    if (fonts == null || sprites == null) return null;
    byte[] metrics = fonts.loadData(BOLD_12, 0);
    if (metrics == null || metrics.length != 257 || (metrics[256] & 255) > 24) return null;
    SpritePixels[] glyphs = client.getSprites(sprites, BOLD_12, 0);
    if (glyphs == null || glyphs.length < 256) return null;
    return new ReplayMenuFont(metrics, glyphs);
  }

  private ReplayMenuFont(byte[] metrics, SpritePixels[] glyphs) {
    advances = Arrays.copyOf(metrics, 256);
    ascent = metrics[256] & 255;
    for (int c = 32; c < 256; c++) {
      SpritePixels glyph = glyphs[c];
      if (glyph == null) continue;
      int w = glyph.getWidth(), h = glyph.getHeight();
      int x = glyph.getOffsetX(), y = glyph.getOffsetY();
      if (w <= 0 || w > 32 || h <= 0 || h > 32 || x < 0 || y < 0 || x + w > 32 || y + h > 32) continue;
      int[] pixels = glyph.getPixels();
      if (pixels == null || pixels.length != w * h) continue;
      short[] mask = new short[pixels.length];
      int n = 0;
      for (int i = 0; i < pixels.length; i++) {
        if (pixels[i] != 0) mask[n++] = (short) (((y + i / w) << 8) | (x + i % w));
      }
      points[c] = Arrays.copyOf(mask, n);
    }
  }

  private static int code(char c) {
    return c == 160 ? 32 : c >= 32 && c < 256 ? c : '?';
  }

  int width(String text) {
    int width = 0;
    for (int i = 0; i < text.length(); i++) width += advances[code(text.charAt(i))] & 255;
    return width;
  }

  BufferedImage label(String text, int color, boolean shadow) {
    int stride = width(text) + 1;
    BufferedImage image = new BufferedImage(stride, 33, BufferedImage.TYPE_INT_ARGB);
    int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    int x = 0;
    for (int i = 0; i < text.length(); i++) {
      int c = code(text.charAt(i));
      short[] mask = points[c];
      if (mask != null) {
        for (short point : mask) {
          int col = x + (point & 255);
          if (col >= stride - 1) continue;
          int offset = (point >> 8) * stride + col;
          if (shadow) pixels[offset + stride + 1] = 0xff000000;
          pixels[offset] = color;
        }
      }
      x += advances[c] & 255;
    }
    return image;
  }
}
