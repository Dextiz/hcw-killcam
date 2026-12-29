package se.sandr.killcam;

import static java.awt.RenderingHints.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import net.runelite.client.ui.FontManager;
import java.util.function.Consumer;
import static java.lang.Math.*;

abstract class PovPaint {
  static final Font SMALL = FontManager.getRunescapeSmallFont().deriveFont(16f);
  static final Font NORMAL = FontManager.getRunescapeFont().deriveFont(16f);
  static final Font BOLD = FontManager.getRunescapeBoldFont().deriveFont(16f);

  static final Font COMPACT = BOLD.deriveFont(15f);

  static long key(int item, int qty) { return ((long) item << 32) | (qty & 0xffffffffL); }

  static BufferedImage raster(BufferedImage image, int width, int height, int type, Consumer<Graphics2D> paint) {
    if (image == null || width != image.getWidth() || height != image.getHeight() || type != image.getType())
      image = new BufferedImage(width, height, type);
    Graphics2D g = image.createGraphics();
    try { paint.accept(g); }
    finally { g.dispose(); }
    return image;
  }

  static BufferedImage icon(String name) {
    return net.runelite.client.util.ImageUtil.loadImageResource(PovPaint.class, "replay/" + name + ".png");
  }

  static boolean inside(int x, int y, int[] box, int start) {
    return x >= box[start] && y >= box[start + 1]
        && x < box[start] + box[start + 2] && y < box[start + 1] + box[start + 3];
  }

  static void fill(Graphics2D g, Color color, int x, int y, int width, int height) {
    g.setColor(color);
    g.fillRect(x, y, width, height);
  }

  static void tile(Graphics2D g, Rectangle b, BufferedImage image, boolean clear) {
    Composite before = g.getComposite();
    Paint paint = g.getPaint();
    if (clear) g.setComposite(AlphaComposite.SrcOver.derive(.5f));
    g.setPaint(image == null ? new Color(0x41392e) :
        new TexturePaint(image, new Rectangle(b.x, b.y, image.getWidth(), image.getHeight())));
    g.fill(b);
    g.setPaint(paint);
    g.setComposite(before);
  }

  static void outline(Graphics2D g, Color color, int x, int y, int width, int height) {
    g.setColor(color);
    g.drawRect(x, y, width, height);
  }

  static void line(Graphics2D g, Color color, int x, int y, int toX, int toY) {
    g.setColor(color);
    g.drawLine(x, y, toX, toY);
  }

  static void scaleUi(Graphics2D g, double s) {
    g.scale(s, s);
    if (s != rint(s)) g.setRenderingHint(KEY_INTERPOLATION, VALUE_INTERPOLATION_BILINEAR);
  }

  static void noTextAA(Graphics2D g) {
    g.setRenderingHint(KEY_TEXT_ANTIALIASING, VALUE_TEXT_ANTIALIAS_OFF);
  }

  static void center(Graphics2D g, BufferedImage image, int cx, int cy) {
    fit(g, image, cx, cy, 0, 0, true, false);
  }

  static String amount(int value, int thousands) {
    return value >= 10_000_000 ? value / 1_000_000 + "M"
        : value >= thousands ? value / 1000 + "K" : Integer.toString(value);
  }

  static void text(Graphics2D g, String label, int x, int y, Color color) {
    text(g, label, x, y, color, true);
  }

  static void text(Graphics2D g, String label, int x, int y, Color color, boolean shadow) {
    if (shadow) {
      g.setColor(Color.BLACK);
      g.drawString(label, x + 1, y + 1);
    }
    g.setColor(color);
    g.drawString(label, x, y);
  }

  static void centerText(Graphics2D g, String text, int x, int y, Color color) {
    text(g, text, x - g.getFontMetrics().stringWidth(text) / 2, y, color);
  }

  private static final Color FRAME = new Color(0x5d5342), TITLE = new Color(0x978567);

  static void menuFrame(Graphics2D g, int x, int y, int w, int h, String title) {
    fill(g, FRAME, x, y, w, h);
    fill(g, Color.BLACK, x + 1, y + 1, w - 2, 16);
    g.drawRect(x + 1, y + 17, w - 3, h - 19);
    text(g, title, x + 3, y + 14, TITLE);
  }

  static void fit(Graphics2D g, BufferedImage image, int x, int y,
      int w, int h, boolean centerAnchor, boolean downscale) {
    if (image == null) return;
    int iw = image.getWidth(), ih = image.getHeight();
    if (downscale && (iw > w || ih > h)) {
      double scale = min((double) w / iw, (double) h / ih);
      iw = max(1, (int) round(iw * scale));
      ih = max(1, (int) round(ih * scale));
    }
    int px = centerAnchor ? x - iw / 2 : x + (w - iw) / 2;
    int py = centerAnchor ? y - ih / 2 : y + (h - ih) / 2;
    g.drawImage(image, px, py, iw, ih, null);
  }
}
