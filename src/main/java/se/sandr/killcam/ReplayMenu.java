package se.sandr.killcam;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Experience;
import net.runelite.api.NPCComposition;
import net.runelite.api.gameval.NpcID;
import net.runelite.client.ui.FontManager;

/** A read-only replica. These rows have no connection to the live game's menu or input. */
final class ReplayMenu {
  static final String TITLE = "Choose Option";
  static final int LINE = 15, TRIM = 22;
  private static final Color FRAME = new Color(0x5d5447);
  private static final Color[] LEVELS = {
      Color.RED, new Color(0xff3000), new Color(0xff7000), new Color(0xffb000), Color.YELLOW,
      new Color(0xc0ff00), new Color(0x80ff00), new Color(0x40ff00), Color.GREEN
  };

  /** Copy only the display metadata. No reference to the game or its menu actions. */
  static final class Npc {
    final String name;
    final int level;

    Npc(String name, int level) {
      this.name = name;
      this.level = level;
    }

    static Npc from(int id, NPCComposition definition) {
      String name = definition.getName();
      if (name == null || name.isBlank() || "null".equalsIgnoreCase(name) || name.length() > 80) name = null;
      int level = definition.getCombatLevel();
      // The unscaled Doom cache entry is below the first playable delve.
      if (id == NpcID.DOM_BOSS && level == 508) level = 558;
      return new Npc(name, level);
    }
  }

  static int combat(ReplayLevels.State s) {
    // Convert SkillTab indices to the order expected by Experience.getCombatLevel.
    return s == null ? 0 : Experience.getCombatLevel(s.base(0), s.base(3), s.base(6), s.base(1),
        s.base(15), s.base(9), s.base(12));
  }

  static Color levelColor(int player, int level) {
    if (player <= 0 && level <= Experience.MAX_COMBAT_LEVEL) return Color.YELLOW;
    int d = player - level;
    return LEVELS[d < -9 ? 0 : d < -6 ? 1 : d < -3 ? 2 : d < 0 ? 3 :
        d > 9 ? 8 : d > 6 ? 7 : d > 3 ? 6 : d > 0 ? 5 : 4];
  }

  static final class Row {
    final String target, suffix;
    final Color targetColor, levelColor;

    Row(String item) {
      target = " " + item;
      targetColor = new Color(0xff9040);
      suffix = "";
      levelColor = Color.WHITE;
    }

    Row(String name, boolean npc, int level, int player) {
      target = " " + name;
      targetColor = npc ? Color.YELLOW : Color.WHITE;
      suffix = level > 0 ? "  (level-" + level + ")" : "";
      levelColor = levelColor(player, level);
    }
  }

  private static final String EXAMINE = "Examine";
  final List<Row> rows = new ArrayList<>();
  private final int player;
  private final ReplayMenuFont font;
  private final Map<String, BufferedImage> labels = new HashMap<>();
  private int width;

  ReplayMenu(int player, ReplayMenuFont font) {
    this.player = player;
    this.font = font;
  }

  void add(int model, String name, int level) {
    if (name == null) name = model < 0 ? "Player" : "NPC #" + model;
    rows.add(new Row(name, model >= 0, level, player));
  }

  void item(String label) { rows.add(new Row(label)); }

  static int pageSize(int height) { return Math.max(1, (height - TRIM) / LINE); }

  void paint(Graphics2D graphics, Rectangle area, int x, int y, Point pointer, int first, Rectangle bounds) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
      g.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
      FontMetrics metrics = g.getFontMetrics();
      if (width == 0) {
        width = measure(metrics, TITLE);
        int verb = measure(metrics, EXAMINE);
        for (Row row : rows) width = Math.max(width, verb + measure(metrics, row.target) + measure(metrics, row.suffix));
        width += 8;
      }
      int count = Math.min(pageSize(area.height), rows.size());
      first = Math.min(first, rows.size() - count);
      int w = Math.min(area.width, width), h = Math.min(area.height, TRIM + count * LINE);
      int left = Math.max(area.x, Math.min(x - w / 2, area.x + area.width - w));
      int top = Math.max(area.y, Math.min(y, area.y + area.height - h));
      bounds.setBounds(left, top, w, h);
      g.translate(left, top);
      g.clipRect(0, 0, w, h);
      g.setColor(FRAME);
      g.fillRect(0, 0, w, h);
      g.setColor(Color.BLACK);
      g.fillRect(1, 1, w - 2, 16);
      g.drawRect(1, 18, w - 3, h - 20);
      g.setColor(FRAME);
      text(g, TITLE, 3, 14, FRAME);
      if (count < rows.size()) {
        g.setColor(Color.WHITE);
        String counter = (first + 1) + "-" + (first + count) + "/" + rows.size();
        g.drawString(counter, w - 4 - metrics.stringWidth(counter), 16);
      }
      g.clipRect(2, 19, w - 4, h - 21);
      for (int i = 0; i < count; i++) {
        Row row = rows.get(first + i);
        int baseline = 31 + LINE * i;
        boolean hover = pointer != null && bounds.contains(pointer)
            && pointer.y > top + baseline - 13 && pointer.y < top + baseline + 3;
        int next = text(g, EXAMINE, 3, baseline, hover ? Color.YELLOW : Color.WHITE);
        next = text(g, row.target, next, baseline, row.targetColor);
        text(g, row.suffix, next, baseline, row.levelColor);
      }
    } finally {
      g.dispose();
    }
  }

  private int measure(FontMetrics metrics, String part) {
    return font == null ? metrics.stringWidth(part) : font.width(part);
  }

  private int text(Graphics2D g, String part, int x, int baseline, Color color) {
    if (part.isEmpty()) return x;
    boolean shadow = color != FRAME;
    if (font != null) {
      String key = color.getRGB() + ":" + part;
      var image = labels.computeIfAbsent(key, k -> font.label(part, color.getRGB(), shadow));
      g.drawImage(image, x, baseline - font.ascent, null);
      return x + image.getWidth() - 1;
    }
    // RuneLite's bundled font also works in previews and while the game cache is loading.
    if (shadow) {
      g.setColor(Color.BLACK);
      g.drawString(part, x + 1, baseline + 3);
    }
    g.setColor(color);
    g.drawString(part, x, baseline + 2);
    return x + g.getFontMetrics().stringWidth(part);
  }
}
