package se.sandr.killcam;

import static java.lang.Math.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

final class ReplayFrame {
  static final Color RIM = new Color(0x6d6552), DARK = new Color(0x16120e);
  static final Color BRASS = new Color(0xdaa84b), LIGHT = new Color(0xffe6a2);
  static final Color IVORY = new Color(0xf6e6c6), INK = new Color(0x0e0b08);
  private static final Color LIP = new Color(0xa58d63), SHADE = new Color(0x4c3922);
  private static final Color PATINA = new Color(0x78623f);
  private static final Color BED = new Color(0x211c16), GROOVE = new Color(0x433a2b);
  private static final Color RED = new Color(0x732f22), HOT_RED = new Color(0xa83c25);
  static final Color FIRE = new Color(0xdd7750);
  private static final Color OXBLOOD = new Color(0x401a12);
  private static final Color BRONZE = new Color(0x5b4123), HOVER = new Color(0x645640);
  private static final Color FILL = new Color(0xeeaa32), SHINE = new Color(0xffed86);
  private static final Color[] GOLD = {INK, new Color(0x854915), BRASS, LIGHT, Color.WHITE};
  private static final BufferedImage CROSS = symbol(true, false), HOT_CROSS = symbol(true, true);
  private static final BufferedImage QUESTION = symbol(false, false),
      HOT_QUESTION = symbol(false, true);

  private ReplayFrame() {}

  static void crisp(Graphics2D g) {
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
  }

  static void border(Graphics2D g, int w, int h) {
    if (w < 4 || h < 4) return;
    g.setColor(INK);
    g.drawRect(0, 0, w - 1, h - 1);
    g.setColor(LIP);
    g.drawLine(1, 1, w - 2, 1);
    g.drawLine(1, 1, 1, h - 2);
    g.setColor(PATINA);
    g.drawLine(w - 2, 1, w - 2, h - 2);
    g.drawLine(1, h - 2, w - 2, h - 2);
    int end = min(16, min(w, h) / 4);
    g.setColor(BRASS);
    for (int side = 0; side < 2; side++) {
      int x = side == 0 ? 1 : w - 2, y = side == 0 ? 1 : h - 2;
      g.drawLine(1, y, end, y);
      g.drawLine(w - end - 1, y, w - 2, y);
      g.drawLine(x, 1, x, end);
      g.drawLine(x, h - end - 1, x, h - 2);
    }
    if (w >= 200 && h >= 90) {
      g.setColor(INK);
      g.drawLine(2, h - 11, 10, h - 3);
      g.drawLine(2, h - 8, 7, h - 3);
      g.setColor(SHADE);
      g.drawLine(2, h - 9, 8, h - 3);
      g.setColor(BRASS);
      g.drawLine(2, h - 10, 9, h - 3);
      jewel(g, 3, h - 4, 3, false);
    }
  }

  static void panel(Graphics2D g, int x, int y, int w, int h) {
    if (w < 5 || h < 5) return;
    g.setColor(RIM);
    g.drawRect(x, y, w - 1, h - 1);
    ReplayProfileCard.inset(g, x + 1, y + 1, w - 2, h - 2, BED, LIP, DARK);
    g.setColor(INK);
    g.drawRect(x + 2, y + 2, w - 5, h - 5);
  }

  static void key(
      Graphics2D g,
      int x,
      int y,
      int w,
      int h,
      boolean selected,
      boolean hover,
      boolean down,
      boolean close) {
    if (w < 6 || h < 6) return;
    Color high = close ? FIRE : selected ? BRASS : hover ? LIGHT : LIP;
    Color low = close ? OXBLOOD : selected ? SHADE : ReplayProfileCard.SHADOW;
    g.setColor(RIM);
    g.drawRect(x, y, w - 1, h - 1);
    ReplayProfileCard.inset(
        g, x + 1, y + 1, w - 2, h - 2, INK, down ? low : high, down ? high : low);
    ReplayProfileCard.inset(
        g,
        x + 3,
        y + 3,
        w - 6,
        h - 6,
        close
            ? (hover ? HOT_RED : RED)
            : selected ? BRONZE : hover ? HOVER : ReplayProfileCard.STONE,
        down ? DARK : high,
        down ? high : low);
    if (selected) {
      g.setColor(BRASS);
      g.fillRect(x + 3, y + h - 4, w - 6, 1);
    }
  }

  static void button(
      Graphics2D g, Rectangle r, boolean close, boolean selected, boolean hover, boolean down) {
    if (r.isEmpty()) return;
    key(g, r.x, r.y, r.width, r.height, selected, hover, down, close);
    boolean bright = hover || selected;
    BufferedImage glyph = close ? (bright ? HOT_CROSS : CROSS) : (bright ? HOT_QUESTION : QUESTION);
    int side = min(glyph.getWidth(), min(r.width, r.height) - 6);
    if (side <= 0) return;
    g.drawImage(
        glyph,
        r.x + (r.width - side) / 2,
        r.y + (r.height - side) / 2 + (down ? 1 : 0),
        side,
        side,
        null);
  }

  private static BufferedImage symbol(boolean close, boolean hover) {
    BufferedImage glyph = new BufferedImage(22, 22, BufferedImage.TYPE_INT_ARGB_PRE);
    Graphics2D g = glyph.createGraphics();
    String[] question = {
      "0111110", "1100011", "1000011", "0000110", "0001100", "0001100", "0000000", "0001100",
      "0001100"
    };
    try {
      for (int layer = 0; layer < 3; layer++) {
        g.setColor(
            layer == 0
                ? INK
                : layer == 1
                    ? (close ? LIP : GOLD[1])
                    : hover ? Color.WHITE : close ? IVORY : SHINE);
        int dy = layer == 1 ? 1 : 0;
        int pad = layer == 0 ? 1 : 0;
        if (close) {
          for (int i = 0; i < 14; i++) {
            g.fillRect(3 + i - pad, 3 + i + dy - pad, 3 + pad * 2, 3 + pad * 2);
            g.fillRect(16 - i - pad, 3 + i + dy - pad, 3 + pad * 2, 3 + pad * 2);
          }
        } else {
          for (int row = 0; row < question.length; row++)
            for (int col = 0; col < question[row].length(); col++)
              if (question[row].charAt(col) == '1')
                g.fillRect(4 + col * 2 - pad, 2 + row * 2 + dy - pad, 2 + pad * 2, 2 + pad * 2);
        }
      }
    } finally {
      g.dispose();
    }
    return glyph;
  }

  static void play(Graphics2D g, Rectangle r, boolean playing, boolean hover, boolean pressed) {
    if (r.isEmpty()) return;
    int x = r.x + r.width / 2, y = r.y + r.height / 2;
    int half = min(7, min((r.height - 4) / 2, (r.width - 4) / 2));
    if (half < 2) return;
    if (r.height >= 20 && r.width >= 24) {
      key(g, r.x + 2, r.y + 2, r.width - 4, r.height - 4, false, hover, pressed, false);
      half = min(half, (r.height - 10) / 2);
    }
    for (int layer = 0; layer < 2; layer++) {
      int v = y + (layer == 0 ? 1 : 0) + (pressed ? 1 : 0);
      g.setColor(layer == 0 ? INK : hover ? SHINE : IVORY);
      if (playing) {
        int bar = max(2, half / 2);
        g.fillRect(x - bar - 1, v - half, bar, 2 * half);
        g.fillRect(x + 2, v - half, bar, 2 * half);
      } else {
        for (int i = 0; i < half; i++)
          g.fillRect(x - half + 2, v - half + i, 2 * i + 1, 2 * (half - i));
      }
    }
  }

  static void timeline(
      Graphics2D g, int x, int y, int width, int height, int missing, int head, boolean hot) {
    if (width <= 0 || height < 8) return;
    int half = height >= 22 ? 4 : 2;
    int radius = min(height / 2 - 1, hot ? 7 : 6);
    ReplayProfileCard.inset(g, x - 2, y - half - 1, width + 5, half * 2 + 3, INK, DARK, RIM);
    g.setColor(GROOVE);
    g.fillRect(x + missing, y - half + 1, max(0, width - missing + 1), half * 2 - 1);
    if (missing > 0) {
      g.setColor(LIP);
      g.drawLine(x + missing, y - half, x + missing, y + half);
    }
    int span = max(0, head - missing);
    g.setColor(FILL);
    g.fillRect(x + missing, y - half + 1, span, 2 * half - 1);
    g.setColor(SHINE);
    g.fillRect(x + missing, y - half + 1, span, 1);
    g.setColor(GOLD[1]);
    g.fillRect(x + missing, y + half - 1, span, 1);
    jewel(g, x + head, y, radius, hot);
  }

  static void jewel(Graphics2D g, int x, int y, int radius, boolean hot) {
    for (int i = 0; i <= radius; i++) {
      g.setColor(GOLD[min(i, hot ? 4 : 3)]);
      int length = radius - i;
      g.drawLine(x - length, y, x + length, y);
      if (length == 0) break;
      g.drawLine(x, y - length, x + length, y);
      g.drawLine(x + length, y, x, y + length);
      g.drawLine(x, y + length, x - length, y);
      g.drawLine(x - length, y, x, y - length);
    }
  }

  static void grip(Graphics2D g, int width, int height, boolean hot) {
    int x = width - 3, y = height - 3;
    g.setColor(DARK);
    for (int i = 0; i < 14; i++) g.drawLine(x - i, y - 13 + i, x - i, y);
    for (int i = 3; i < 14; i += 4) {
      g.setColor(hot ? SHINE : BRASS);
      g.drawLine(x - i, y, x, y - i);
      g.setColor(SHADE);
      g.drawLine(x - i + 1, y, x, y - i + 1);
    }
  }
}
