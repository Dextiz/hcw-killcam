package se.sandr.killcam;

import static java.lang.Math.max;
import static java.lang.Math.min;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import net.runelite.client.ui.FontManager;

final class ReplayViewSwitch {
  private static final Color RIM = ReplayFrame.DARK,
      GOLD = ReplayFrame.BRASS,
      SHADE = new Color(100, 67, 30),
      TEXT = ReplayFrame.IVORY,
      LIGHT = ReplayFrame.LIGHT;
  private static final Font LABEL = FontManager.getRunescapeBoldFont().deriveFont(16f);
  private static final Font SMALL = LABEL.deriveFont(12f);
  private static final String REAL = "Real View", THREE_D = "3D Replay", PK = "PK Cam", DEATH = "Death Cam";
  private static final BufferedImage CAMERA = icon(true, false), ACTIVE_CAMERA = icon(true, true);
  private static final BufferedImage CUBE = icon(false, false), ACTIVE_CUBE = icon(false, true);
  final Rectangle real, pk, death, threeD, split;
  final int right;

  ReplayViewSwitch(int x, int y, int width, int height, boolean paired, boolean show3D) {
    int count = paired && show3D ? 3 : 2;
    int extra = paired ? min(104, width / (count + 1)) : 0;
    if (extra < 58) extra = min(extra, 26);
    int w = max(0, min(104, (width - extra) / count)), h = max(0, min(30, height));
    real = paired ? new Rectangle() : new Rectangle(x, y, w, h);
    pk = paired ? new Rectangle(x, y, w, h) : new Rectangle();
    death = paired ? new Rectangle(x + w, y, w, h) : new Rectangle();
    threeD = show3D ? new Rectangle(x + (count - 1) * w, y, w, h) : new Rectangle();
    split = paired ? new Rectangle(x + count * w, y, extra, h) : new Rectangle();
    right = x + count * w + extra;
  }

  int paint(Graphics2D g, boolean realView, boolean killer, boolean sideBySide,
      boolean overFirst, boolean overDeath, boolean over3D, boolean overSplit) {
    boolean paired = !pk.isEmpty();
    Rectangle first = paired ? pk : real;
    if (first.isEmpty()) return first.y;
    Font font = LABEL;
    int longest = longest(g.getFontMetrics(font), paired);
    if (first.width < longest + 10 || first.height < 23) {
      font = SMALL;
      longest = longest(g.getFontMetrics(font), paired);
    }
    boolean label = first.width >= longest + 6;
    boolean icon = !label || first.width >= longest + 32 && first.height >= 21;
    if (paired) {
      boolean glyph = label && icon;
      String shortDeath = first.width >= g.getFontMetrics(font).stringWidth("Death") + 4 ? "Death" : "D";
      button(g, pk, realView && !sideBySide && killer, overFirst, label ? PK : "PK", font, true, glyph);
      button(g, death, realView && !sideBySide && !killer, overDeath, label ? DEATH : shortDeath, font, true, glyph);
      if (!threeD.isEmpty())
        button(g, threeD, !realView, over3D, label ? THREE_D : "3D", font, true, glyph);
      boolean full = split.width >= g.getFontMetrics(font).stringWidth("Split Screen") + 8;
      boolean compact = split.width < g.getFontMetrics(font).stringWidth("Split") + 6;
      button(g, split, sideBySide, overSplit, full ? "Split Screen" : "Split", font,
          !compact, compact || split.width >= g.getFontMetrics(font).stringWidth("Split Screen") + 28);
    } else {
      button(g, real, realView, overFirst, REAL, font, label, icon);
      button(g, threeD, !realView, over3D, THREE_D, font, label, icon);
    }
    return first.y + first.height;
  }

  private static int longest(FontMetrics metrics, boolean paired) {
    return max(metrics.stringWidth(paired ? DEATH : REAL), metrics.stringWidth(THREE_D));
  }

  private void button(
      Graphics2D target,
      Rectangle box,
      boolean selected,
      boolean hover,
      String text,
      Font font,
      boolean label,
      boolean icon) {
    Graphics2D g = (Graphics2D) target.create(box.x, box.y, box.width, box.height);
    try {
      int w = box.width, h = box.height;
      ReplayFrame.key(g, 0, 0, w, h, selected, hover, false, false);
      g.setFont(font);
      FontMetrics metrics = g.getFontMetrics();
      int content =
          (icon ? 15 : 0) + (icon && label ? 6 : 0) + (label ? metrics.stringWidth(text) : 0);
      int x = (w - content) / 2;
      if (icon) {
        if (box == split) {
          int y = (h - 11) / 2;
          g.setColor(RIM);
          g.fillRect(x, y, 15, 11);
          g.setColor(selected ? LIGHT : TEXT);
          g.drawRect(x + 1, y + 1, 5, 8);
          g.drawRect(x + 8, y + 1, 5, 8);
        } else {
          BufferedImage glyph =
              box == threeD ? (selected ? ACTIVE_CUBE : CUBE) : (selected ? ACTIVE_CAMERA : CAMERA);
          g.drawImage(glyph, x, (h - 13) / 2, null);
        }
        x += 21;
      }
      if (label) {
        int baseline = (h - metrics.getHeight()) / 2 + metrics.getAscent();
        PovHud.text(g, text, x, baseline, selected ? LIGHT : hover ? Color.WHITE : TEXT);
      }
    } finally {
      g.dispose();
    }
  }

  private static BufferedImage icon(boolean real, boolean selected) {
    BufferedImage image = new BufferedImage(15, 14, BufferedImage.TYPE_INT_ARGB_PRE);
    Graphics2D g = image.createGraphics();
    try {
      glyph(g, real, selected);
    } finally {
      g.dispose();
    }
    return image;
  }

  private static void glyph(Graphics2D g, boolean real, boolean selected) {
    Color lit = selected ? LIGHT : TEXT, edge = selected ? GOLD : ReplayProfileCard.LIP;
    g.setColor(Color.BLACK);
    if (real) {
      g.fillRect(0, 2, 11, 10);
      g.fillRect(11, 4, 2, 6);
      g.fillRect(13, 2, 2, 10);
      g.setColor(edge);
      g.fillRect(1, 3, 9, 8);
      g.fillRect(11, 5, 2, 4);
      g.fillRect(13, 4, 1, 6);
      g.setColor(lit);
      g.fillRect(1, 3, 9, 1);
      g.fillRect(1, 4, 1, 6);
      g.setColor(RIM);
      g.fillRect(3, 5, 5, 4);
      g.setColor(selected ? new Color(255, 96, 60) : TEXT);
      g.fillRect(4, 6, 3, 2);
    } else {
      g.fillPolygon(new int[] {0, 7, 15, 15, 7, 0}, new int[] {3, 0, 3, 10, 14, 10}, 6);
      g.setColor(lit);
      g.fillPolygon(new int[] {1, 7, 14, 7}, new int[] {3, 1, 3, 6}, 4);
      g.setColor(edge);
      g.fillPolygon(new int[] {1, 7, 7, 1}, new int[] {4, 7, 12, 9}, 4);
      g.setColor(selected ? SHADE : ReplayProfileCard.SHADOW);
      g.fillPolygon(new int[] {8, 14, 14, 8}, new int[] {7, 4, 9, 12}, 4);
      g.setColor(lit);
      g.drawLine(13, 5, 13, 8);
      g.drawLine(13, 9, 8, 11);
    }
  }
}
