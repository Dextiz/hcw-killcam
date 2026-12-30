package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.PovLayout.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.List;
import net.runelite.api.gameval.InterfaceID;
import static net.runelite.api.gameval.InterfaceID.*;

final class PovHud extends PovPaint {
  private static final Color STONE = new Color(0x41392e), EDGE = new Color(0x89765a),
      GLASS = new Color(35, 29, 22, 185), GOLD = new Color(0xffbe55);
  private static final int[] TABS = PovLabels.ids("tab-sprites", 14),
      ORBS = PovLabels.ids("orb-sprites", 8), ACTIVE = PovLabels.ids("active-sprites", 8);
  private static final int[] GROUP = {COMBAT_INTERFACE, InterfaceID.STATS, -1,
      InterfaceID.INVENTORY, WORNITEMS, PRAYERBOOK, MAGIC_SPELLBOOK};
  private static final String[] STYLES = PovLabels.load("combat-styles", 59);
  private static final String[] CHANNEL = PovLabels.load("channels", 7);
  private static final Color[] DOT = {Color.RED, Color.YELLOW, Color.WHITE, Color.GREEN,
      Color.CYAN, Color.MAGENTA, Color.ORANGE};
  private static final Polygon ARROW = new Polygon(
      new int[]{0, 0, 4, 7, 10, 7, 12}, new int[]{0, 16, 12, 19, 18, 11, 11}, 7);

  private static final int[][] FRAME = PovLabels.positions("fixed-frame", 11);
  private static final int[] BOOKS = {903,1580,1581,1708};
  private static final Font TITLE = BOLD.deriveFont(36f);
  private static final int DOWN = 316 | 1 << 16, WALK = PovCapture.verb("Walk here");
  private final ReplayClip clip;
  private final PovTrack tape;
  final PovOptions options;
  private final ReplayProfileCard card;
  private final Map<Integer, BufferedImage> art;
  private final Map<Long, BufferedImage> stacks;
  private int width, height;

  PovHud(ReplayProfileCard card) {
    clip = card.clip;
    this.card = card;
    art = card.art;
    int limit = art.size() + 384;
    stacks = card.stacks;
    tape = clip.pov;
    options = new PovOptions(card);
    boolean fixed = tape.rows(CAM).stream().anyMatch(r -> PovProjection.fixed(r.v));
    boolean resize = tape.rows(CAM).stream().anyMatch(r -> PovProjection.resizable(r.v));
    if (fixed) {
      card.reserve(4,1182);
      for (int[] piece : FRAME) card.reserve(piece[0]);
    }
    if (resize) card.reserve(1177,1173,1174,1175,1176,1180,1181,542);
    if (resize || tape.rows(CAM).stream().anyMatch(r -> PovProjection.fixed(r.v) && !PovProjection.expanded(r.v)))
      card.reserve(1017,316,DOWN);
    card.reserve(1018,3051,3053,3057,169,1071,1059,1196,1438,1439,2420,1026,1027,1030);
    if (tape.total(MINIMAP) == 0 || tape.rows(MINIMAP).stream().anyMatch(r -> r.v.length == 2 && r.v[1] > 0)) {
      for (int i = 0; i < DOT.length; i++) card.reserve(300 | i << 16);
      if (tape.total(DEST) > 0) card.reserve(422);
    }
    if (tape.total(CLICKS) > 0)
      for (int i = 0; i < 8; i++) card.reserve(299 | i << 16);
    card.reserve(TABS);
    card.reserve(ORBS);
    card.reserve(ACTIVE);
    for (Row row : tape.rows(VITAL)) card.reserve(book(row.v));
    if (tape.rows(PANEL).stream().anyMatch(r -> r.v.length > 0 && r.v[0] == COMBAT_INTERFACE))
      for (int id = 1141; id <= 1158; id++) card.reserve(id);
    for (Row row : tape.rows(PANEL)) {
      if (row.v.length == 0) continue;
      if (row.v[0] == PRAYERBOOK) card.reserve(net.runelite.api.gameval.SpriteID.Prayerglow.ACTIVATED);
      if (extraPanel(row.v)) card.reserve(1048,1049,174,176,177,178,7530);
    }
    for (int ch : new int[]{STATUS, LAYOUT, ICONS})
      for (Row row : tape.rows(ch))
        for (int i = ch == LAYOUT ? ART : 0; i < row.v.length && art.size() < limit; i += ch == ICONS ? 6 : 1)
          if (row.v[i] > 0) art.put(row.v[i], null);
    for (Row row : tape.rows(TOOLTIP))
      for (int i = 8; i < row.v.length && stacks.size() < 288; i += 3)
        if (row.v[i] > 0) stacks.put(key(row.v[i], 1), null);
    PovNumbers.reserve(tape, art, stacks);
  }

  private static int book(int[] v) {
    return v.length == 16 && v[10] >= 0 && v[10] < BOOKS.length ? BOOKS[v[10]] : BOOKS[0];
  }

  private static double scale(int[] camera, int w, int h) {
    return min((double) w / camera[10], (double) h / camera[11]);
  }

  Rectangle viewport(int w, int h, int time) {
    var c = tape.at(CAM, time);
    if (c.length != 12) return new Rectangle(0, 0, w, h);
    double s = scale(c, w, h);
    return new Rectangle((int) round((w - c[10] * s) / 2 + s * c[6]),
        (int) round((h - c[11] * s) / 2 + s * c[7]),
        (int) round(c[8] * s), (int) round(c[9] * s));
  }

  List<String> inspect(int x, int y, int time) {
    if (width <= 0 || height <= 0) return List.of();
    Sample frame = tape.sample(time);
    int[] c = frame.at(CAM), p = frame.at(PANEL), tip = frame.at(TOOLTIP);
    if (c.length != 12) return List.of();
    double s = scale(c, width, height);
    int u = (int) floor((x - width * .5) / s + c[10] * .5);
    int v = (int) floor((y - height * .5) / s + c[11] * .5);
    if (tip.length >= 8 && inside(u, v, tip, 3) || options.contains(frame, u, v)) return List.of();
    if (p.length == 6 && inside(u, v, p, 1)) {
      String item = card.inspect(frame.at(p[0] == WORNITEMS ? GEAR : BAG), PovOptions.slot(p, u, v));
      return item == null ? List.of() : List.of(item);
    }
    return !inside(u, v, c, 6) || at(frame, c).covers(u, v) ? List.of() : null;
  }

  void paint(Graphics2D parent, int w, int h, int time, BufferedImage terrain) {
    width = w;
    height = h;
    if (w <= 0 || h <= 0) return;
    Sample frame = tape.sample(time);
    var c = frame.at(CAM);
    if (c.length != 12) return;
    frame.syncHealth(clip);
    double s = scale(c, w, h);
    Graphics2D g = (Graphics2D) parent.create();
    try {
      g.translate((w - c[10] * s) / 2, (h - c[11] * s) / 2);
      scaleUi(g, s);
      g.clipRect(0, 0, c[10], c[11]);
      noTextAA(g);
      g.setFont(SMALL);
      PovLayout layout = at(frame, c);
      frame(g, layout, c);
      chat(g, layout);
      map(g, layout, frame, terrain);
      orbs(g, layout, frame);
      panel(g, layout, frame);
      PovNumbers.paint(frame, g, art, stacks);
      PovBooks.tooltip(g, frame, stacks, clip.publicTrack || clip.fromRelay, options.spells);
      g.setFont(BOLD);
      options.paintHover(g, frame);
      var cursor = frame.at(POINTER);
      options.paintMenu(g, frame, cursor);
      pointer(g, frame, cursor, c, layout);
    } finally {
      g.dispose();
    }
  }

  private static void box(Graphics2D g, Rectangle b, Color fill) {
    fill(g, fill, b.x, b.y, b.width, b.height);
    outline(g, EDGE, b.x, b.y, b.width - 1, b.height - 1);
  }

  private boolean stretch(Graphics2D g, int id, Rectangle b) {
    var image = art.get(id);
    if (image == null) return false;
    g.drawImage(image, b.x, b.y, b.width, b.height, null);
    return true;
  }

  private void frame(Graphics2D g, PovLayout layout, int[] c) {
    boolean fixed = PovProjection.fixed(c);
    if (fixed) {
      fill(g, STONE, 516, 0, 249, 503);
      fill(g, Color.BLACK, 516, 4, 249, 163);
      g.drawImage(art.get(4), 0, 4, 4, c[9], null);
      for (int[] piece : FRAME)
        g.drawImage(art.get(piece[0]), piece[1], piece[2], null);
    } else {
      if (layout.shows(BACKGROUND))
        card.background(g, layout.bounds(BACKGROUND), layout.transparent(CLEAR_SIDE), !layout.classic());
      for (int bar = UPPER; bar <= LOWER; bar++) if (layout.shows(bar)) {
        Rectangle b = layout.bounds(bar);
        if (!layout.classic()) tile(g, b, art.get(1180), false);
        else {
          stretch(g, bar == UPPER ? 1173 : 1174, b);
          if (bar == UPPER) {
            g.drawImage(art.get(1175), b.x + 2, b.y + b.height, null);
            g.drawImage(art.get(1176), b.x + b.width - 29, b.y + b.height, null);
          }
        }
      }
    }
  }

  private void chat(Graphics2D g, PovLayout layout) {
    if (layout.shows(CHAT)) {
      Rectangle b = layout.bounds(CHAT);
      boolean clear = layout.transparent(CLEAR_CHAT);
      if (clear || !stretch(g, 1017, b)) box(g, b, clear ? GLASS : new Color(0xc3b397));
      if (b.width >= 48 && b.height >= 42) {
        var paper = (Graphics2D) g.create(b.x, b.y, b.width, b.height);
        try {
          int x = b.width - 23, y = b.height - 22;
          fill(paper, new Color(0x302a22), x, 7, 16, y - 8);
          fill(paper, new Color(0x5d5447), x + 1, 23, 14, y - 40);
          paper.drawImage(art.get(316), x, 7, null);
          paper.drawImage(art.get(DOWN), x, y - 17, null);
          line(paper, clear ? EDGE : new Color(0x807660), 8, y, b.width - 10, y);
          paper.setFont(NORMAL);
          String prompt = clip.name == null ? "" : clip.name + ": ";
          text(paper, prompt, 10, y + 14, clear ? Color.WHITE : Color.BLACK, clear);
          text(paper, "*", 10 + width(paper, prompt), y + 14,
              clear ? Color.CYAN : Color.BLUE, clear);
          if (x > 215 && y > 55) {
            paper.translate((x + 8) / 2, (y + 8) / 2);
            if (x >= 400 && y >= 76) paper.scale(2, 2);
            paper.setFont(TITLE);
            String title = "HC Kill Cam";
            text(paper, title, -width(paper, title) / 2,
                15, clear ? GOLD : new Color(0x72583c), clear);
          }
        } finally { paper.dispose(); }
      }
    }
    if (layout.shows(CHANNELS)) {
      Rectangle b = layout.bounds(CHANNELS);
      var bar = (Graphics2D) g.create(b.x, b.y, b.width, b.height);
      try {
        bar.scale(b.width / 519., b.height / 23.);
        fill(bar, STONE, 0, 0, 519, 23);
        bar.drawImage(art.get(1018), 0, 0, null);
        for (int i = 0; i < CHANNEL.length; i++) {
          int x = 3 + i * 62;
          bar.drawImage(art.get(i == 0 ? 3053 : 3051), x, 0, null);
          centerText(bar, CHANNEL[i], x + 28, 15, Color.WHITE);
        }
        bar.drawImage(art.get(3057), 437, 0, null);
        centerText(bar, "Report", 476, 15, Color.WHITE);
      } finally { bar.dispose(); }
    }
  }

  private void icon(Graphics2D g, PovLayout layout, int slot, int id) {
    if (layout.shows(slot)) fit(g, art.get(id), layout.x(slot), layout.y(slot),
        layout.w(slot), layout.h(slot), false, true);
  }

  private void orbs(Graphics2D g, PovLayout layout, Sample frame) {
    icon(g, layout, XP, 1196);
    icon(g, layout, WORLD, 1438);
    icon(g, layout, WORLD, 1439);
    icon(g, layout, WIKI, 2420);
    int[] v = frame.at(VITAL), recorded = frame.at(STATUS);
    if (v.length != 16) return;
    for (int i = 0; i < 4; i++) {
      if (!layout.shows(HP + i)) continue;
      Rectangle b = layout.bounds(HP + i);
      int cx = b.x + b.width - 17, cy = b.y + b.height / 2, value = max(0, min(999, PovStatus.value(v, i)));
      int percent = min(100, value * 100 / PovStatus.maximum(v, i));
      if (!stretch(g, 1071, b)) {
        g.setColor(Color.BLACK);
        g.fillRoundRect(b.x, cy - 14, b.width, 28, 22, 22);
      }
      int[] defaults = PovStatus.active(v, i) ? ACTIVE : ORBS;
      for (int j = 2 * i; j < 2 * i + 2; j++) {
        int id = recorded.length == 8 && recorded[j] > 0 ? recorded[j] : layout.orbIcon(j, defaults[j]);
        var image = art.get(id);
        fit(g, image == null ? art.get(defaults[j]) : image, cx, cy, 26, 26, true, true);
        if ((j & 1) == 0 && percent < 100) {
          Shape clip = g.getClip();
          g.clipRect(cx - 13, cy - 13, 26, 26 - 26 * percent / 100);
          center(g, art.get(1059), cx, cy);
          g.setClip(clip);
        }
      }
      centerText(g, "" + value, b.x + 15, cy + 10,
          new Color(min(255, (100 - percent) * 51 / 10), min(255, percent * 51 / 10), 0));
    }
  }

  private void map(Graphics2D g, PovLayout layout, Sample frame, BufferedImage terrain) {
    var m = frame.at(MINIMAP);
    double angle = (m.length == 2 ? m[0] : frame.at(CAM)[3]) * PI / 8192;
    if (layout.shows(MAP)) {
      Rectangle b = layout.bounds(MAP);
      var layer = (Graphics2D) g.create(b.x, b.y, b.width, b.height);
      try {
        layer.clip(new Ellipse2D.Double(0, 0, b.width, b.height));
        fill(layer, Color.BLACK, 0, 0, b.width, b.height);
        layer.translate(b.width / 2, b.height / 2);
        if (terrain != null && !clip.frames.isEmpty()) {
          layer.rotate(angle);
          markers(layer, frame, terrain, m.length == 2 ? m[1] / 256. : 4);
        }
      } finally { layer.dispose(); }
    }
    if (layout.shows(COMPASS)) {
      Rectangle b = layout.bounds(COMPASS);
      var dial = (Graphics2D) g.create(b.x, b.y, b.width, b.height);
      try {
        dial.clip(new Ellipse2D.Double(0, 0, b.width, b.height));
        dial.translate(b.width / 2, b.height / 2);
        dial.rotate(angle);
        center(dial, art.get(169), 0, 0);
      } finally { dial.dispose(); }
    }
    if (layout == FIXED || layout == EXPANDED) g.drawImage(art.get(1182), 545, 4, null);
    else if (layout.shows(MAP_FRAME)) stretch(g, 1177, layout.bounds(MAP_FRAME));
  }

  private void markers(Graphics2D g, Sample frame, BufferedImage terrain, double zoom) {
    var state = clip.stateAt(frame.t);
    var self = state.actor;
    int scene = clip.sceneAt(frame.t);
    var base = clip.location(scene);
    double x = ReplayScene.x(self), y = ReplayScene.y(self);
    double left = base.x - ReplayGround.RADIUS - x, bottom = base.y - ReplayGround.RADIUS - y;
    int side = (int) round(zoom * ReplayGround.SIDE);
    g.drawImage(terrain, (int) round(left * zoom), (int) round(-bottom * zoom) - side, side, side, null);
    for (var drop : clip.loot.drops) if (drop.visible(frame.t))
      dot(g, 0, left + drop.tile / ReplayGround.SIDE + .5, bottom + drop.tile % ReplayGround.SIDE + .5, zoom);
    int[] dots = frame.at(DOTS), dest = frame.at(DEST);
    int at = clip.crowd.frameAt(frame.t);
    if (at >= 0) {
      var crowd = clip.crowd.frames.get(at);
      if (clip.sceneAt(crowd.time) == scene)
        for (var member : crowd.members) {
          int role = member.model < 0 ? PovDots.sprite(dots, member.key) : 1;
          dot(g, role, ReplayScene.x(member.actor) - x, ReplayScene.y(member.actor) - y, zoom);
        }
    }
    if (state.npc != null)
      dot(g, 1, ReplayScene.x(state.npc.actor) - x, ReplayScene.y(state.npc.actor) - y, zoom);
    if (dest.length == 2) {
      int u = (int) round(dest[0] * zoom / 128), v = (int) round(-dest[1] * zoom / 128);
      if (art.get(422) != null) g.drawImage(art.get(422), u - 1, v - 15, null);
      else fill(g, Color.RED, u, v, 4, 4);
    }
    fill(g, Color.WHITE, -1, -1, 3, 3);
  }

  private void dot(Graphics2D g, int role, double dx, double dy, double zoom) {
    int x = (int) round(dx * zoom), y = (int) round(-dy * zoom);
    var image = art.get(300 | role << 16);
    if (image == null) fill(g, DOT[role], x - 1, y - 1, 3, 3);
    else center(g, image, x, y);
  }

  private static boolean extraPanel(int[] p) {
    return p.length == 6 && p[0] == 0 && p[3] > 0 && p[4] > 0;
  }

  private void logoutPanel(Graphics2D g, int cx, int y) {
    Color gold = new Color(0xff981f);
    g.setFont(NORMAL);
    centerText(g, "How much did you enjoy playing", cx, y+28, gold);
    centerText(g, "Old School RuneScape today?", cx, y+45, gold);
    for (int i = -2; i <= 2; i++) {
      int x = cx + i*37;
      stretch(g, 170, new Rectangle(x-16, y+60, 32, 36));
      stretch(g, 7530, new Rectangle(x-7, y+72-i*3, 15, 15));
    }
    centerText(g, "Use the buttons below to", cx, y+129, gold);
    centerText(g, "logout or switch worlds safely.", cx, y+147, gold);
    g.setFont(BOLD);
    for (int i = 0; i < 2; i++) {
      int top = y+163+i*48;
      tile(g, new Rectangle(cx-46, top, 94, 36), art.get(1048+i), false);
      g.drawImage(art.get(i == 0 ? 174 : 177), cx-72, top, null);
      g.drawImage(art.get(i == 0 ? 176 : 178), cx+36, top, null);
      centerText(g, i == 0 ? "World Switcher" : "Click here to logout", cx, top+22, Color.WHITE);
    }
    g.setFont(SMALL);
  }

  private void panel(Graphics2D g, PovLayout layout, Sample frame) {
    int[] p = frame.at(PANEL), v = frame.at(VITAL);
    int tab = p.length == 6 ? p[0] : 0;
    int[] rows = frame.at(ICONS);
    boolean quests = extraPanel(p) && rows.length >= 6 && rows[0] == PovQuests.TITLE;
    for (int i = 0; i < TABS.length; i++) {
      if (!layout.shows(TAB + i)) continue;
      Rectangle b = layout.bounds(TAB + i);
      if (i < GROUP.length && GROUP[i] == tab || extraPanel(p) && i == (quests ? 2 : 10)) {
        int id = !layout.classic() ? 1181 : i == 0 ? 1026 : i == 6 ? 1027 : 1030;
        if (id == 1026 || id == 1027)
          g.drawImage(art.get(id), b.x - (i == 0 ? 4 : 1), b.y, 38, b.height, null);
        else if (!stretch(g, id, b)) box(g, b, new Color(0x8c321b));
      }
      int base = i == 6 ? book(v) : i == 10 && !layout.classic() ? 542 : TABS[i];
      int icon = layout.tabIcon(i, base);
      icon(g, layout, TAB + i, art.get(icon) == null ? base : icon);
    }
    if (p.length != 6 || p[3] <= 0 || p[4] <= 0) return;
    int x = p[1], y = p[2], w = p[3], h = p[4];
    if (!layout.shows(BACKGROUND)) tile(g, new Rectangle(x, y, w, h), art.get(897), layout.transparent(CLEAR_SIDE));
    if (quests) PovQuests.draw(g, x, y, w, h, rows);
    else if (extraPanel(p)) logoutPanel(g, x+w/2, y);
    else if (tab == InterfaceID.STATS) {
      var levels = clip.displayLevels(frame.t);
      if (levels != null) g.drawImage(card.skills.draw(levels, art), x, y, w, h, null);
      else centerText(g, "Levels not recorded", x + w / 2, y + h / 2, GOLD);
    } else if (tab == InterfaceID.INVENTORY || tab == WORNITEMS) {
      boolean worn = tab == WORNITEMS;
      card.slots(g, x, y, worn, frame.at(worn ? GEAR : BAG), frame);
    } else if (tab == COMBAT_INTERFACE) {
      int[] gear = frame.at(GEAR), icons = frame.at(ICONS);
      int mid = x + w/2;
      for (int i = 0; i < icons.length; i += 6) if (icons[i] == 297) { mid += 10; break; }
      if (gear.length == 22) {
        String weapon = gear[8] == 0 ? "Unarmed" : options.item(gear[8]);
        if (weapon != null) centerText(g, javax.swing.plaf.basic.BasicGraphicsUtils.getClippedString(
            null, g.getFontMetrics(), weapon, w-38), mid, y+19, GOLD);
      }
      var stats = clip.displayLevels(frame.t);
      if (stats != null) centerText(g, "Combat Lvl: " + net.runelite.api.Experience.getCombatLevel(
          stats.base(0), stats.base(3), stats.base(6), stats.base(1), stats.base(15), stats.base(9), stats.base(12)),
          mid, y+35, GOLD);
      for (int i = 0; i < icons.length; i += 6) {
        int code = icons[i], left = icons[i+1], top = icons[i+2], width = icons[i+3], height = icons[i+4];
        int cx = left + width/2, cy = top + height/2;
        if (code >= 1141 && code <= 1158) {
          if (code != 1141 && code != 1150) continue;
          for (int j = i+6; j < icons.length; j += 6) if (icons[j] == code+8 && icons[j+5] == icons[i+5]) {
            int right = icons[j+1], bottom = icons[j+2];
            if (right-left < 6 || right-left > 184 || bottom-top < 6 || bottom-top > 54) break;
            for (int k = 0; k < 9; k++) {
              int u = k%3, r = k/3;
              tile(g, new Rectangle(u == 2 ? right : left+6*u, r == 2 ? bottom : top+6*r,
                  u == 1 ? right-left-6 : 6, r == 1 ? bottom-top-6 : 6), art.get(code+k), false);
            }
            if (icons[i+5] == (CombatInterface.RETALIATE_BACK & 65535)) {
              int tx = (right + left)/2 + 20;
              centerText(g, "Auto Retaliate", tx, top+19, GOLD);
              centerText(g, code == 1150 ? "(On)" : "(Off)", tx, top+32, GOLD);
            }
            break;
          }
        } else if (code == 297 || code >= 6796 && code <= 6803)
          tile(g, new Rectangle(left, top, width, height), art.get(code), false);
        else if (code > 0) {
          fit(g, art.get(code), left, top, width, height, false, true);
          int style = code - 233;
          if (style >= 0 && style < STYLES.length) {
            for (int j = 0; j < icons.length; j += 6)
              if (icons[j] <= -2 && icons[j+5] == icons[i+5]+1) style = -1;
            if (style >= 0) centerText(g, STYLES[style], cx, top+height+11, GOLD);
          }
        } else if (code == -1 && v.length == 16) {
          int energy = max(0, min(1000, v[5]));
          fill(g, new Color(0x2c2a23), left, top-1, width, height+2);
          fill(g, new Color(0x730606), left, top, width, height);
          fill(g, new Color(0x397d3b), left, top, (width * energy + 500) / 1000, height);
          centerText(g, "Special Attack (" + energy / 10 + "%)", cx, cy+5, v[7] != 0 ? Color.YELLOW : Color.WHITE);
        } else if (code <= -2 && code >= -1 - PovCapture.STYLES.length)
          centerText(g, PovCapture.STYLES[-2-code], cx, cy+5, GOLD);
      }
    } else {
      PovBooks.draw(g, art, tab, rows, v);
      if (tab == MAGIC_SPELLBOOK && h >= 250) {
        ReplayProfileCard.keycap(g, x+w/2-25, y+h-17, 50, 16, false, false, false);
        g.setFont(SMALL);
        centerText(g, "Filters", x+w/2, y+h-5, GOLD);
      }
    }
  }

  private void pointer(Graphics2D g, Sample frame, int[] mouse, int[] c, PovLayout layout) {
    Row event = frame.row(ACTION), click = frame.row(CLICKS);
    if (click != null && frame.t - click.t < 280 && click.v.length == 3) {
      int x = click.v[0], y = click.v[1], button = click.v[2], r = 5 + (frame.t - click.t) / 25;
      int age = frame.t - click.t;
      boolean action = event != null && abs(event.t - click.t) < 120 && event.v.length == 6
          && event.v[0] != WALK;
      var cross = button == 1 && inside(x, y, c, 6) && !layout.covers(x, y)
          ? art.get(299 | ((action ? 4 : 0) + min(3, age / 70)) << 16) : null;
      if (cross != null) center(g, cross, x, y);
      else if (frame.at(PovTrack.MENU).length == 0) {
        g.setColor(button == 3 ? Color.CYAN : button == 1 ? GOLD : Color.WHITE);
        g.drawOval(x - r, y - r, r * 2, r * 2);
      }
      if (button >= 4) text(g, button == 4 ? "+" : "-", x + 9, y - 5, Color.WHITE);
    }
    if (mouse.length == 3) {
      g.translate(mouse[0], mouse[1]);
      if (frame.at(PovTrack.MENU).length > 0) g.scale(.75, .75);
      g.setColor(mouse[2] == 0 ? Color.WHITE : GOLD);
      g.fill(ARROW);
      g.setColor(Color.BLACK);
      g.draw(ARROW);
    }
  }
}
