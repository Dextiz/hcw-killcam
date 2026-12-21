package se.sandr.killcam;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.gameval.SpriteID.Wornicons;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.ui.FontManager;

/** One read-only snapshot for the character whose perspective is being replayed. */
final class ReplayItemPanel {
  static final int TAB_SIZE = 34;
  private static final Color STONE = new Color(65, 55, 43), EDGE = new Color(33, 28, 22);
  private static final Color LIP = new Color(154, 142, 113), SHADE = new Color(85, 76, 61);
  private static final Color GOLD = new Color(255, 188, 64);
  private static final int[] SLOTS = {
      Wornicons.HEAD, Wornicons.CAPE, Wornicons.NECK, Wornicons.AMMUNITION, Wornicons.WEAPON,
      Wornicons.TORSO, Wornicons.SHIELD, Wornicons.LEGS, Wornicons.HANDS, Wornicons.FEET, Wornicons.RING
  };
  private static final int[] X = {98, 56, 98, 140, 42, 98, 154, 98, 42, 98, 154};
  private static final int[] Y = {26, 65, 65, 65, 104, 104, 104, 143, 182, 182, 182};

  final Rectangle bag = new Rectangle(), worn = new Rectangle(), panel = new Rectangle();
  private final ReplayItems.Stack[] inventory, equipment;
  private final boolean partial;
  private final BufferedImage[] icons = new BufferedImage[ReplayItems.CAPACITY + SLOTS.length];
  private final BufferedImage[] empty = new BufferedImage[SLOTS.length];
  final Rectangle stats = new Rectangle();
  private final SkillTab skills = new SkillTab();
  private final ReplayLevels levels;
  private BufferedImage backpack, helmet, tile, chart;
  int time;
  private Runnable load;
  private int selected, loadedBag, loadedGear;

  ReplayItemPanel(ReplayClip clip) {
    levels = clip.levels;
    inventory = clip.items == null ? null : clip.items.inventory;
    partial = clip.items == null || clip.items.equipment == null;
    equipment = partial ? visibleGear(clip) : clip.items.equipment;
  }

  static ReplayItems.Stack[] visibleGear(ReplayClip clip) {
    var slots = new ReplayItems.Stack[SLOTS.length];
    if (clip.frames.isEmpty()) return slots;
    var frame = clip.frames.get(clip.frameAt(clip.eventTime() - 1));
    int[] look = clip.looks.get(frame.look).slots;
    for (int i = 0; i < slots.length; i++) {
      int slot = ReplayItems.WORN[i];
      // The old appearance model has no ring or ammunition container.
      if (slot >= 12 || slot >= look.length) continue;
      int id = look[slot] - PlayerComposition.ITEM_OFFSET;
      if (id >= 0 && id <= ReplayItems.MAX_ID) slots[i] = new ReplayItems.Stack(id, 1);
    }
    return slots;
  }

  void configure(SpriteManager sprites, Runnable load) {
    backpack = sprites.getSprite(SpriteID.SideIcons.INVENTORY, 0);
    chart = sprites.getSprite(SpriteID.SideIcons.STATS, 0);
    helmet = sprites.getSprite(SpriteID.SideIcons.EQUIPMENT, 0);
    this.load = load;
    if (selected != 0) load.run();
  }

  // Client thread, a few icons per tick, never during ordinary recording or frame rendering.
  boolean loadBatch(SpriteManager sprites, ItemManager items, int itemCount) {
    if (selected == 0) return true;
    if (selected == 3) return skills.load(sprites);
    boolean gear = selected == 2;
    var stacks = gear ? equipment : inventory;
    if (stacks == null) return true;
    if (gear && tile == null) tile = sprites.getSprite(SpriteID.Miscgraphics.EQUIPMENT_SLOT_TILE, 0);
    int index = gear ? loadedGear : loadedBag;
    for (int left = 5; index < stacks.length && left > 0; index++, left--) {
      var stack = stacks[index];
      if (stack != null && stack.id < itemCount) {
        icons[(gear ? ReplayItems.CAPACITY : 0) + index] =
            items.getImage(stack.id, stack.quantity, stack.quantity > 1);
      } else if (gear && stack == null) empty[index] = sprites.getSprite(SLOTS[index], 0);
    }
    if (gear) loadedGear = index;
    else loadedBag = index;
    return index == stacks.length;
  }

  void toggle(boolean gear) {
    select(gear ? 2 : 1);
  }

  void select(int tab) {
    if (tab == 3 && levels.empty()) return;
    selected = selected == tab ? 0 : tab;
    panel.setBounds(0, 0, 0, 0);
    if (selected != 0 && load != null) load.run();
  }

  boolean showInsteadOfCard(int width) { return selected == 3 && width < 399; }

  void clearBounds() {
    bag.setBounds(0, 0, 0, 0);
    stats.setBounds(0, 0, 0, 0);
    worn.setBounds(0, 0, 0, 0);
    panel.setBounds(0, 0, 0, 0);
  }

  void paint(Graphics2D graphics, int x, int y, int width, int bottom, int helpX, int hoverX, int hoverY) {
    int side = Math.min(TAB_SIZE, Math.min((bottom-y-4)/3, width/2-x-2));
    if (side < 16) {
      x = 5;
      side = Math.min(28,(bottom-y-4)/3);
    }
    if (side < 12) return;
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    bag.setBounds(x, y, side, side);
    worn.setBounds(x, y + side + 2, side, side);
    tab(g, bag, backpack, selected == 1, bag.contains(hoverX, hoverY), "I");
    tab(g, worn, helmet, selected == 2, worn.contains(hoverX, hoverY), "E");
    stats.setBounds(x,y+2*(side+2),side,side);
    tab(g,stats,chart,selected==3,stats.contains(hoverX,hoverY),"S");
    if (levels.empty()) {
      g.setColor(new Color(0,0,0,135));
      g.fill(stats);
    }
    if (stats.contains(hoverX,hoverY) && selected == 0) {
      String tip = levels.empty() ? "Stats unavailable for this replay" : "Stats";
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
      int h = selected == 3 ? 266 : gear ? (partial ? 226 : 210) : inventory == null ? 44 : 266;
      double beside = Math.min((helpX - left - 2) / 196., (bottom - 5.) / h);
      double below = Math.min((width - left - 5) / 196., (bottom - 46.) / h);
      int top = beside >= below ? 5 : 46;
      double scale = Math.min(1., Math.max(beside, below));
      if (showInsteadOfCard(width)) {
        top = Math.max(y, 4);
        scale = Math.min(1., Math.min((width-left-4.)/196, (bottom-top)/266.));
      }
      if (scale >= .3) {
        panel.setBounds(left, Math.max(top, Math.min(y, bottom - (int) Math.ceil(h * scale))),
            (int) Math.ceil(196 * scale), (int) Math.ceil(h * scale));
        g.translate(panel.x, panel.y);
        g.scale(scale, scale);
        box(g, 0, 0, 196, h, STONE, LIP);
        if (selected == 3) {
          var state = levels.at(time);
          if (state != null) g.drawImage(skills.draw(state),0,0,null);
          else label(g,"Stats unavailable here",135);
        } else if (gear) drawEquipment(g);
        else if (inventory == null) label(g, "Inventory not recorded", 27);
        else for (int i = 0; i < inventory.length; i++)
          icon(g, icons[i], 35 + (i % 4) * 42, 25 + (i / 4) * 36, 36, 32);
      }
    }
    g.dispose();
  }

  private void drawEquipment(Graphics2D g) {
    g.setColor(EDGE);
    g.fillRect(40, 102, 116, 5);
    for (int x : new int[]{40, 96, 152}) g.fillRect(x, x == 96 ? 26 : 104, 5, x == 96 ? 156 : 78);
    for (int i = 0; i < SLOTS.length; i++) {
      int x = X[i], y = Y[i];
      if (tile == null) box(g, x - 18, y - 18, 36, 36, SHADE, LIP);
      else icon(g, tile, x, y, 36, 36);
      boolean unknown = partial && (i == 3 || i == 10);
      if (unknown) {
        g.setColor(LIP);
        g.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
        g.drawString("?", x - 4, y + 5);
      } else icon(g, equipment[i] == null ? empty[i] : icons[ReplayItems.CAPACITY + i], x, y, 36, 32);
    }
    if (partial) label(g, "Visible gear only", 218);
  }

  private static void label(Graphics2D g, String text, int y) {
    g.setFont(FontManager.getRunescapeSmallFont().deriveFont(16f));
    int x = (196 - g.getFontMetrics().stringWidth(text)) / 2;
    g.setColor(Color.BLACK);
    g.drawString(text, x + 1, y + 1);
    g.setColor(GOLD);
    g.drawString(text, x, y);
  }

  static void tab(Graphics2D g, Rectangle r, BufferedImage image, boolean active, boolean hover, String fallback) {
    box(g, r.x, r.y, r.width, r.height, active ? new Color(112, 52, 31) : hover ? SHADE : STONE,
        active || hover ? GOLD : LIP);
    if (image != null) icon(g, image, r.x + r.width / 2, r.y + r.height / 2, r.width - 6, r.height - 6);
    else {
      g.setColor(GOLD);
      g.setFont(FontManager.getRunescapeBoldFont().deriveFont(16f));
      g.drawString(fallback, r.x + (r.width - g.getFontMetrics().stringWidth(fallback)) / 2, r.y + r.height / 2 + 5);
    }
  }

  private static void icon(Graphics2D g, BufferedImage image, int x, int y, int w, int h) {
    if (image == null) return;
    double scale = Math.min(1., Math.min((double) w / image.getWidth(), (double) h / image.getHeight()));
    int width = (int) Math.round(image.getWidth() * scale), height = (int) Math.round(image.getHeight() * scale);
    g.drawImage(image, x - width / 2, y - height / 2, width, height, null);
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
