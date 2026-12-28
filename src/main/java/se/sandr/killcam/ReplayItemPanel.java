package se.sandr.killcam;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.gameval.SpriteID.Wornicons;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.ui.FontManager;

final class ReplayItemPanel {
  static final int TAB_SIZE = 34;
  private static final int IMAGE_LIMIT = 192;
  private static final Color STONE = new Color(65, 55, 43), EDGE = new Color(33, 28, 22);
  private static final Color LIP = new Color(154, 142, 113), SHADE = new Color(85, 76, 61);
  private static final Color GOLD = new Color(255, 188, 64);
  static final int[] SLOTS = {
      Wornicons.HEAD, Wornicons.CAPE, Wornicons.NECK, Wornicons.AMMUNITION, Wornicons.WEAPON,
      Wornicons.TORSO, Wornicons.SHIELD, Wornicons.LEGS, Wornicons.HANDS, Wornicons.FEET, Wornicons.RING
  };
  static final int[] X = {98, 56, 98, 140, 42, 98, 154, 98, 42, 98, 154};
  static final int[] Y = {26, 65, 65, 65, 104, 104, 104, 143, 182, 182, 182};

  final Rectangle bag = new Rectangle(), worn = new Rectangle(), panel = new Rectangle();
  private final int[] inventory;
  private int[] equipment;
  private int appearance = -2;
  private final boolean partial;
  private final BufferedImage[] icons = new BufferedImage[ReplayItems.CAPACITY];
  private final LinkedHashMap<Long, BufferedImage> images = new LinkedHashMap<>(32, .75f, true);
  private int[] shown;
  private boolean queued, tileRequested;
  final Rectangle stats = new Rectangle();
  private final Rectangle[] tabs = {bag, worn, stats};
  private final BufferedImage[] tabIcons = new BufferedImage[3];
  private static final int[] TAB_SPRITES = {SpriteID.SideIcons.INVENTORY,
      SpriteID.SideIcons.EQUIPMENT, SpriteID.SideIcons.STATS};
  private static final String[] TAB_NAMES = {"I", "E", "S"};
  private final SkillTab skills = new SkillTab();
  private final ReplayClip clip;
  private BufferedImage tile;
  int time;
  private Runnable load;
  private int selected;

  ReplayItemPanel(ReplayClip clip) {
    this.clip = clip;
    var items = clip.items;
    inventory = snapshot(items == null ? null : items.inventory);
    partial = items == null || items.equipment == null;
    if (!partial) equipment = snapshot(items.equipment);
  }

  private static int[] snapshot(ReplayItems.Stack[] slots) {
    return slots == null ? null : PovCapture.slots(new int[slots.length * 2], slots);
  }

  static ReplayItems.Stack[] visibleGear(ReplayClip clip) {
    return visibleGear(clip, clip.eventTime() - 1);
  }

  private static ReplayItems.Stack[] visibleGear(ReplayClip clip, int time) {
    var slots = new ReplayItems.Stack[SLOTS.length];
    if (clip.frames.isEmpty()) return slots;
    var frame = clip.frames.get(clip.frameAt(time));
    if (frame.look < 0 || frame.look >= clip.looks.size()) return slots;
    int[] look = clip.looks.get(frame.look).slots;
    for (int i = 0; i < slots.length; i++) {
      int slot = ReplayItems.WORN[i];
      if (slot >= 12 || slot >= look.length) continue;
      int id = look[slot] - PlayerComposition.ITEM_OFFSET;
      if (id >= 0 && id <= ReplayItems.MAX_ID) slots[i] = new ReplayItems.Stack(id, 1);
    }
    return slots;
  }

  void configure(SpriteManager sprites, Runnable load) {
    configureIcons(id -> sprites.getSprite(id, 0), load);
  }

  private static BufferedImage safeSprite(IntFunction<BufferedImage> source, int id) {
    try {
      return source.apply(id);
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  void configureIcons(IntFunction<BufferedImage> sprite, Runnable load) {
    for (int i = 0; i < tabs.length; i++) tabIcons[i] = safeSprite(sprite, TAB_SPRITES[i]);
    this.load = load;
    if (selected != 0) requestLoad();
  }

  private void requestLoad() {
    if (load == null || queued) return;
    queued = true;
    load.run();
  }

  private void followTime() {
    if (selected != 1 && selected != 2) return;
    boolean gear = selected == 2;
    int channel = gear ? PovTrack.GEAR : PovTrack.BAG;
    int[] row = clip.pov == null ? PovTrack.NONE : clip.pov.at(channel, time);
    if (row.length != PovTrack.WIDTHS[channel]) {
      if (gear && partial) {
        int look = clip.frames.isEmpty() ? -1 : clip.frames.get(clip.frameAt(time)).look;
        if (look != appearance) {
          appearance = look;
          equipment = snapshot(visibleGear(clip, time));
        }
      }
      row = gear ? equipment : inventory;
    }
    if (shown == row) return;
    shown = row;
    if (shown == null) return;
    boolean missing = gear && !tileRequested;
    for (int i = 0; i < shown.length / 2; i++) {
      long key = key(i);
      icons[i] = key == 0 ? null : images.get(key);
      if (key != 0 && icons[i] == null && !images.containsKey(key)) missing = true;
    }
    if (missing) requestLoad();
  }

  private long key(int i) {
    int id = shown[2 * i], count = shown[2 * i + 1];
    if (count > 0) return PovHud.key(id, count);
    return selected == 2 ? -SLOTS[i] : 0;
  }

  boolean loadBatch(SpriteManager sprites, ItemManager items, int itemCount) {
    if (selected == 3) {
      if (!skills.load(sprites)) return false;
      queued = false;
      return true;
    }
    return loadIcons(id -> sprites.getSprite(id, 0),
        (id, count) -> items.getImage(id, count, count > 1), itemCount);
  }

  boolean loadIcons(IntFunction<BufferedImage> sprite, BiFunction<Integer, Integer, BufferedImage> item,
      int itemCount) {
    if (selected == 2 && !tileRequested) {
      tileRequested = true;
      tile = safeSprite(sprite, SpriteID.Miscgraphics.EQUIPMENT_SLOT_TILE);
    }
    if (selected != 0 && shown != null) {
      int left = 5;
      for (int i = 0; i < shown.length / 2; i++) {
        long key = key(i);
        if (key == 0 || icons[i] != null) continue;
        if (!images.containsKey(key)) {
          if (left-- == 0) return false;
          int id = shown[2 * i];
          BufferedImage image = null;
          try {
            if (key < 0) image = sprite.apply((int) -key);
            else if (id < itemCount) image = item.apply(id, shown[2 * i + 1]);
          } catch (RuntimeException unavailable) {
          }
          if (images.size() >= IMAGE_LIMIT) images.remove(images.keySet().iterator().next());
          images.put(key, image);
        }
        icons[i] = images.get(key);
      }
    }
    queued = false;
    return true;
  }

  void toggle(boolean gear) {
    select(gear ? 2 : 1);
  }

  void select(int tab) {
    if (tab == 3 && clip.levels.empty()) return;
    selected = selected == tab ? 0 : tab;
    panel.setBounds(0, 0, 0, 0);
    shown = null;
    if (selected == 3) requestLoad();
    else followTime();
  }

  boolean showInsteadOfCard(int width) { return selected == 3 && width < 399; }

  void clearBounds() {
    for (Rectangle tab : tabs) tab.setBounds(0, 0, 0, 0);
    panel.setBounds(0, 0, 0, 0);
  }

  int tabAt(int x, int y) {
    for (int i = 0; i < tabs.length; i++) if (tabs[i].contains(x, y)) return i + 1;
    return 0;
  }

  void paint(Graphics2D graphics, int x, int y, int width, int bottom, int helpX, int hoverX, int hoverY) {
    paint(graphics, x, y, width, bottom, helpX, 0, hoverX, hoverY);
  }

  void paint(Graphics2D graphics, int x, int y, int width, int bottom, int helpX, int headerEnd,
      int hoverX, int hoverY) {
    int side = Math.min(TAB_SIZE, Math.min((bottom-y-4)/3, width/2-x-2));
    if (side < 16) {
      x = 5;
      side = Math.min(28,(bottom-y-4)/3);
    }
    if (side < 12) return;
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    for (int i = 0; i < tabs.length; i++) {
      Rectangle rectangle = tabs[i];
      rectangle.setBounds(x, y + i * (side + 2), side, side);
      tab(g, rectangle, tabIcons[i], selected == i + 1, rectangle.contains(hoverX, hoverY), TAB_NAMES[i]);
    }
    if (clip.levels.empty()) {
      g.setColor(new Color(0,0,0,135));
      g.fill(stats);
    }
    if (stats.contains(hoverX,hoverY) && selected == 0) {
      String tip = clip.levels.empty() ? "Stats unavailable for this replay" : "Stats";
      g.setFont(FontManager.getRunescapeSmallFont());
      int w = g.getFontMetrics().stringWidth(tip)+10;
      int tx = Math.max(2,Math.min(x+side+2,width-w-2));
      g.setColor(Color.BLACK);
      g.fillRect(tx,stats.y,w,18);
      g.setColor(GOLD);
      g.drawString(tip,tx+5,stats.y+13);
    }
    if (selected != 0) {
      int left = x + side + 3;
      boolean gear = selected == 2;
      followTime();
      boolean fallback = shown != null && (gear ? shown == equipment : selected == 1 && shown == inventory);
      boolean limited = gear && partial && fallback;
      int h = selected == 3 ? 266 : gear ? 210 : shown == null ? 44 : 266;
      if (fallback) h += 16;
      double beside = Math.min((helpX - left - 2) / 196., (bottom - 5.) / h);
      double below = Math.min((width - left - 5) / 196., (bottom - 46.) / h);
      int top = beside >= below ? 5 : 46;
      double scale = Math.min(1., Math.max(beside, below));
      if (showInsteadOfCard(width) || left < headerEnd && top < y && h * scale > bottom - y) {
        top = Math.max(y, 4);
        scale = Math.min(1., Math.min((width-left-4.)/196, (bottom-top)/(double)h));
      }
      if (scale < .3) {
        compact(g, left, y, width - left - 4, bottom - y);
      } else {
        panel.setBounds(left, Math.max(top, Math.min(y, bottom - (int) Math.ceil(h * scale))),
            (int) Math.ceil(196 * scale), (int) Math.ceil(h * scale));
        g.translate(panel.x, panel.y);
        g.scale(scale, scale);
        box(g, 0, 0, 196, h, STONE, LIP);
        if (selected == 3) {
          var state = clip.displayLevels(time);
          if (state != null) g.drawImage(skills.draw(state),0,0,null);
          else label(g,"Stats unavailable here",135);
        } else if (gear) drawEquipment(g, limited);
        else if (shown == null) label(g, "Inventory not recorded", 27);
        else for (int i = 0; i < shown.length / 2; i++)
          PovPaint.fitCentered(g, icons[i], 35 + (i % 4) * 42, 25 + (i / 4) * 36, 36, 32);
        if (fallback && !limited) label(g, "Event snapshot", h - 8);
      }
    }
    g.dispose();
  }

  private void compact(Graphics2D g, int x, int y, int width, int height) {
    int w = Math.min(width, 196), h = Math.min(height, 58);
    if (w < 48 || h < 32) return;
    panel.setBounds(x, y, w, h);
    box(g, x, y, w, h, STONE, LIP);
    g.setFont(FontManager.getRunescapeSmallFont());
    int center = x + w / 2;
    if (selected == 3) {
      var state = clip.displayLevels(time);
      if (state == null) {
        centered(g, "Stats unavailable here", center, y + h / 2 + 4);
        return;
      }
      if (h >= 48) {
        centered(g, "HP " + state.current(1) + "/" + state.base(1)
            + "    Prayer " + state.current(12) + "/" + state.base(12), center, y + 15);
      }
      centered(g, "Total level: " + state.total, center, y + h - 21);
      centered(g, "Drag corner for all stats", center, y + h - 7);
    } else {
      centered(g, "Drag corner", center, y + h / 2 - 3);
      centered(g, "to enlarge", center, y + h / 2 + 10);
    }
  }

  private static void centered(Graphics2D g, String text, int x, int y) {
    PovHud.text(g, text, x - g.getFontMetrics().stringWidth(text) / 2, y, GOLD);
  }

  private void drawEquipment(Graphics2D g, boolean limited) {
    g.setColor(EDGE);
    g.fillRect(40, 102, 116, 5);
    for (int x : new int[]{40, 96, 152}) g.fillRect(x, x == 96 ? 26 : 104, 5, x == 96 ? 156 : 78);
    for (int i = 0; i < SLOTS.length; i++) {
      int x = X[i], y = Y[i];
      if (tile == null) box(g, x - 18, y - 18, 36, 36, SHADE, LIP);
      else PovPaint.fitCentered(g, tile, x, y, 36, 36);
      boolean unknown = limited && (i == 3 || i == 10);
      if (unknown) {
        g.setColor(LIP);
        g.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
        g.drawString("?", x - 4, y + 5);
      } else PovPaint.fitCentered(g, icons[i], x, y, 36, 32);
    }
    if (limited) label(g, "Visible gear only", 218);
  }

  private static void label(Graphics2D g, String text, int y) {
    g.setFont(FontManager.getRunescapeSmallFont().deriveFont(16f));
    int x = (196 - g.getFontMetrics().stringWidth(text)) / 2;
    PovHud.text(g, text, x, y, GOLD);
  }

  static void tab(Graphics2D g, Rectangle r, BufferedImage image, boolean active, boolean hover, String fallback) {
    box(g, r.x, r.y, r.width, r.height, active ? new Color(112, 52, 31) : hover ? SHADE : STONE,
        active || hover ? GOLD : LIP);
    if (image != null) PovPaint.fitCentered(g, image, r.x + r.width / 2, r.y + r.height / 2, r.width - 6, r.height - 6);
    else {
      g.setColor(GOLD);
      g.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
      g.drawString(fallback, r.x + (r.width - g.getFontMetrics().stringWidth(fallback)) / 2, r.y + r.height / 2 + 5);
    }
  }

  private static void box(Graphics2D g, int x, int y, int w, int h, Color fill, Color light) {
    g.setColor(EDGE);
    g.fillRect(x, y, w, h);
    g.setColor(light);
    g.drawRect(x + 1, y + 1, w - 3, h - 3);
    g.setColor(SHADE);
    g.drawRect(x + 2, y + 2, w - 5, h - 5);
    g.setColor(fill);
    g.fillRect(x + 4, y + 4, w - 8, h - 8);
  }
}
