package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.PovLayout.*;

import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.util.Map;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.SpriteID.Miscgraphics;
import net.runelite.client.ui.FontManager;

final class PovFixed {
  private static final int[] FRAME = {
    1017, 1018, 1031, 1032, 1033, 1034, 1035, 1036, 1037, 1038, 1039, 1441, 4, 1182, 169, 1611,
    1071, 1059, 1060, 1063, 1065, 1607, 1067, 1068, 1070, 1610, 1196, 1438, 1439, 2420, 3051, 3053,
    3057, 316, 1026, 1027, 1030, 1064, 1069, 1058, 1066, 1608, 300, 422
  };
  private static final int[] RESIZABLE_ART = {1177, 1173, 1174, 1175, 1176, 1180, 1181, 897, 542, 1028, 1029, 1191};
  private static final int[][] MAP_BUTTONS = {
      {1196, XP, 516, 21, 27, 27}, {1438, WORLD, 735, 107, 30, 30},
      {1439, WORLD, 735, 107, 30, 30}, {2420, WIKI, 724, 143, 40, 14}
  };
  static final int[] TABS = {168, 898, 899, 900, 901, 902, 903, 904, 905, 1709, 907, 908, 909, 910};
  private static final int[] BOOKS = {903, 1580, 1581, 1708};
  private static final int[] GEAR_BUTTONS = {675, 1090, 912, 1343};
  static final int[] GEAR_X = {95, 54, 95, 136, 39, 95, 151, 95, 39, 95, 151};
  private static final int[] GEAR_LINKS = {0, 2, 2, 5, 5, 7, 7, 9, 4, 8, 6, 10, 4, 5, 5, 6, 1, 2, 2, 3};
  static final int[] GEAR_Y = {22, 61, 61, 61, 100, 100, 100, 140, 180, 180, 180};
  private static final int[] TAB_X = {526, 560, 593, 626, 659, 692, 726};
  private static final String[] CHANNEL_NAMES = {
    "All", "Game", "Public", "Private", "Channel", "Clan", "Trade"
  };
  private static final int[] OX = {516, 516, 526, 548}, OY = {41, 75, 107, 132};
  static final int NAME_ROW = 22;

  enum ChatStyle {
    PAPER,
    TRANSPARENT
  }

  private static final String CHAT_TITLE = KillCamPlugin.REPLAY_TITLE;
  private static final BufferedImage[] PAPER_TITLES = engravings(false),
      CLEAR_TITLES = engravings(true);
  private static final Color STONE = new Color(64, 55, 43), PAPER = new Color(211, 194, 163);
  private static final Color[] ORB_INK = orbInk();

  private static BufferedImage[] engravings(boolean transparent) {
    return new BufferedImage[] {
      engravedTitle(48, transparent), engravedTitle(32, transparent), engravedTitle(16, transparent)
    };
  }

  private static BufferedImage engravedTitle(int size, boolean transparent) {
    var glyphs =
        FontManager.getRunescapeBoldFont()
            .deriveFont((float) size)
            .createGlyphVector(new FontRenderContext(null, false, false), CHAT_TITLE);
    Rectangle ink = glyphs.getPixelBounds(null, 0, 0);
    int w = ink.width + 3, h = ink.height + 3;
    var mask = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = mask.createGraphics();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      g.drawGlyphVector(glyphs, 1 - ink.x, 1 - ink.y);
    } finally {
      g.dispose();
    }
    var title = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    final int shadow = transparent ? 0xf0201007 : 0xdf341b05,
        face = transparent ? 0xffffd777 : 0xa83c2009,
        edge = transparent ? 0xfbce9044 : 0x844a280a,
        light = transparent ? 0xeaffedbb : 0xb6fff2ca;
    int minX = w, minY = h, maxX = -1, maxY = -1;
    for (int y = 1; y < h - 1; y++)
      for (int x = 1; x < w - 1; x++) {
        boolean above = mask.getRGB(x, y - 1) != 0, left = mask.getRGB(x - 1, y) != 0;
        if (mask.getRGB(x, y) == 0) {
          if (!above && !left) continue;
          title.setRGB(x, y, light);
        } else if (!above || !left) title.setRGB(x, y, shadow);
        else if (mask.getRGB(x, y + 1) == 0 || mask.getRGB(x + 1, y) == 0) title.setRGB(x, y, edge);
        else title.setRGB(x, y, face);
        minX = Math.min(minX, x);
        maxX = Math.max(maxX, x);
        minY = Math.min(minY, y);
        maxY = Math.max(maxY, y);
      }
    if (maxX < 0) return title;
    return title.getSubimage(minX - 1, minY - 1, maxX - minX + 3, maxY - minY + 3);
  }

  private static Color[] orbInk() {
    Color[] gradient = new Color[101];
    for (int p = 0; p <= 100; p++) {
      gradient[p] = new Color(255 - Math.max(0, p - 50) * 255 / 50, Math.min(255, p * 255 / 50), 0);
    }
    return gradient;
  }

  private final Map<Integer, BufferedImage> art;
  private final PovTrack tape;
  private final String playerPrompt;
  private final boolean legacyClassic;
  private int[] cachedState, cachedPanel;
  private PovLayout cached;
  private volatile PaperFrame paper;

  private static final class PaperFrame {
    final BufferedImage image, background, up, down;
    final RenderingHints hints;
    final int width, height;

    PaperFrame(BufferedImage image, BufferedImage background, BufferedImage up, BufferedImage down,
        RenderingHints hints, int width, int height) {
      this.image = image;
      this.background = background;
      this.up = up;
      this.down = down;
      this.hints = hints;
      this.width = width;
      this.height = height;
    }

    boolean matches(int w, int h, BufferedImage bg, BufferedImage u, BufferedImage d, RenderingHints current) {
      return width == w && height == h && background == bg && up == u
          && down == d && hints.equals(current);
    }
  }

  static int sprite(int id, int index) {
    return id | index << 16;
  }

  private static String two(int value) {
    return value < 10 ? "0" + value : Integer.toString(value);
  }

  PovFixed(PovTrack tape, Map<Integer, BufferedImage> art, String player, boolean resize) {
    this.art = art;
    this.tape = tape;
    this.playerPrompt = player + ": ";
    for (int id : FRAME) art.put(id, null);
    int statusLimit = art.size() + 32;
    for (Row row : tape.rows(STATUS))
      for (int id : row.v) if (id > 0 && art.size() < statusLimit) art.put(id, null);
    for (int id : TABS) art.put(id, null);
    for (Row row : tape.rows(VITAL)) if (row.v.length == 16) art.put(book(row.v), null);
    if (tape.rows(PANEL).stream().anyMatch(r -> selected(r.v) == 4)) {
      art.put(Miscgraphics.EQUIPMENT_SLOT_TILE, null);
      art.put(Miscgraphics.IRON_RIVETS_VERTICAL, null);
      art.put(Miscgraphics.IRON_RIVETS_HORIZONTAL, null);
      for (int id : GEAR_BUTTONS) art.put(id, null);
    }
    for (int i = 0; i < 8; i++) art.put(sprite(299, i), null);
    art.put(sprite(316, 1), null);
    for (int i = 1; i <= 6; i++) art.put(sprite(300, i), null);
    boolean classic = false;
    if (resize) {
      for (int id : RESIZABLE_ART) art.put(id, null);
      int end = art.size() + 72;
      for (Row row : tape.rows(LAYOUT))
        for (int i = firstArt(); i < row.v.length && art.size() < end; i++)
          if (row.v[i] > 0) art.put(row.v[i], null);
      for (Row row : tape.rows(PANEL)) {
        int[] panel = row.v, camera = tape.at(CAM, row.t);
        if (panel.length != 6 || panel[0] == 0 || panel[5] != 1 || camera.length != 12) continue;
        int dx = camera[10] - panel[1] - panel[3], dy = camera[11] - panel[2] - panel[4];
        if (dx == 26 && dy == 37) {
          classic = true;
          break;
        }
        if (dx == 7 && (dy == 43 || dy == 79)) break;
      }
    }
    legacyClassic = classic;
  }

  void draw(Graphics2D g, int id, int x, int y) {
    BufferedImage image = art.get(id);
    if (image != null) g.drawImage(image, x, y, null);
  }

  void centered(Graphics2D g, int id, int x, int y, int w, int h) {
    PovPaint.centerInBox(g, art.get(id), x, y, w, h);
  }

  PovLayout layout(Sample frame) {
    int[] cam = frame.at(CAM), state = frame.at(LAYOUT), panel = frame.at(PANEL);
    if (cached != null
        && cachedState == state
        && cachedPanel == panel
        && cached.width() == cam[10]
        && cached.height() == cam[11]) return cached;
    cachedState = state;
    cachedPanel = panel;
    cached =
        state.length == SIZE && state[1] == cam[10] && state[2] == cam[11]
            ? new PovLayout(state)
            : legacy(cam[10], cam[11], panel, legacyClassic);
    return cached;
  }

  private void stretch(Graphics2D g, PovLayout layout, int slot, int id) {
    BufferedImage image = art.get(id);
    if (image != null && layout.shows(slot))
      g.drawImage(image, layout.x(slot), layout.y(slot), layout.w(slot), layout.h(slot), null);
  }

  private void icon(Graphics2D g, PovLayout layout, int slot, int id) {
    if (layout.shows(slot))
      centered(g, id, layout.x(slot), layout.y(slot), layout.w(slot), layout.h(slot));
  }

  private static void tiled(Graphics2D g, BufferedImage texture, int x, int y, int w, int h) {
    if (texture == null || w <= 0 || h <= 0) return;
    Shape clip = g.getClip();
    g.clipRect(x, y, w, h);
    for (int dy = 0; dy < h; dy += texture.getHeight())
      for (int dx = 0; dx < w; dx += texture.getWidth()) g.drawImage(texture, x + dx, y + dy, null);
    g.setClip(clip);
  }

  void paint(Graphics2D g, Sample frame, PovMinimap map, PovLayout layout, PovMinimap.FixedClips clips) {
    int t = frame.t;
    int[] panel = frame.at(PANEL), vitals = frame.at(VITAL);
    if (layout == null) {
      g.setColor(STONE);
      g.fillRect(516, 0, 249, 503);
      g.setColor(Color.BLACK);
      g.fillRect(516, 4, 249, 163);
      g.fillRect(0, 0, 516, 4);
      g.fillRect(0, 4, 4, PovProjection.fixedBottom(frame.at(CAM)) - 4);
      draw(g, 4, 0, 4);
      draw(g, 1039, 0, 0);
      draw(g, 1441, 717, 0);
      draw(g, 1033, 516, 205);
      draw(g, 1034, 519, 338);
      draw(g, 1035, 737, 205);
      draw(g, 1031, 547, 205);
      draw(g, 1032, 519, 466);
      draw(g, 1036, 516, 167);
    }
    PovMinimap.paint(g, art, frame, map, layout, clips);
    if (layout == null) {
      draw(g, 1037, 516, 4);
      draw(g, 1038, 717, 4);
      draw(g, 1611, 516, 160);
      draw(g, 1182, 545, 4);
    } else stretch(g, layout, MAP_FRAME, 1177);
    for (int[] button : MAP_BUTTONS) {
      if (layout == null) centered(g, button[0], button[2], button[3], button[4], button[5]);
      else icon(g, layout, button[1], button[0]);
    }
    g.setFont(PovPaint.SMALL);
    if (vitals.length == 16) orbs(g, vitals, layout, t);
    if (layout == null) {
      tabs(g, panel, vitals);
      channels(g, 0, 480, 519, 23, t);
      if (!PovProjection.expanded(frame.at(CAM))) chat(g, 0, 338, 519, 142, ChatStyle.PAPER);
      return;
    }
    int channel = CHANNELS, chatBox = CHAT;
    channels(g, layout.x(channel), layout.y(channel), layout.w(channel), layout.h(channel), t);
    chat(g, layout.x(chatBox), layout.y(chatBox), layout.w(chatBox), layout.h(chatBox),
        layout.transparent(CLEAR_CHAT) ? ChatStyle.TRANSPARENT : ChatStyle.PAPER);
    if (layout.shows(BACKGROUND)) {
      int x = layout.x(BACKGROUND),
          y = layout.y(BACKGROUND),
          w = layout.w(BACKGROUND),
          h = layout.h(BACKGROUND);
      var alpha = g.getComposite();
      if (layout.transparent(CLEAR_SIDE)) g.setComposite(AlphaComposite.SrcOver.derive(.5f));
      if (art.get(897) == null) {
        g.setColor(new Color(61, 52, 43));
        g.fillRect(x, y, w, h);
      } else tiled(g, art.get(897), x, y, w, h);
      g.setComposite(alpha);
      if (!layout.classic()) {
        g.setColor(new Color(30, 26, 22, 190));
        g.drawRect(x - 1, y - 1, w + 1, h + 1);
        g.setColor(new Color(145, 133, 109, 170));
        g.drawRect(x, y, w - 1, h - 1);
      }
    }
    if (layout.classic()) {
      int x = layout.x(UPPER), y = layout.y(UPPER) + 37;
      if (layout.shows(UPPER)) {
        draw(g, 1175, x + 2, y);
        draw(g, 1176, x + 212, y);
      }
      stretch(g, layout, UPPER, 1173);
      stretch(g, layout, LOWER, 1174);
    } else {
      tiled(g, art.get(1180), layout.x(LOWER), layout.y(LOWER), layout.w(LOWER), layout.h(LOWER));
      tiled(g, art.get(1180), layout.x(UPPER), layout.y(UPPER), layout.w(UPPER), layout.h(UPPER));
    }
    int selected = selected(panel);
    for (int i = 0; i < 14; i++) {
      int slot = TAB + i;
      if (!layout.shows(slot)) continue;
      int fallback =
          i == 6 ? book(vitals) : i == 10 && !layout.classic() ? 542 : TABS[i];
      int id = layout.tabIcon(i, fallback);
      if (i == selected) {
        if (!layout.classic()) stretch(g, layout, slot, 1181);
        else if (i == 0 || i == 6)
          draw(g, i == 0 ? 1026 : 1027, layout.x(slot) - (i == 0 ? 4 : 1), layout.y(slot));
        else stretch(g, layout, slot, 1030);
      }
      icon(g, layout, slot, art.get(id) == null ? fallback : id);
    }
  }

  void orbs(Graphics2D g, int[] v, PovLayout layout, int t) {
    int[] status = tape.at(STATUS, t);
    for (int i = 0; i < 4; i++) {
      int x = OX[i], y = OY[i], max = PovStatus.maximum(v, i);
      if (layout != null) {
        if (!layout.shows(HP + i)) continue;
        x = layout.x(HP + i);
        y = layout.y(HP + i);
      }
      int value = Math.max(0, Math.min(999, PovStatus.value(v, i)));
      int percent = Math.min(100, value * 100 / max);
      int fill =
          i == 0
              ? 1060
              : i == 1
                  ? (v[9] != 0 ? 1066 : 1063)
                  : i == 2 ? (v[6] != 0 ? 1065 : 1064) : (v[7] != 0 ? 1608 : 1607);
      int icon =
          i == 0
              ? 1067
              : i == 1 ? (v[9] != 0 ? 1058 : 1068) : i == 2 ? (v[6] != 0 ? 1070 : 1069) : 1610;
      if (layout != null) {
        int f = layout.orbIcon(2 * i, fill), s = layout.orbIcon(2 * i + 1, icon);
        if (art.get(f) != null) fill = f;
        if (art.get(s) != null) icon = s;
      }
      if (status.length == 8) {
        if (art.get(status[i * 2]) != null) fill = status[i * 2];
        if (art.get(status[i * 2 + 1]) != null) icon = status[i * 2 + 1];
      }
      draw(g, 1071, x, y);
      centered(g, fill, x + 27, y + 4, 26, 26);
      if (percent < 100) {
        Shape clip = g.getClip();
        g.clipRect(x + 27, y + 4, 26, 26 - 26 * percent / 100);
        centered(g, 1059, x + 27, y + 4, 26, 26);
        g.setClip(clip);
      }
      centered(g, icon, x + 27, y + 4, 26, 26);
      PovPaint.centerText(g, Integer.toString(value), x + 15, y + 27, ORB_INK[percent]);
    }
  }

  static int selected(int[] panel) {
    if (panel.length != 6) return -1;
    switch (panel[0]) {
      case InterfaceID.COMBAT_INTERFACE:
        return 0;
      case InterfaceID.STATS:
        return 1;
      case InterfaceID.INVENTORY:
        return 3;
      case InterfaceID.WORNITEMS:
        return 4;
      case InterfaceID.PRAYERBOOK:
        return 5;
      case InterfaceID.MAGIC_SPELLBOOK:
        return 6;
      default:
        return -1;
    }
  }

  static int book(int[] v) {
    return v.length == 16 && v[10] >= 0 && v[10] < BOOKS.length ? BOOKS[v[10]] : 903;
  }

  private void tabs(Graphics2D g, int[] panel, int[] vitals) {
    int selected = selected(panel);
    if (selected >= 0) {
      int id = selected == 0 ? 1026 : selected == 6 ? 1027 : 1030;
      int x = selected == 0 ? 522 : selected == 6 ? 725 : TAB_X[selected];
      int width = selected == 0 || selected == 6 ? 38 : 33;
      BufferedImage stone = art.get(id);
      if (stone != null) g.drawImage(stone, x, 168, width, 36, null);
    }
    for (int i = 0; i < 7; i++) {
      centered(g, i == 6 ? book(vitals) : TABS[i], TAB_X[i], 168, 33, 36);
      centered(g, TABS[7 + i], TAB_X[i], 466, 33, 36);
    }
  }

  void equipment(Graphics2D g, int x, int y) {
    for (int i = 0; i < GEAR_LINKS.length; i += 2)
      link(g, x, y, GEAR_LINKS[i], GEAR_LINKS[i + 1]);
    for (int i = 0; i < GEAR_BUTTONS.length; i++) {
      int left = x + 7 + i * 45;
      slot(g, left, y + 208, 40);
      centered(g, GEAR_BUTTONS[i], left, y + 208, 40, 40);
    }
  }

  private void link(Graphics2D g, int x, int y, int from, int to) {
    boolean vertical = GEAR_X[from] == GEAR_X[to];
    BufferedImage bar =
        art.get(vertical ? Miscgraphics.IRON_RIVETS_VERTICAL : Miscgraphics.IRON_RIVETS_HORIZONTAL);
    if (bar == null) return;
    int w = bar.getWidth(), h = bar.getHeight();
    int length = (vertical ? GEAR_Y[to] - GEAR_Y[from] : GEAR_X[to] - GEAR_X[from]) - 36;
    x += GEAR_X[from] + (vertical ? -w / 2 : 18);
    y += GEAR_Y[from] + (vertical ? 18 : -h / 2);
    while (length > 0) {
      int dx = vertical ? w : Math.min(length, w), dy = vertical ? Math.min(length, h) : h;
      g.drawImage(bar, x, y, x + dx, y + dy, 0, 0, dx, dy, null);
      if (vertical) {
        y += dy;
        length -= dy;
      } else {
        x += dx;
        length -= dx;
      }
    }
  }

  void gearSlot(Graphics2D g, int cx, int cy) {
    if (art.get(Miscgraphics.EQUIPMENT_SLOT_TILE) == null) slot(g, cx - 18, cy - 18, 36);
    else centered(g, Miscgraphics.EQUIPMENT_SLOT_TILE, cx - 18, cy - 18, 36, 36);
  }

  static void slot(Graphics2D g, int x, int y, int side) {
    g.setColor(new Color(32, 27, 22));
    g.fillRect(x, y, side, side);
    g.setColor(new Color(121, 112, 91));
    g.drawRect(x + 1, y + 1, side - 3, side - 3);
    g.setColor(new Color(78, 73, 65));
    g.fillRect(x + 2, y + 2, side - 4, side - 4);
    g.setColor(new Color(56, 50, 43));
    g.drawLine(x + 1, y + side - 2, x + side - 2, y + side - 2);
    g.drawLine(x + side - 2, y + 2, x + side - 2, y + side - 2);
  }

  void channels(Graphics2D graphics, int x0, int y0, int w, int h, int t) {
    if (w < 1 || h < 1) return;
    Graphics2D g = (Graphics2D) graphics.create(x0, y0, w, h);
    try {
      g.scale(w / 519., h / 23.);
      g.setColor(STONE);
      g.fillRect(0, 0, 519, 23);
      draw(g, 1018, 0, 0);
      for (int i = 0; i < CHANNEL_NAMES.length; i++) {
        int x = 3 + 62 * i;
        draw(g, i == 0 ? 3053 : 3051, x, 0);
        PovPaint.centerText(g, CHANNEL_NAMES[i], x + 28, 15, Color.WHITE);
      }
      draw(g, 3057, 437, 0);
      PovPaint.centerText(g, "00:00:" + two(t / 1000), 476, 15, Color.WHITE);
    } finally {
      g.dispose();
    }
  }

  void chat(Graphics2D graphics, int x, int y, int w, int h, ChatStyle style) {
    if (w < 48 || h < 42) return;
    if (style == ChatStyle.PAPER && cacheable(graphics, w, h)) {
      BufferedImage background = art.get(1017), up = art.get(316), down = art.get(sprite(316, 1));
      RenderingHints hints = graphics.getRenderingHints();
      PaperFrame frame = paper;
      if (frame == null || !frame.matches(w, h, background, up, down, hints)) {
        paper = new PaperFrame(null, background, up, down, hints, w, h);
        paintChat(graphics, x, y, w, h, false);
        return;
      }
      if (frame.image == null) {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
          g.setRenderingHints(hints);
          paintChat(g, 0, 0, w, h, false);
        } finally { g.dispose(); }
        frame = new PaperFrame(image, background, up, down, hints, w, h);
        paper = frame;
      }
      graphics.drawImage(frame.image, x, y, null);
      return;
    }
    paintChat(graphics, x, y, w, h, style == ChatStyle.TRANSPARENT);
  }

  private static boolean cacheable(Graphics2D graphics, int w, int h) {
    if ((long) w * h > 768 * 512 || !AlphaComposite.SrcOver.equals(graphics.getComposite())) return false;
    var t = graphics.getTransform();
    return t.getScaleX() == 1 && t.getScaleY() == 1 && t.getShearX() == 0 && t.getShearY() == 0
        && t.getTranslateX() == Math.rint(t.getTranslateX()) && t.getTranslateY() == Math.rint(t.getTranslateY());
  }

  private void paintChat(Graphics2D graphics, int x, int y, int w, int h, boolean transparent) {
    Graphics2D g = (Graphics2D) graphics.create(x, y, w, h);
    try {
      if (transparent) {
        g.setPaint(
            new GradientPaint(0, 0, new Color(30, 22, 15, 0), 0, h, new Color(30, 22, 15, 134)));
        g.fillRect(0, 0, w, h);
      } else {
        g.setColor(PAPER);
        g.fillRect(0, 0, w, h);
        BufferedImage background = art.get(1017);
        if (background != null) g.drawImage(background, 0, 0, w, h, null);
      }
      g.setColor(new Color(38, 33, 27));
      g.fillRect(w - 23, 7, 16, h - 30);
      g.setColor(new Color(78, 66, 51));
      g.fillRect(w - 22, 22, 14, h - 61);
      g.setColor(new Color(114, 98, 76));
      g.fillRect(w - 22, 23, 1, h - 62);
      draw(g, 316, w - 23, 7);
      draw(g, sprite(316, 1), w - 23, h - 39);
      g.setFont(PovPaint.NORMAL);
      g.setColor(new Color(101, 86, 67));
      g.drawLine(8, h - NAME_ROW, w - 10, h - NAME_ROW);
      print(g, playerPrompt, 10, h - 8, transparent, Color.BLACK, Color.WHITE);
      print(
          g,
          "*",
          10 + g.getFontMetrics().stringWidth(playerPrompt),
          h - 8,
          transparent,
          new Color(0, 0, 195),
          new Color(140, 193, 255));
      int width = w - 36, height = h - NAME_ROW - 8;
      g.clipRect(9, 7, width, height);
      for (BufferedImage title : transparent ? CLEAR_TITLES : PAPER_TITLES) {
        if (title.getWidth() > width || title.getHeight() > height) continue;
        g.drawImage(
            title,
            9 + (width - title.getWidth()) / 2,
            7 + (height - title.getHeight() + 1) / 2,
            null);
        break;
      }
    } finally {
      g.dispose();
    }
  }

  private static void print(
      Graphics2D g, String value, int x, int y, boolean transparent, Color dark, Color light) {
    if (transparent) PovHud.text(g, value, x, y, light);
    else {
      g.setColor(dark);
      g.drawString(value, x, y);
    }
  }

  boolean click(Graphics2D g, int button, boolean red, int age, int x, int y, PovLayout layout, int bottom) {
    if (button != 1 || age < 0 || age >= 310) return false;
    if (layout != null ? layout.covers(x, y) : x < 4 || y < 4 || x >= 516 || y >= bottom) {
      g.setColor(new Color(255, 218, 87, 200 - age * 200 / 310));
      int radius = 5 + age / 34;
      g.drawOval(x - radius, y - radius, 2 * radius, 2 * radius);
      return true;
    }
    int id = sprite(299, (red ? 4 : 0) + Math.min(3, age / 80));
    if (art.get(id) == null) return false;
    centered(g, id, x - 8, y - 8, 16, 16);
    return true;
  }
}
