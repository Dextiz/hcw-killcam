package se.sandr.killcam;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.Random;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import net.runelite.client.ui.FontManager;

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
  private static final Color HOVER = new Color(255, 202, 97, 37);
  private static final String[] HINTS = {"Highest Stat", "Highest KC", "Bank Value"};
  static final TexturePaint STONE = surface();

  final Rectangle area = new Rectangle(), toggle = new Rectangle();
  private final Rectangle[] metrics = {new Rectangle(), new Rectangle(), new Rectangle()};
  final String name;
  private final String bankValue;
  ReplayStats stats;
  BufferedImage skillIcon, bossIcon, coinIcon;
  boolean minimized;

  ReplayProfileCard(String name, ReplayStats stats, String bankValue) {
    this.name = name;
    this.stats = stats;
    this.bankValue = bankValue;
  }

  void layout(int x, int y, double scale) {
    if (scale < MIN_SCALE) {
      area.setSize(0, 0);
      toggle.setSize(0, 0);
      return;
    }
    int padding = pixel(4, scale), side = pixel(14, scale);
    area.setBounds(x, y, (int) (WIDTH * scale), minimized ? 2 * padding + side : (int) (HEIGHT * scale));
    toggle.setBounds(x + area.width - padding - side, y + padding, side, side);
    int left = x + padding, width = area.width - 2 * padding;
    metrics[0].setBounds(left, y + pixel(20, scale), width, pixel(24, scale));
    metrics[1].setBounds(left, y + pixel(45, scale), width, pixel(25, scale));
    metrics[2].setBounds(left, y + pixel(71, scale), width, pixel(24, scale));
  }

  private int metricAt(int x, int y) {
    if (!minimized && area.contains(x, y))
      for (int i = 0; i < metrics.length; i++) if (metrics[i].contains(x, y)) return i;
    return -1;
  }

  String hintAt(int x, int y) {
    int i = metricAt(x, y);
    return i < 0 ? null : HINTS[i];
  }

  void hover(Graphics2D graphics, int x, int y, int width, int bottom, ReplayItemPanel items) {
    int i = metricAt(x, y);
    if (i < 0) return;
    Rectangle row = metrics[i];
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(HOVER);
      g.fill(row);
      g.setColor(ReplayFrame.BRASS);
      g.drawRect(row.x, row.y, row.width - 1, row.height - 1);
      g.setFont(FontManager.getRunescapeSmallFont());
      String text = HINTS[i];
      int w = g.getFontMetrics().stringWidth(text) + 12;
      int tx = Math.max(area.x + area.width + 5, items.bag.x + items.bag.width + 4);
      int ty = row.y + (row.height - 20) / 2;
      if ((!items.panel.isEmpty() || tx + w + 3 > width) && area.y + area.height + 24 <= bottom) {
        tx = area.x + Math.max(0, (area.width - w) / 2);
        ty = area.y + area.height + 3;
      } else tx = Math.min(tx, width - w - 3);
      inset(g, tx, ty, w, 20, BLACK, ReplayFrame.BRASS, SHADOW);
      PovHud.text(g, text, tx + 6, ty + 14, YELLOW);
    } finally { g.dispose(); }
  }

  void paint(Graphics2D g, double scale, boolean hovered) {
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

    metric(g, metrics[0], 22, scale, skillIcon);
    metric(g, metrics[1], 47, scale, bossIcon);
    metric(g, metrics[2], 73, scale, coinIcon);
    inset(g, padding, pixel(97, scale), rowWidth, labelHeight, BLACK, SHADOW, LIP);

    int textX = pixel(34, scale);
    PovHud.text(g, value(stats == null ? 0 : stats.level), textX, pixel(36, scale), YELLOW);
    String kills = stats != null && stats.kc > 0 ? stats.kc + " KC" : "-";
    Font regular = g.getFont();
    int killsBaseline = pixel(61, scale);
    if (stats != null && stats.rank > 0) {
      String rank = "#" + stats.rank;
      int right = width - pixel(10, scale);
      int rankX = right - g.getFontMetrics().stringWidth(rank);
      int rankBaseline = killsBaseline;
      if (rankX - textX < g.getFontMetrics().stringWidth(kills) + padding) {
        Rectangle row = metrics[1];
        int size = Math.min(regular.getSize(), (int)(BASE_FONT_SIZE * scale));
        if (size < regular.getSize()) g.setFont(regular.deriveFont((float)size));
        rankX = right - g.getFontMetrics().stringWidth(rank);
        killsBaseline = row.y - area.y + (row.height - 1) / 2;
        rankBaseline = row.y - area.y + row.height - 2;
      }
      PovHud.text(g, rank, Math.max(textX, rankX), rankBaseline, YELLOW);
    }
    PovHud.text(g, kills, textX, killsBaseline, YELLOW);
    g.setFont(regular);
    String amount = BasicGraphicsUtils.getClippedString(null, g.getFontMetrics(), bankValue, width - pixel(43, scale));
    PovHud.text(g, amount, textX, pixel(87, scale), YELLOW);
    centered(g, "Total level: " + value(stats == null ? 0 : stats.total),
        width, pixel(97, scale), labelHeight, YELLOW);
  }

  private void metric(Graphics2D g, Rectangle row, int iconY, double scale, BufferedImage icon) {
    inset(g, row.x - area.x, row.y - area.y, row.width, row.height, STONE, SHADOW, LIP);
    int size = pixel(21, scale);
    PovPaint.fit(g, icon, pixel(8, scale), pixel(iconY, scale), size, size, false, true);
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

  private static void centered(Graphics2D g, String text, int width, int rowTop, int rowHeight, Color color) {
    Rectangle2D ink = g.getFont().createGlyphVector(g.getFontRenderContext(), text).getVisualBounds();
    int x = (int) Math.round((width - ink.getWidth()) / 2 - ink.getX());
    int baseline = rowTop + (int) Math.round((rowHeight - ink.getHeight()) / 2 - ink.getY());
    PovHud.text(g, text, x, baseline, color);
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
