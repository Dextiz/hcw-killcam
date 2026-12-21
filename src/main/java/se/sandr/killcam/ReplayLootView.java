package se.sandr.killcam;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.runelite.client.ui.FontManager;

/** Projected ground piles travel with the exact frame that was painted, including while seeking. */
final class ReplayLootView {
  static final class Item {
    final String label;
    final int mesh;

    Item(ReplayLoot.Drop d, String name, int variant) {
      if (name == null || name.isBlank() || "null".equalsIgnoreCase(name) || name.length() > 80)
        name = "Item #" + d.id;
      label = d.amount == 1 ? name : name + " (" + String.format(Locale.ROOT, "%,d", d.amount) + ")";
      mesh = ReplayMeshId.LOOT.key(variant);
    }
  }

  private static final class Marker {
    final Rectangle label = new Rectangle();
    int tile, cx, cy;
    float x, y;
    Item item;
  }

  private final List<Marker> markers = new ArrayList<>();
  private final Rectangle[] occupied = new Rectangle[128];
  private int size;

  void clear() {
    for (int i = 0; i < size; i++) markers.get(i).item = null;
    size = 0;
  }

  void add(Item item, int tile, float x, float y) {
    if (size == markers.size()) markers.add(new Marker());
    Marker m = markers.get(size++);
    m.item = item;
    m.tile = tile;
    m.x = x;
    m.y = y;
    m.label.setBounds(0, 0, 0, 0);
  }

  void paint(Graphics2D graphics, int width, int height) {
    if (size == 0) return;
    Graphics2D g = (Graphics2D)graphics.create(2, 2, width, height);
    try {
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      Font font = FontManager.getRunescapeSmallFont().deriveFont(12f);
      g.setFont(font);
      FontMetrics fm = g.getFontMetrics();
      int tile = -1, baseline = 0, placed = 0;
      // Keep overlays readable on a busy tile. Examine always lists the entire pile.
      for (int i = 0; i < size; i++) {
        Marker m = markers.get(i);
        m.cx = Math.round(m.x * width / ReplayWindow.WIDTH);
        m.cy = Math.round(m.y * height / ReplayWindow.HEIGHT);
        m.label.setBounds(0, 0, 0, 0);
        if (placed >= occupied.length) continue;
        if (m.tile != tile) {
          tile = m.tile;
          baseline = m.cy - 6;
        }
        if (baseline < 11) continue;
        String label = m.item.label;
        int w = fm.stringWidth(label);
        int x = Math.max(1, Math.min(m.cx - w / 2, width - w - 2));
        int y = baseline;
        // Bound the search to painted labels and don't float a pile over a distant tile.
        int top = Math.max(11, baseline - 24);
        for (int j = 0; j < placed && y >= top; j++) {
          Rectangle r = occupied[j];
          if (r.intersects(x, y - 10, w + 2, 12)) {
            y = r.y - 2;
            j = -1;
          }
        }
        if (y < top) {
          baseline = 0;
          continue;
        }
        m.label.setBounds(x, y - 10, w + 2, 12);
        g.setColor(Color.BLACK);
        g.drawString(label, x + 1, y + 1);
        g.setColor(Color.WHITE);
        g.drawString(label, x, y);
        baseline = y - 12;
        occupied[placed++] = m.label;
      }
    } finally {
      g.dispose();
    }
  }

  void examine(ReplayMenu menu, int x, int y, int actorTile) {
    int tile = actorTile, nearest = 14 * 14;
    for (int i = 0; i < size; i++) {
      Marker m = markers.get(i);
      if (m.label.contains(x, y)) {
        tile = m.tile;
        break;
      }
      int dx = x - m.cx, dy = y - m.cy;
      if (actorTile < 0 && dx * dx + dy * dy < nearest) {
        nearest = dx * dx + dy * dy;
        tile = m.tile;
      }
    }
    for (int i = 0; i < size; i++) {
      Marker m = markers.get(i);
      if (m.tile == tile) menu.item(m.item.label);
    }
  }
}
