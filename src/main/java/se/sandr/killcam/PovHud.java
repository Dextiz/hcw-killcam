package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.gameval.SpriteID.Staticons;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;

final class PovHud {
  private static final Color STONE = new Color(58, 49, 39, 239), FRAME = new Color(139, 122, 91);
  private static final Color GOLD = new Color(255, 209, 94), SHADOW = new Color(12, 10, 7, 213);
  private static final int[] ORBS = {
    Staticons.HITPOINTS, Staticons.PRAYER, Staticons.AGILITY, Staticons.ATTACK
  };
  private static final Color[] INK = {
    new Color(142, 25, 25), new Color(37, 99, 106), new Color(128, 101, 12), new Color(39, 112, 65)
  };
  private final PovCursor pointer;
  private final PovOptions options;
  private final Map<Long, BufferedImage> stacks = new LinkedHashMap<>();
  private final Map<Integer, BufferedImage> art = new LinkedHashMap<>();
  private final Map<Integer, String> labels = new LinkedHashMap<>();
  private final ArrayList<Long> stackKeys;
  private final ArrayList<Integer> artKeys;
  private final PovTrack tape;
  private final PovFixed fixedFrame;
  private final boolean resizable;
  private final PovAttack attack;
  private final ReplayLevels levels;
  private ReplayClip recording;
  private final SkillTab skills = new SkillTab();
  private boolean needStats;
  private int loadedItems, loadedArt;

  static long key(int item, int qty) {
    return ((long) item << 32) | (qty & 0xffffffffL);
  }

  PovHud(PovTrack tape, ReplayLevels levels, String player) {
    this(
        tape,
        levels,
        player,
        new PovCursor(
            tape.rows(POINTER).stream().anyMatch(row -> row.v.length == 3)
                ? PovCursor.pick(ThreadLocalRandom.current())
                : 0));
  }

  PovHud(PovTrack tape, ReplayLevels levels, String player, PovCursor pointer) {
    this.tape = tape;
    this.levels = levels;
    this.pointer = pointer;
    options = new PovOptions(tape, labels);
    resizable = tape.rows(CAM).stream().anyMatch(r -> PovProjection.resizable(r.v));
    fixedFrame =
        resizable || tape.rows(CAM).stream().anyMatch(r -> PovProjection.fixed(r.v))
            ? new PovFixed(tape, art, player, resizable)
            : null;
    for (int id : ORBS) art.put(id, null);
    for (int ch : new int[] {BAG, GEAR})
      for (Row r : tape.rows(ch))
        for (int i = 0; i < r.v.length && stacks.size() < 192; i += 2)
          if (r.v[i] > 0) stacks.put(key(r.v[i], r.v[i + 1]), null);
    for (Row r : tape.rows(PANEL))
      if (r.v.length > 0 && r.v[0] == InterfaceID.STATS) needStats = true;
    for (Row r : tape.rows(TOOLTIP))
      for (int i = 8; i < r.v.length; i += 3) if (r.v[i] != 0) stacks.put(key(r.v[i], 1), null);
    if (tape.rows(PANEL).stream().anyMatch(r -> r.v.length > 0 && r.v[0] == InterfaceID.PRAYERBOOK))
      art.put(SpriteID.Prayerglow.ACTIVATED, null);
    attack =
        tape.rows(PANEL).stream()
                .anyMatch(r -> r.v.length == 6 && r.v[0] == InterfaceID.COMBAT_INTERFACE)
            ? new PovAttack(art)
            : null;
    int iconBudget = art.size() + 320;
    for (Row r : tape.rows(ICONS))
      for (int i = 0; i < r.v.length && art.size() < iconBudget; i += 6)
        if (r.v[i] > 0 && r.v[i] < 65536) art.put(r.v[i], null);
    for (int id : ReplayItemPanel.SLOTS) art.put(id, null);
    PovNumbers.reserve(tape, art, stacks);
    stackKeys = new ArrayList<>(stacks.keySet());
    artKeys = new ArrayList<>(art.keySet());
  }

  private ReplayLevels.State displayedLevels(int time) {
    if (recording != null) return recording.displayLevels(time);
    return levels == null ? null : levels.at(time);
  }

  void roster(ReplayClip clip) {
    recording = clip.pov == tape ? clip : null;
    options.roster(clip);
  }

  boolean load(SpriteManager sprites, ItemManager items, int maxId, Client client) {
    pointer.load(items, maxId);
    options.load(client, maxId);
    for (int i = 0; i < 6 && loadedArt < artKeys.size(); i++) {
      int id = artKeys.get(loadedArt++);
      try {
        BufferedImage image = sprites.getSprite(id & 65535, id >>> 16);
        art.put(id, attack == null ? image : PovAttack.pad(client, id, image));
      } catch (RuntimeException ignored) {
      }
    }
    for (int i = 0; i < 5 && loadedItems < stackKeys.size(); i++) {
      long k = stackKeys.get(loadedItems++);
      int id = (int) (k >>> 32), qty = (int) k;
      if (id < 1 || id >= maxId) continue;
      try {
        stacks.put(k, items.getImage(id, qty, false));
        labels.put(id, items.getItemComposition(id).getName());
      } catch (RuntimeException ignored) {
      }
    }
    if (needStats)
      try {
        needStats = !skills.load(sprites);
      } catch (RuntimeException ignored) {
        needStats = false;
      }
    return loaded();
  }

  boolean loaded() {
    return options.ready()
        && !needStats
        && loadedArt == artKeys.size()
        && loadedItems == stackKeys.size();
  }

  static void text(Graphics2D g, String label, int x, int y, Color color) {
    g.setColor(Color.BLACK);
    g.drawString(label, x + 1, y + 1);
    g.setColor(color);
    g.drawString(label, x, y);
  }

  static void box(Graphics2D g, int x, int y, int w, int h, Color fill) {
    g.setColor(SHADOW);
    g.fillRect(x - 2, y - 2, w + 4, h + 4);
    g.setColor(fill);
    g.fillRect(x, y, w, h);
    g.setColor(FRAME);
    g.drawRect(x - 1, y - 1, w + 1, h + 1);
  }

  static void quantity(Graphics2D g, int amount, int x, int y) {
    if (amount <= 1) return;
    Font before = g.getFont();
    g.setFont(PovPaint.SMALL);
    String label = PovPaint.amount(amount, 100_000);
    Color color =
        amount >= 10_000_000 ? new Color(0x00ff80) : amount >= 100_000 ? Color.WHITE : Color.YELLOW;
    text(g, label, x, y + 11, color);
    g.setFont(before);
  }

  private void drawPanel(Graphics2D g, Sample frame, boolean fixed) {
    int[] p = frame.at(PANEL), vitals = frame.at(VITAL);
    int t = frame.t;
    if (p.length != 6 || p[0] == 0 || p[3] < 32 || p[4] < 32 || p[3] > 420 || p[4] > 520) return;
    int tab = p[0], x = p[1], y = p[2], w = p[3], h = p[4];
    if (!fixed) box(g, x, y, w, h, STONE);
    if (tab == InterfaceID.STATS && levels != null) {
      var state = displayedLevels(t);
      if (state != null) {
        synchronized (skills) {
          if (fixed) g.drawImage(skills.draw(state), x - 3, y - 3, null);
          else g.drawImage(skills.draw(state), x, y, w, h, null);
        }
      }
    } else if (tab == InterfaceID.COMBAT_INTERFACE && attack != null) {
      int[] gear = frame.at(GEAR);
      int weapon = gear.length > 8 ? gear[8] : -1;
      String name = weapon == 0 ? "Unarmed" : labels.getOrDefault(weapon, "Combat Options");
      attack.paint(
          g,
          p,
          frame.at(ICONS),
          vitals,
          name,
          ReplayMenu.combat(displayedLevels(t)),
          loadedArt);
    } else if (tab == InterfaceID.INVENTORY || tab == InterfaceID.WORNITEMS) {
      boolean gear = tab == InterfaceID.WORNITEMS;
      int[] slots = frame.at(gear ? GEAR : BAG);
      int left = x + (w - 196) / 2, top = y + (h - 262) / 2;
      if (gear && fixed) fixedFrame.equipment(g, x, y);
      else if (gear) {
        g.setColor(SHADOW);
        g.fillRect(left + 96, top + 26, 5, 156);
        g.fillRect(left + 42, top + 102, 112, 5);
        g.fillRect(left + 55, top + 63, 85, 5);
        for (int i : new int[] {40, 152}) g.fillRect(left + i, top + 104, 5, 78);
      }
      int count = gear && fixed ? PovFixed.GEAR_X.length : slots.length / 2;
      int[] drag = gear ? NONE : PovDrag.current(frame);
      for (int i = 0; i < count; i++) {
        if (drag.length != 0 && drag[0] == i) continue;
        boolean known = 2 * i + 1 < slots.length;
        int id = known ? slots[2 * i] : 0, qty = known ? slots[2 * i + 1] : 0;
        int px = left + (gear ? ReplayItemPanel.X[i] : 35 + 42 * (i % 4));
        int py = top + (gear ? ReplayItemPanel.Y[i] : 23 + 36 * (i / 4));
        if (!gear && fixed) {
          px = x + 34 + 42 * (i % 4);
          py = y + 23 + 36 * (i / 4);
        }
        if (gear && fixed) {
          px = x + PovFixed.GEAR_X[i];
          py = y + PovFixed.GEAR_Y[i];
          fixedFrame.gearSlot(g, px, py);
        } else if (gear) box(g, px - 16, py - 16, 32, 32, new Color(81, 76, 67));
        if (!gear && vitals.length == 16 && vitals[12] == i) {
          g.setColor(Color.WHITE);
          g.drawRect(px - 18, py - 16, 36, 32);
        }
        BufferedImage icon =
            id > 0
                ? stacks.get(key(id, qty))
                : gear && known ? art.get(ReplayItemPanel.SLOTS[i]) : null;
        PovPaint.center(g, icon, px, py);
        if (id > 0 && qty > 1) quantity(g, qty, px - 18, py - 16);
      }
    } else {
      int[] icons = frame.at(ICONS);
      PovBooks.draw(g, art, tab, icons, vitals);
      if (icons.length == 0)
        text(
            g,
            tab == InterfaceID.PRAYERBOOK
                ? "Prayer"
                : tab == InterfaceID.MAGIC_SPELLBOOK ? "Magic" : "Combat",
            x + 8,
            y + 18,
            GOLD);
    }
  }

  private void drawVitals(Graphics2D g, Sample frame, int cw) {
    int[] vital = frame.at(VITAL), panel = frame.at(PANEL);
    if (vital.length != 16) return;
    int x = cw - 204, y = 12;
    if (panel.length == 6 && panel[0] != 0 && panel[2] < 140) x = panel[1] - 62;
    if (x < 12) x = 12;
    for (int i = 0; i < 4; i++) {
      int current = PovStatus.value(vital, i), max = PovStatus.maximum(vital, i);
      int top = y + i * 32;
      g.setColor(PovStatus.active(vital, i) ? GOLD : FRAME);
      g.fillRoundRect(x - 1, top - 1, 59, 30, 30, 30);
      g.setColor(SHADOW);
      g.fillRoundRect(x, top, 57, 28, 28, 28);
      g.setColor(INK[i]);
      g.fillArc(x + 29, top + 1, 26, 26, 90, Math.min(360, Math.max(0, 360 * current / max)));
      PovPaint.center(g, art.get(ORBS[i]), x + 42, top + 14);
      PovPaint.centerText(g, Integer.toString(current), x + 15, top + 19,
          current * 4 <= max ? Color.RED : Color.GREEN);
    }
  }

  private static int menuWidth(int[] m) { return Math.max(106, Math.min(480, m[2])); }

  private static int menuHeight(int[] m) {
    int height = 22 + (m.length - 5) / 3 * 15;
    return m[3] >= 37 ? Math.min(m[3], height) : height;
  }

  boolean coversWorld(int x, int y, int w, int h, int t) {
    int[] c = tape.at(CAM, t);
    if (c.length != 12 || w <= 0 || h <= 0) return false;
    var fit = new PovProjection.Fit(c, ReplayRaster.WIDTH, ReplayRaster.HEIGHT);
    int u = (int)Math.floor(((x + .5) * ReplayRaster.WIDTH / w - fit.x) / fit.scale);
    int v = (int)Math.floor(((y + .5) * ReplayRaster.HEIGHT / h - fit.y) / fit.scale);
    int[] p = tape.at(PANEL, t);
    return coversWorld(u, v, t) || p.length == 6 && p[0] != 0 && p[3] >= 32 && p[4] >= 32
        && p[3] <= 420 && p[4] <= 520 && u >= p[1] && v >= p[2] && u < p[1] + p[3] && v < p[2] + p[4];
  }

  boolean coversWorld(int u, int v, int t) {
    int[] c = tape.at(CAM, t);
    if (c.length == 12 && (u < c[6] || v < c[7] || u >= c[6] + c[8] || v >= c[7] + c[9])) return true;
    int[] m = tape.at(MENU, t);
    return m.length >= 8 && u >= m[0] && v >= m[1] && u < m[0] + menuWidth(m) && v < m[1] + menuHeight(m);
  }

  private void drawMenu(Graphics2D g, Sample frame, ReplayTargets targets) {
    PovBooks.tooltip(g, frame, stacks, recording != null && (recording.publicTrack || recording.fromRelay));
    int[] m = frame.at(MENU);
    if (m.length < 8) return;
    int x = m[0], y = m[1], w = menuWidth(m), rows = (m.length - 5) / 3;
    int height = menuHeight(m);
    int[] detail = frame.at(OPTIONS);
    if (detail.length != 1 + rows * 3) detail = NONE;
    PovPaint.menuFrame(g, x, y, w, height, new Color(93, 83, 66), 17);
    text(g, "Choose Option", x + 3, y + 14, new Color(151, 133, 103));
    Shape clip = g.getClip();
    PovPaint.menuRows(g, x, y, w, height, 17);
    int[] mp = m[3] >= height + 15 ? NONE : cursor(tape, frame.t);
    for (int i = 0; i < rows; i++) {
      int v = m[5 + 3 * i], id = m[7 + 3 * i], base = y + 32 + 15 * i;
      if (v <= 0 || v >= PovCapture.VERBS.length) continue;
      boolean over =
          mp.length == 3 && mp[0] >= x && mp[0] < x + w && mp[1] > base - 13 && mp[1] <= base + 2;
      options.draw(
          g,
          x + 3,
          base,
          v,
          over,
          detail,
          1 + i * 3,
          detail.length > 0 ? detail[0] : 0,
          id,
          detail.length == 0 && targets != null ? targets.recordedMenu : null,
          frame);
    }
    g.setClip(clip);
  }

  void mouseover(Graphics2D canvas, int width, int height, int t, int header) {
    mouseover(canvas, width, height, tape.sample(t), header);
  }

  private void mouseover(Graphics2D canvas, int width, int height, Sample frame, int header) {
    if (frame.at(HOVER).length == 0) return;
    int[] cam = frame.at(CAM);
    if (cam.length != 12 || cam[10] <= 0 || cam[11] <= 0) return;
    var g = (Graphics2D) canvas.create();
    try {
      double sx = width / (double) cam[10], sy = height / (double) cam[11];
      g.translate(0, Math.max(0, header - Math.floor(sy * cam[7])));
      g.scale(sx, sy);
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      options.paintHover(g, frame);
    } finally {
      g.dispose();
    }
  }

  static int[] cursor(PovTrack tape, int t) {
    int i = tape.index(POINTER, t);
    if (i < 0) return NONE;
    Row a = tape.rows(POINTER).get(i);
    if (a.v.length == 0 || i + 1 >= tape.total(POINTER)) return a.v;
    Row b = tape.rows(POINTER).get(i + 1);
    if (b.v.length == 0 || b.t <= a.t || b.t - a.t > 85 || b.v[2] != a.v[2]) return a.v;
    float f = (t - a.t) / (float) (b.t - a.t);
    return new int[] {
      Math.round(a.v[0] + (b.v[0] - a.v[0]) * f), Math.round(a.v[1] + (b.v[1] - a.v[1]) * f), a.v[2]
    };
  }

  private void drawInput(Graphics2D g, Sample frame, int cw, int ch, boolean fixed, PovLayout layout) {
    int t = frame.t;
    Row a = frame.row(ACTION);
    if (!fixed && a != null && t - a.t < 680 && a.v[0] > 0 && a.v[0] < PovCapture.VERBS.length) {
      String label = PovCapture.VERBS[a.v[0]];
      String target = labels.get(a.v[2]);
      if (target != null) label += " " + target;
      int width = g.getFontMetrics().stringWidth(label) + 18, x = (cw - width) / 2;
      box(g, x, ch - 51, width, 23, SHADOW);
      text(g, label, x + 9, ch - 35, GOLD);
    }
    Row c = frame.row(CLICKS);
    if (c != null && t - c.t < 310) {
      int x = c.v[0], y = c.v[1], button = c.v[2], r = 4 + (t - c.t) / 35;
      boolean red =
          button == 1 && a != null && a.v[1] == 0 && a.t >= c.t && a.t - c.t < 160 && a.v[0] != 1;
      Color color = red ? Color.RED : button == 1 ? Color.YELLOW : Color.CYAN;
      g.setStroke(new BasicStroke(2));
      if (button == 1 && !(fixed && fixedFrame.click(g, button, red, t - c.t, x, y, layout,
          PovProjection.fixedBottom(frame.at(CAM))))) {
        g.setColor(Color.BLACK);
        g.drawLine(x - r + 1, y - r + 1, x + r + 1, y + r + 1);
        g.drawLine(x + r + 1, y - r + 1, x - r + 1, y + r + 1);
        g.setColor(color);
        g.drawLine(x - r, y - r, x + r, y + r);
        g.drawLine(x + r, y - r, x - r, y + r);
      } else if (button != 1) {
        g.setColor(color);
        g.drawOval(x - r, y - r, r * 2, r * 2);
        if (button == 4 || button == 5) text(g, button == 4 ? "+" : "-", x + 12, y - 8, Color.CYAN);
      }
    }
    int[] pos = cursor(tape, t);
    if (pos.length < 3) return;
    int[] bag = frame.at(BAG), panel = frame.at(PANEL);
    if (panel.length == 6 && panel[0] == InterfaceID.INVENTORY) {
      int[] drag = PovDrag.current(frame);
      if (drag.length != 0) {
        int x = pos[0] + drag[2], y = pos[1] + drag[3], qty = bag[2 * drag[0] + 1];
        Composite old = g.getComposite();
        g.setComposite(AlphaComposite.SrcOver.derive(.72f));
        PovPaint.center(g, stacks.get(key(drag[1], qty)), x, y);
        g.setComposite(old);
        quantity(g, qty, x - 18, y - 16);
      }
    }
    pointer.paint(g, pos[0], pos[1], pos[2] != 0);
  }

  boolean fixedAt(int t) {
    return fixedFrame != null && PovProjection.fixed(tape.at(CAM, t));
  }

  PovLayout resizeAt(int t) { return resizeAt(tape.sample(t)); }

  private PovLayout resizeAt(Sample frame) {
    return resizable && PovProjection.resizable(frame.at(CAM)) ? fixedFrame.layout(frame) : null;
  }

  int assetVersion() {
    return 4 * (loadedArt + loadedItems + options.progress())
        + (needStats ? 0 : 2)
        + (pointer.decorated() ? 1 : 0);
  }

  void composeFixed(BufferedImage output, BufferedImage world, ReplayTargets targets, int t) {
    composeFixed(output, world, targets, t, null);
  }

  void composeFixed(BufferedImage output, BufferedImage world, ReplayTargets targets, int t,
      PovMinimap.FixedClips clips) {
    Graphics2D g = output.createGraphics();
    try {
      PovPaint.pixelHints(g, true);
      if (world == null) {
        g.setComposite(AlphaComposite.Clear);
        g.fillRect(0, 0, output.getWidth(), output.getHeight());
        g.setComposite(AlphaComposite.SrcOver);
      }
      int bottom = PovProjection.fixedBottom(tape.at(CAM, t));
      g.setClip(4, 4, 512, bottom - 4);
      if (world != null) g.drawImage(world, 0, 0, null);
      if (targets != null) {
        g.translate(-2, -2);
        targets.loot.paint(
            g,
            targets.fixedWorld ? ReplayResolution.FIXED_W : ReplayRaster.WIDTH,
            targets.fixedWorld ? bottom : ReplayRaster.HEIGHT,
            targets.width,
            targets.height);
        g.translate(2, 2);
      }
      g.setClip(0, 0, PovProjection.FIXED_WIDTH, PovProjection.FIXED_HEIGHT);
      paintNative(g, tape.sample(t), targets, null, clips);
    } finally {
      g.dispose();
    }
  }

  private void paintNative(Graphics2D g, Sample frame, ReplayTargets targets, PovLayout layout,
      PovMinimap.FixedClips clips) {
    frame.syncHealth(recording);
    int[] panel = frame.at(PANEL);
    PovMinimap minimap = targets == null ? null : targets.minimap;
    fixedFrame.paint(g, frame, minimap, layout, clips);
    PovNumbers.paint(frame, g, art, stacks);
    g.setFont(PovPaint.BOLD);
    if (layout == null || panel.length == 6 && panel[0] != 0) {
      Shape clip = g.getClip();
      if (layout == null) g.clipRect(547, 205, 190, 261);
      else g.clipRect(panel[1], panel[2], panel[3], panel[4]);
      drawPanel(g, frame, true);
      g.setClip(clip);
    }
    drawMenu(g, frame, targets);
    int w = layout == null ? PovProjection.FIXED_WIDTH : layout.width();
    int h = layout == null ? PovProjection.FIXED_HEIGHT : layout.height();
    drawInput(g, frame, w, h, true, layout);
  }

  void paintResizable(
      Graphics2D canvas, int width, int height, int t, ReplayTargets targets, PovLayout layout) {
    paintResizable(canvas, width, height, tape.sample(t), targets, layout);
  }

  private void paintResizable(Graphics2D canvas, int width, int height, Sample frame,
      ReplayTargets targets, PovLayout layout) {
    Graphics2D g = (Graphics2D) canvas.create();
    try {
      g.scale(width / (double) layout.width(), height / (double) layout.height());
      boolean integer = width % layout.width() == 0 && height % layout.height() == 0;
      PovPaint.pixelHints(g, integer);
      if (targets != null) {
        g.translate(-2, -2);
        targets.loot.paint(g, layout.width(), layout.height(), targets.width, targets.height);
        g.translate(2, 2);
      }
      int[] c = frame.at(CAM);
      if (c.length == 12 && (c[6] != 0 || c[7] != 0 || c[8] != c[10] || c[9] != c[11])) {
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, c[6], c[11]);
        g.fillRect(c[6] + c[8], 0, c[10] - c[6] - c[8], c[11]);
        g.fillRect(0, 0, c[10], c[7]);
        g.fillRect(0, c[7] + c[9], c[10], c[11] - c[7] - c[9]);
      }
      paintNative(g, frame, targets, layout, null);
    } finally {
      g.dispose();
    }
  }

  void paint(Graphics2D canvas, int width, int height, int t) {
    Sample frame = tape.sample(t);
    int[] cam = frame.at(CAM);
    if (cam.length != 12 || width < 1 || height < 1) return;
    int cw = cam[10], ch = cam[11];
    PovProjection.Fit fit = new PovProjection.Fit(cam, ReplayRaster.WIDTH, ReplayRaster.HEIGHT);
    Graphics2D g = (Graphics2D) canvas.create(2, 2, width, height);
    try {
      if (fixedFrame != null && PovProjection.fixed(cam)) {
        g.scale(width / (double) cw, height / (double) ch);
        paintNative(g, frame, null, null, null);
        options.paintHover(g, frame);
        return;
      }
      PovLayout layout = resizeAt(frame);
      if (layout != null) {
        paintResizable(g, width, height, frame, null, layout);
        mouseover(g, width, height, frame, 0);
        return;
      }
      g.scale(width / (double) ReplayRaster.WIDTH, height / (double) ReplayRaster.HEIGHT);
      g.translate(fit.x, fit.y);
      g.scale(fit.scale, fit.scale);
      g.setColor(new Color(23, 21, 19));
      int mx = (int) Math.ceil(fit.x / fit.scale) + 1, my = (int) Math.ceil(fit.y / fit.scale) + 1;
      int x = cam[6], y = cam[7], right = x + cam[8], bottom = y + cam[9];
      g.fillRect(-mx, -my, mx + x, ch + 2 * my);
      g.fillRect(right, -my, cw + mx - right, ch + 2 * my);
      g.fillRect(x, -my, cam[8], y + my);
      g.fillRect(x, bottom, cam[8], ch + my - bottom);
      g.clipRect(0, 0, cw, ch);
      PovPaint.pixelHints(g, true);
      g.setFont(PovPaint.BOLD);
      frame.syncHealth(recording);
      drawPanel(g, frame, false);
      drawVitals(g, frame, cw);
      drawMenu(g, frame, null);
      options.paintHover(g, frame);
      drawInput(g, frame, cw, ch, false, null);
    } finally {
      g.dispose();
    }
  }
}
