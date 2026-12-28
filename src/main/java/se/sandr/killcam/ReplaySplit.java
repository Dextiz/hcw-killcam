package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.PovProjection.FIXED_HEIGHT;
import static se.sandr.killcam.PovProjection.FIXED_WIDTH;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import net.runelite.client.ui.FontManager;

final class ReplaySplit {
  private static final Font LABEL = FontManager.getRunescapeBoldFont().deriveFont(16f);
  private static final Font SMALL = LABEL.deriveFont(12f);
  static final int WIDTH = FIXED_WIDTH * 2 + 12, HEIGHT = FIXED_HEIGHT + 106;
  final Rectangle controls;
  private final int width, gap, top, caption, room;

  static int panelWidth(int width) {
    return max(0, (width - (width >= 480 ? 12 : 6)) / 2);
  }

  static int heightFor(int width) {
    int viewport = (int) round(panelWidth(width) * (double) FIXED_HEIGHT / FIXED_WIDTH);
    return viewport + (width >= 480 ? 106 : 86);
  }

  static Rectangle bounds(Rectangle canvas, double area) {
    int low = min(ReplayWindow.MIN_DRAG_WIDTH, canvas.width), high = canvas.width;
    double budget = (double) canvas.width * canvas.height * min(100, area) / 100;
    if (area <= 0) budget = max(WIDTH * HEIGHT, .65 * canvas.width * canvas.height);
    while (low < high) {
      int mid = (low + high + 1) >>> 1, h = heightFor(mid);
      if (h <= canvas.height && (double) mid * h <= budget) low = mid;
      else high = mid - 1;
    }
    return new Rectangle(canvas.x + canvas.width - low, canvas.y, low, min(canvas.height, heightFor(low)));
  }

  ReplaySplit(int width, int height) {
    this.width = width;
    gap = width >= 480 ? 4 : 2;
    int margin = min(2 * gap, height / 24);
    int bar = min(width >= 480 ? 36 : 28, height / 5);
    controls = new Rectangle(margin, height - margin - bar, max(0, width - 2 * margin), bar);
    top = min(34, height / 3);
    caption = height >= 200 ? 22 : height >= 110 ? 16 : 0;
    room = max(0, controls.y - gap - top - caption - 2);
  }

  Rectangle pane(boolean pk, int w, int h) {
    int cell = panelWidth(width), x = pk ? gap : width - gap - cell;
    double fit = min(cell / (double) w, room / (double) h);
    int pw = (int) round(w * fit), ph = (int) round(h * fit);
    return new Rectangle(x + (cell - pw) / 2, top + caption + 2 + (room - ph) / 2, pw, ph);
  }

  void caption(Graphics2D g, boolean pk, String name, int hp, int maxHp) {
    int cell = panelWidth(width), x = pk ? gap : width - gap - cell;
    if (caption == 0 || cell < 48) return;
    ReplayFrame.crisp(g);
    ReplayFrame.panel(g, x, top, cell, caption);
    g.setFont(caption >= 20 && cell >= 210 ? LABEL : SMALL);
    var fm = g.getFontMetrics();
    boolean compact = cell < 150;
    int pad = cell < 100 ? 4 : 8, room = cell - 2 * pad - 4;
    String role = (pk ? "PK" : "Death") + (compact ? "" : " Cam");
    String health = "";
    if (hp >= 0 && maxHp > 0) {
      health = compact ? hp + " HP" : hp + " / " + maxHp + " HP";
      if (fm.stringWidth(role) + fm.stringWidth(health) > room) health = Integer.toString(hp);
      if (fm.stringWidth(role) + fm.stringWidth(health) > room) role = pk ? "PK" : "D";
    }
    String label = compact ? role : role + "  ·  " + name;
    if (fm.stringWidth(label) + fm.stringWidth(health) > room) label = role;
    int y = top + (caption - fm.getHeight()) / 2 + fm.getAscent();
    if (fm.stringWidth(label) + fm.stringWidth(health) <= room)
      PovHud.text(g, label, x + pad, y, ReplayFrame.LIGHT);
    if (!health.isEmpty())
      PovHud.text(g, health, x + cell - fm.stringWidth(health) - pad, y, ReplayFrame.IVORY);
  }
}
