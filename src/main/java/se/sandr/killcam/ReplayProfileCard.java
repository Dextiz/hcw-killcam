package se.sandr.killcam;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import net.runelite.api.gameval.SpriteID.SideIcons;
import net.runelite.client.game.*;
import static java.lang.Math.*;
import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.PovTrack.*;

final class ReplayProfileCard {
  static final Color STONE = new Color(46, 40, 35), LIP = new Color(157, 125, 77), SHADOW = new Color(20, 17, 15);
  static final Color GOLD = new Color(0xe4ac4d), IVORY = new Color(0xf6e6c6), LIGHT = new Color(0xffdf8d),
      BRONZE = new Color(0x5b4123), HOVER = new Color(0x554937), RED = new Color(0x802f20);
  private static final Color SLATE = new Color(0x514c43), EDGE = new Color(0x817861);
  private static final int[] TABS = {SideIcons.INVENTORY, SideIcons.EQUIPMENT, SideIcons.STATS};
  private static final int[][] WORN = PovLabels.positions("worn-centers", 11);
  private static final int[] BUTTONS = {675,1090,912,1343};
  private static final String[] LABELS = {"Highest Stat", "Highest KC", "Bank Value"};
  private final Rectangle area = new Rectangle(), tabs = new Rectangle(), panel = new Rectangle();
  final ReplayClip clip;
  final BufferedImage[] icons = new BufferedImage[3];
  final Map<Integer, BufferedImage> art = new LinkedHashMap<>();
  private final ArrayDeque<Integer> queue = new ArrayDeque<>();
  private int pixels, retries;
  final SkillTab skills = new SkillTab();
  final Map<Long, BufferedImage> stacks = new LinkedHashMap<>();
  private final Map<Long, BufferedImage> counts = new LinkedHashMap<>();
  private Iterator<Map.Entry<Long, BufferedImage>> pending;
  private final int[][] items = new int[2][];
  final Map<Integer, String> itemNames = new HashMap<>();
  private final String[] values, hints = LABELS.clone();
  private int tab;
  boolean open = true, minimized = true;

  ReplayProfileCard(ReplayClip clip) {
    this.clip = clip;
    reserve(TABS);
    reserve(897,820,821,822,823,824,825,826,827,170,172,173);
    reserve(BUTTONS);
    if (!clip.levels.empty()) {
      reserve(187,188,189,190,191);
      for (var skill : SkillTab.ORDER) reserve(skill.getSpriteId());
    }
    ReplayStats stats = clip.stats;
    String kills = stats == null || stats.kc <= 0 ? "-" : stats.kc + " KC";
    values = new String[]{stats == null || stats.level == 0 ? "-" : "" + stats.level, kills, LocalBankValue.label(clip.bank)};
    if (stats != null) {
      if (stats.skill != null) hints[0] += " - " + stats.skill.getName();
      if (stats.boss != null) hints[1] += " - " + stats.boss.getName();
      if (stats.rank > 0) hints[1] += " #" + stats.rank;
    }
    for (int i = 0; i < items.length; i++) {
      int channel = i == 0 ? BAG : GEAR;
      if (clip.pov != null && clip.pov.total(channel) > 0) {
        for (var row : clip.pov.rows(channel)) collect(row.v);
      } else {
        var stacks = clip.items == null ? null : i == 0 ? clip.items.inventory : clip.items.equipment;
        items[i] = stacks == null ? NONE : PovCapture.slots(new int[2 * stacks.length], stacks);
        collect(items[i]);
      }
    }
  }

  void reserve(int... ids) { for (int id : ids) art.put(id, null); }

  private void collect(int[] data) {
    for (int i = 0; i < data.length && stacks.size() < 256; i += 2)
      if (data[i] > 0 && data[i + 1] > 0) stacks.put(key(data[i], data[i + 1]), null);
  }

  boolean load(SpriteManager sprites, ItemManager manager, int itemCount) {
    if (pending == null) {
      pending = stacks.entrySet().iterator();
      queue.addAll(art.keySet());
    }
    for (int i = 0; i < 8 && !queue.isEmpty(); i++) {
      int id = queue.remove();
      try {
        var image = sprites.getSprite(id & 65535, id >>> 16);
        int side = id == 172 || id == 173 ? 36 : id >= 820 && id <= 823 ? 32 : 0;
        if (image != null && min(image.getWidth(), image.getHeight()) < side) {
          var strip = image;
          image = raster(null, side, side, BufferedImage.TYPE_INT_ARGB, g -> g.drawImage(strip,
              (side+1-strip.getWidth())/2, (side+1-strip.getHeight())/2, null));
        }
        int limit = id == 1017 || id == 1018 || id == 1039 || id == 4 || id == 1031 || id == 1035
            || id == 1175 || id == 1176 ? 768 : 256;
        if (image != null && image.getWidth() <= limit && image.getHeight() <= limit
            && pixels + image.getWidth() * image.getHeight() <= 1_500_000) {
          art.put(id, image);
          skills.drawn = null;
          pixels += image.getWidth() * image.getHeight();
        }
      } catch (RuntimeException missing) {}
    }
    if (queue.isEmpty() && retries++ < 2)
      art.forEach((id, image) -> { if (image == null) queue.add(id); });
    for (int batch = 0; batch < 6 && pending.hasNext(); batch++) {
      var slot = pending.next();
      long stack = slot.getKey();
      int id = (int) (stack >>> 32);
      if (id > 0 && id < itemCount) try {
        int n = (int) stack;
        slot.setValue(manager.getImage(id, n, false));
        var def = manager.getItemComposition(id);
        itemNames.put(id, PovOptions.plain(def.getName()));
        if (n > 1 || def.isStackable())
          counts.put(stack, raster(null, 36, 14, BufferedImage.TYPE_INT_ARGB, g -> {
            g.setFont(SMALL);
            noTextAA(g);
            text(g, amount(n, 100_000), 0, 11,
                n >= 10_000_000 ? new Color(0x00ff80) : n >= 100_000 ? Color.WHITE : Color.YELLOW);
          }));
      } catch (RuntimeException missing) {}
    }
    return queue.isEmpty() && !pending.hasNext();
  }

  static void inset(Graphics2D g, int x, int y, int width, int height, Color fill, Color light, Color dark) {
    fill(g, fill, x, y, width, height);
    outline(g, dark, x, y, width - 1, height - 1);
    g.setColor(light);
    g.drawLine(x, y, x + width - 1, y);
    g.drawLine(x, y, x, y + height - 1);
  }

  static void keycap(Graphics2D g, int x, int y, int w, int h, boolean active, boolean hot, boolean close) {
    Color edge = hot ? LIGHT : active ? GOLD : LIP;
    inset(g, x, y, w, h, Color.BLACK, edge, SHADOW);
    inset(g, x + 2, y + 2, w - 4, h - 4, close ? RED : hot ? HOVER : active ? BRONZE : STONE, edge, SHADOW);
    if (active) fill(g, GOLD, x + 2, y + h - 3, w - 4, 1);
  }

  boolean contains(Point mouse) {
    return open && (area.contains(mouse) || tabs.contains(mouse) || panel.contains(mouse));
  }

  private int tabAt(Point p) {
    return p != null && tabs.contains(p) ? 1 + (p.y - tabs.y) * 3 / tabs.height : 0;
  }

  void click(Point mouse) {
    if (area.contains(mouse) && mouse.y < area.y + 21) minimized = !minimized;
    int pressed = tabAt(mouse);
    if (pressed > 0) tab = tab == pressed ? 0 : pressed;
  }

  void paint(Graphics2D g, Rectangle world, Point mouse, int time, int offset) {
    area.setSize(0, 0);
    tabs.setSize(0, 0);
    panel.setSize(0, 0);
    int room = world.width - 14, h = world.height - offset - 12;
    if (!open || room < 128 || h < 73) return;
    int x = world.x + 7, y = world.y + offset + 6, step = min(36, h / 3);
    int w = min(136, room - step - 3), extra = room - w - step - 3;
    boolean below = tab > 0 && extra < 140;
    int height = minimized || below ? 24 : min(126, h);
    area.setBounds(x, y, w, height);
    g.setFont(SMALL);
    noTextAA(g);
    fill(g, SHADOW, x, y, w, height);
    inset(g, x+1, y+1, w-2, height-2, SLATE, EDGE, SHADOW);
    inset(g, x+4, y+4, w-24, 16, SHADOW, STONE, EDGE);
    String name = clip.name == null ? "-" : clip.name;
    centerText(g, javax.swing.plaf.basic.BasicGraphicsUtils.getClippedString(null, g.getFontMetrics(), name, w-28),
        x+w/2-8, y+16, IVORY);
    int cx = x+w-12;
    boolean hoverName = mouse != null && area.contains(mouse) && mouse.y < y+21;
    keycap(g, cx-8, y+4, 16, 16, false, hoverName, false);
    fill(g, hoverName ? Color.YELLOW : IVORY, cx-4, y+11, 8, 2);
    if (minimized) {
      g.fillRect(cx-1, y+8, 2, 8);
      return;
    }
    tabs.setBounds(x+w+3, y, step-2, 3*step);
    int hover = tabAt(mouse);
    for (int i = 0; i < 3; i++) {
      int top = y + step * i;
      keycap(g, tabs.x, top, step - 2, step - 2, tab == i + 1, hover == i + 1, false);
      var icon = art.get(TABS[i]);
      if (icon == null) centerText(g, "IES".substring(i, i + 1), tabs.x + step / 2 - 1, top + step / 2 + 3, LIGHT);
      else fit(g, icon, tabs.x + 3, top + 3, step - 8, step - 8, false, true);
    }
    if (tab > 0) {
      int dy = below ? height + 1 : 0;
      double scale = min(1., min((below ? w : extra) / 204., (h-dy) / 275.));
      panel.setBounds(below ? x : x + room - extra, y+dy, (int) round(204*scale), (int) round(275*scale));
      details(g, time, scale);
      if (below) return;
    }
    inset(g, x + 4, y + height - 20, w - 8, 16, SHADOW, STONE, EDGE);
    var levels = clip.displayLevels(time);
    int total = levels != null ? levels.total : clip.stats == null ? 0 : clip.stats.total;
    centerText(g, "Total level: " + (total > 0 ? total : "-"), x + w / 2, y + height - 8, Color.YELLOW);
    int row = (height - 40) / 3;
    for (int i = 0; i < 3; i++) {
      int top = y + 20 + i * row;
      boolean hot = mouse != null && area.contains(mouse) && mouse.y >= top && mouse.y < top + row;
      inset(g, x + 4, top, w - 8, row, hot ? HOVER : SLATE, SHADOW, hot ? GOLD : EDGE);
      fit(g, icons[i], x + 8, top + 1, 21, row - 2, false, true);
      text(g, values[i], x + 36, top + row / 2 + 4, Color.YELLOW);
      if (hot) {
        String hint = width(g, hints[i]) + 10 <= room ? hints[i] : LABELS[i];
        int ty = height + 21 <= h ? y + height + 3 : y;
        inset(g, x, ty, width(g, hint) + 10, 18, SHADOW, GOLD, Color.BLACK);
        text(g, hint, x + 5, ty + 13, LIGHT);
      }
    }
  }

  private void details(Graphics2D canvas, int time, double scale) {
    var g = (Graphics2D) canvas.create(panel.x, panel.y, panel.width, panel.height);
    try {
      scaleUi(g, scale);
      background(g, new Rectangle(204, 275), false, true);
      if (tab == 3) {
        var levels = clip.displayLevels(time);
        if (levels != null) {
          g.drawImage(skills.draw(levels, art), 7, 7, null);
          return;
        }
      } else {
        int[] data = contents(time);
        if (data.length > 0) {
          slots(g, 7, 7, tab == 2, data, null);
          return;
        }
      }
      centerText(g, "Not recorded", 102, 139, IVORY);
    } finally { g.dispose(); }
  }

  void background(Graphics2D g, Rectangle b, boolean clear, boolean frame) {
    tile(g, b, art.get(897), clear);
    if (!frame) return;
    int x = b.x, y = b.y, r = x + b.width - 32, bottom = y + b.height - 32;
    for (int i = x + 32; i < r; i += 32) {
      g.drawImage(art.get(820), i, y - 13, null);
      g.drawImage(art.get(822), i, bottom + 12, null);
    }
    for (int i = y + 32; i < bottom; i += 32) {
      g.drawImage(art.get(821), x - 13, i, null);
      g.drawImage(art.get(823), r + 12, i, null);
    }
    g.drawImage(art.get(824), x, y, null);
    g.drawImage(art.get(825), r, y, null);
    g.drawImage(art.get(826), x, bottom, null);
    g.drawImage(art.get(827), r, bottom, null);
  }

  private void equipment(Graphics2D g, int x, int y) {
    for (int i = 0; i < WORN.length; i++) {
      int[] a = WORN[i];
      for (int j = i + 1; j < WORN.length; j++) {
        int[] b = WORN[j];
        int dx = b[2] - a[2], dy = b[3] - a[3];
        if (dx == 0 && dy <= 80 || dy == 0 && dx <= 60)
          g.drawImage(art.get(dx == 0 ? 172 : 173), x + a[2] - (dx == 0 ? 18 : 0),
              y + a[3] - (dy == 0 ? 18 : 0), dx == 0 ? 36 : dx, dy == 0 ? 36 : dy, null);
      }
    }
    for (int[] pos : WORN) center(g, art.get(170), x + pos[2], y + pos[3]);
    for (int i = 0; i < BUTTONS.length; i++) {
      int cx = x + 27 + 45 * i;
      center(g, art.get(170), cx, y + 228);
      center(g, art.get(BUTTONS[i]), cx, y + 228);
    }
  }

  private int[] contents(int time) {
    var data = items[tab - 1];
    return data != null ? data : clip.pov.at(tab == 1 ? BAG : GEAR, time);
  }

  private static int sx(boolean worn, int i) { return worn ? WORN[i][2] : 34 + i % 4 * 42; }
  private static int sy(boolean worn, int i) { return worn ? WORN[i][3] : 23 + i / 4 * 36; }

  static int slot(int x, int y, boolean worn) {
    for (int i = 0; i < (worn ? WORN.length : 28); i++)
      if (abs(x - sx(worn, i) + .5) < 18 && abs(y - sy(worn, i) + .5) < 16) return i * 2;
    return -1;
  }

  String inspect(Point mouse, int time) {
    if (!panel.contains(mouse) || tab < 1 || tab > 2) return null;
    return inspect(contents(time), slot((mouse.x-panel.x)*204/panel.width-7,
        (mouse.y-panel.y)*275/panel.height-7, tab == 2));
  }

  String inspect(int[] data, int i) {
    if (i < 0 || i >= data.length || data[i] <= 0) return null;
    return ReplayTargets.item(itemNames, data[i], data[i+1]);
  }

  void slots(Graphics2D g, int x, int y, boolean worn, int[] slots, Sample frame) {
    int[] drag = frame == null || worn ? NONE : PovDrag.current(frame);
    int[] v = frame == null ? NONE : frame.at(VITAL);
    if (worn) equipment(g, x, y);
    for (int i = 0; i < slots.length / 2; i++) {
      int cx = x + sx(worn, i), cy = y + sy(worn, i);
      if (!worn && v.length == 16 && v[12] == i) outline(g, Color.WHITE, cx - 18, cy - 16, 36, 32);
      if (drag.length == 0 || i != drag[0]) item(g, slots, i, cx, cy);
    }
    if (drag.length == 4) {
      var mouse = frame.at(POINTER);
      item(g, slots, drag[0], mouse[0] + drag[2], mouse[1] + drag[3]);
    }
  }

  private void item(Graphics2D g, int[] slots, int i, int cx, int cy) {
    int id = slots[2 * i], count = slots[2 * i + 1];
    if (id <= 0 || count <= 0) return;
    long stack = key(id, count);
    var image = stacks.get(stack);
    if (image == null) centerText(g, "#" + id, cx, cy + 6, GOLD);
    else center(g, image, cx, cy);
    g.drawImage(counts.get(stack), cx-18, cy-16, null);
  }
}
