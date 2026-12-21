package se.sandr.killcam;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.Random;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import net.runelite.client.ui.FontManager;

/** Paints the stats panel at its displayed size. */
final class ReplayProfileCard {
  static final int WIDTH = 124, HEIGHT = 115;
  static final double MIN_SCALE = .55;
  static final Color YELLOW = new Color(255, 243, 44);
  private static final int BASE_FONT_SIZE = 16, FONT_STEP = 4;
  private static final Color LABEL = new Color(236, 218, 172);
  private static final Color EDGE = new Color(24, 21, 17);
  static final Color LIP = new Color(129, 120, 97);
  static final Color SHADOW = new Color(62, 57, 48);
  private static final Color BLACK = new Color(17, 15, 12);
  static final TexturePaint STONE = surface();

  final Rectangle area = new Rectangle(), toggle = new Rectangle();
  boolean minimized;

  void layout(int x, int y, double scale) {
    if (scale < MIN_SCALE) {
      area.setSize(0, 0);
      toggle.setSize(0, 0);
      return;
    }
    int padding = pixel(4, scale), side = pixel(14, scale);
    area.setBounds(x, y, (int) (WIDTH * scale), minimized ? 2 * padding + side : (int) (HEIGHT * scale));
    toggle.setBounds(x + area.width - padding - side, y + padding, side, side);
  }

  void paint(
      Graphics2D g, String name, ReplayStats stats,
      BufferedImage skillIcon, BufferedImage bossIcon, BufferedImage coinIcon, String bankValue,
      double scale, boolean hovered) {
    int width = area.width, height = area.height;
    g.setRenderingHint(
        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);

    g.setColor(EDGE);
    g.fillRect(1, 0, width - 2, height);
    g.fillRect(0, 1, width, height - 2);
    inset(g, 1, 1, width - 2, height - 2, STONE, LIP, SHADOW);
    int padding = toggle.y - area.y, labelHeight = toggle.height;
    int rowWidth = width - 2 * padding;
    int nameWidth = rowWidth - labelHeight;
    inset(g, padding, padding, nameWidth, labelHeight, BLACK, SHADOW, LIP);
    g.setFont(FontManager.getRunescapeSmallFont().deriveFont((float) fontSize(scale)));
    String clippedName = BasicGraphicsUtils.getClippedString(null, g.getFontMetrics(), name, nameWidth - 2 * padding);
    centered(g, clippedName, width - labelHeight, padding - 1, labelHeight, LABEL);

    int buttonX = toggle.x - area.x;
    inset(g, buttonX, padding, labelHeight, labelHeight, STONE, LIP, SHADOW);
    g.setColor(hovered ? YELLOW : LABEL);
    int margin = labelHeight / 4, length = labelHeight - 2 * margin;
    int stroke = labelHeight >= 12 ? 2 : 1, mid = (labelHeight - stroke) / 2;
    g.fillRect(buttonX + margin, padding + mid, length, stroke);
    if (minimized) {
      g.fillRect(buttonX + mid, padding + margin, stroke, length);
      return;
    }

    inset(g, padding, pixel(20, scale), rowWidth, pixel(24, scale), STONE, SHADOW, LIP);
    inset(g, padding, pixel(45, scale), rowWidth, pixel(25, scale), STONE, SHADOW, LIP);
    inset(g, padding, pixel(71, scale), rowWidth, pixel(24, scale), STONE, SHADOW, LIP);
    inset(g, padding, pixel(97, scale), rowWidth, labelHeight, BLACK, SHADOW, LIP);
    int iconX = pixel(8, scale), iconSize = pixel(21, scale);
    drawIcon(g, skillIcon, iconX, pixel(22, scale), iconSize);
    drawIcon(g, bossIcon, iconX, pixel(47, scale), iconSize);
    drawIcon(g, coinIcon, iconX, pixel(73, scale), iconSize);

    int textX = pixel(34, scale);
    draw(g, value(stats == null ? 0 : stats.level), textX, pixel(36, scale), YELLOW);
    String kills = stats != null && stats.kc > 0 ? stats.kc + " KC" : "-";
    int killsBaseline = 61;
    if (stats != null && stats.rank > 0) {
      String rank = "#" + stats.rank;
      int rankX = width - pixel(10, scale) - g.getFontMetrics().stringWidth(rank);
      boolean wrap = rankX - textX < g.getFontMetrics().stringWidth(kills) + padding;
      if (wrap) killsBaseline -= 5;
      draw(g, rank, Math.max(textX, rankX), pixel(wrap ? 66 : 61, scale), YELLOW);
    }
    draw(g, kills, textX, pixel(killsBaseline, scale), YELLOW);
    String amount = BasicGraphicsUtils.getClippedString(null, g.getFontMetrics(), bankValue, width - pixel(43, scale));
    draw(g, amount, textX, pixel(87, scale), YELLOW);
    centered(g, "Total level: " + value(stats == null ? 0 : stats.total),
        width, pixel(97, scale), labelHeight, YELLOW);
  }

  static int fontSize(double scale) {
    return FONT_STEP * Math.max(1, (int) Math.round(BASE_FONT_SIZE * scale / FONT_STEP));
  }

  private static int pixel(int base, double scale) {
    return (int) Math.round(base * scale);
  }

  private static String value(int number) {
    return number > 0 ? Integer.toString(number) : "-";
  }

  static void inset(Graphics2D g, int x, int y, int w, int h, Paint fill, Color light, Color dark) {
    g.setPaint(fill);
    g.fillRect(x, y, w, h);
    g.setColor(light);
    g.drawLine(x, y, x + w - 1, y);
    g.drawLine(x, y, x, y + h - 1);
    g.setColor(dark);
    g.drawLine(x + w - 1, y + 1, x + w - 1, y + h - 1);
    g.drawLine(x + 1, y + h - 1, x + w - 1, y + h - 1);
  }

  private static void drawIcon(Graphics2D g, BufferedImage icon, int x, int y, int size) {
    if (icon == null) return;
    double scale = Math.min(1., (double) size / Math.max(icon.getWidth(), icon.getHeight()));
    int w = Math.max(1, (int) Math.round(icon.getWidth() * scale));
    int h = Math.max(1, (int) Math.round(icon.getHeight() * scale));
    g.drawImage(icon, x + (size - w) / 2, y + (size - h) / 2, w, h, null);
  }

  private static void centered(Graphics2D g, String text, int width, int rowTop, int rowHeight, Color color) {
    Rectangle2D ink = g.getFont().createGlyphVector(g.getFontRenderContext(), text).getVisualBounds();
    int x = (int) Math.round((width - ink.getWidth()) / 2 - ink.getX());
    int baseline = rowTop + (int) Math.round((rowHeight - ink.getHeight()) / 2 - ink.getY());
    draw(g, text, x, baseline, color);
  }

  private static void draw(Graphics2D g, String text, int x, int baseline, Color color) {
    g.setColor(Color.BLACK);
    g.drawString(text, x + 1, baseline + 1);
    g.setColor(color);
    g.drawString(text, x, baseline);
  }

  private static TexturePaint surface() {
    int size = 32;
    BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
    Random grain = new Random(0);
    for (int y = 0; y < size; y++) {
      for (int x = 0; x < size; x++) {
        int v = 78 + grain.nextInt(13) - ((x + y * 3) & 7);
        image.setRGB(x, y, v << 16 | (v - 3) << 8 | (v - 10));
      }
    }
    return new TexturePaint(image, new Rectangle(size, size));
  }
}
