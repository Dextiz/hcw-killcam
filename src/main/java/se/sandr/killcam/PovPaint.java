package se.sandr.killcam;

import java.awt.*;
import java.awt.image.BufferedImage;
import net.runelite.client.ui.FontManager;

final class PovPaint {
  static final Font SMALL = FontManager.getRunescapeSmallFont().deriveFont(16f);
  static final Font NORMAL = FontManager.getRunescapeFont().deriveFont(16f);
  static final Font BOLD = FontManager.getRunescapeBoldFont().deriveFont(16f);

  private PovPaint() {}

  static void pixelHints(Graphics2D g, boolean integerScale) {
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, integerScale
        ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
        : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
  }

  static void center(Graphics2D g, BufferedImage image, int cx, int cy) {
    if (image != null) g.drawImage(image, cx - image.getWidth() / 2, cy - image.getHeight() / 2, null);
  }

  static void centerInBox(Graphics2D g, BufferedImage image, int x, int y, int w, int h) {
    if (image != null)
      g.drawImage(image, x + (w - image.getWidth()) / 2, y + (h - image.getHeight()) / 2, null);
  }

  static String amount(int value, int thousands) {
    return value >= 10_000_000 ? value / 1_000_000 + "M"
        : value >= thousands ? value / 1000 + "K" : Integer.toString(value);
  }

  static void centerText(Graphics2D g, String text, int x, int y, Color color) {
    PovHud.text(g, text, x - g.getFontMetrics().stringWidth(text) / 2, y, color);
  }

  static void menuFrame(Graphics2D g, int x, int y, int w, int h, Color frame, int divider) {
    g.setColor(frame);
    g.fillRect(x, y, w, h);
    g.setColor(Color.BLACK);
    g.fillRect(x + 1, y + 1, w - 2, 16);
    g.drawRect(x + 1, y + divider, w - 3, h - divider - 2);
  }

  static void menuRows(Graphics2D g, int x, int y, int w, int h, int divider) {
    g.clipRect(x + 2, y + divider + 1, w - 4, h - divider - 3);
  }

  static void fit(Graphics2D g, BufferedImage image, int x, int y,
      int w, int h, boolean centerAnchor, boolean downscale) {
    fit(g, image, x, y, w, h, centerAnchor, downscale, 1);
  }

  static void fitCentered(Graphics2D g, BufferedImage image, int x, int y, int w, int h) {
    fit(g, image, x, y, w, h, true, true, 0);
  }

  private static void fit(Graphics2D g, BufferedImage image, int x, int y,
      int w, int h, boolean centerAnchor, boolean downscale, int minimum) {
    if (image == null) return;
    int iw = image.getWidth(), ih = image.getHeight();
    if (downscale && (iw > w || ih > h)) {
      double scale = Math.min((double) w / iw, (double) h / ih);
      iw = Math.max(minimum, (int) Math.round(iw * scale));
      ih = Math.max(minimum, (int) Math.round(ih * scale));
    }
    int px = centerAnchor ? x - iw / 2 : x + (w - iw) / 2;
    int py = centerAnchor ? y - ih / 2 : y + (h - ih) / 2;
    g.drawImage(image, px, py, iw, ih, null);
  }
}
