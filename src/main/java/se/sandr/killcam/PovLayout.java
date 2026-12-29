package se.sandr.killcam;

import static se.sandr.killcam.PovLabels.ids;
import static se.sandr.killcam.PovSchema.*;
import java.awt.Rectangle;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;

@lombok.RequiredArgsConstructor
final class PovLayout {
  static final int CLASSIC = InterfaceID.TOPLEVEL_OSRS_STRETCH,
      MODERN = InterfaceID.TOPLEVEL_PRE_EOC;
  static final int CHAT = 0,
      CHANNELS = 1,
      MAP = 2,
      COMPASS = 3,
      MAP_FRAME = 4,
      XP = 5,
      HP = 6,
      PRAYER = 7,
      RUN = 8,
      SPECIAL = 9,
      WORLD = 10,
      WIKI = 11,
      BACKGROUND = 12,
      UPPER = 13,
      LOWER = 14,
      TAB = 15,
      BOXES = TAB + 14;
  static final int CLEAR_CHAT = 1, CLEAR_SIDE = 2, HEADER = 4, ART = HEADER + BOXES * 2;
  static final int SIZE = ART + 14 + 8;
  private static final int[] COMMON_CHILDREN = ids("common-widgets", 12);
  private static final int[] CLASSIC_CHILDREN = ids("classic-widgets", 17);
  private static final int[] MODERN_CHILDREN = ids("modern-widgets", 17);
  static final int[] ORB_ART = ids("orb-widgets", 8);
  private static final int[] BAR_X = {4, 38, 71, 104, 137, 170, 204};
  static final PovLayout FIXED = fixedFrame(false), EXPANDED = fixedFrame(true);
  private final int[] state;

  private PovLayout(int mode, int width, int height) {
    this(new int[SIZE]);
    state[0] = mode;
    state[1] = width;
    state[2] = height;
  }

  boolean classic() { return state[0] == CLASSIC; }

  int width() { return state[1]; }

  int height() { return state[2]; }

  static PovLayout at(PovTrack.Sample frame, int[] camera) {
    if (PovProjection.fixed(camera)) return PovProjection.expanded(camera) ? EXPANDED : FIXED;
    var recorded = frame.at(PovTrack.LAYOUT);
    if (recorded.length == SIZE && recorded[1] == camera[10] && recorded[2] == camera[11])
      return new PovLayout(recorded);
    var panel = frame.at(PovTrack.PANEL);
    return legacy(camera[10], camera[11], panel, panel.length == 6 && panel[5] == 0);
  }

  boolean transparent(int flag) { return (state[3] & flag) != 0; }

  int x(int i) { return state[HEADER + i * 2] >> 16; }

  int y(int i) { return (short) state[HEADER + i * 2]; }

  int w(int i) { return state[HEADER + i * 2 + 1] >>> 16; }

  int h(int i) { return state[HEADER + i * 2 + 1] & 65535; }

  boolean shows(int i) { return w(i) > 0 && h(i) > 0; }

  Rectangle bounds(int i) { return new Rectangle(x(i), y(i), w(i), h(i)); }

  boolean available() {
    return shows(MAP)
        || shows(CHANNELS)
        || shows(CHAT)
        || shows(UPPER)
        || shows(LOWER)
        || shows(BACKGROUND);
  }

  boolean contains(int i, int px, int py) {
    return px >= x(i) && px < x(i) + w(i) && py >= y(i) && py < y(i) + h(i);
  }

  boolean covers(int px, int py) {
    for (int i = 0; i < BOXES; i++) if (contains(i, px, py)) return true;
    return false;
  }

  int tabIcon(int i, int fallback) { return art(i, fallback); }

  int orbIcon(int i, int fallback) { return art(14 + i, fallback); }

  private int art(int index, int fallback) {
    int id = state[ART + index];
    return id == 0 ? fallback : id;
  }

  static boolean supported(int mode) { return supportedLayout(mode); }

  static boolean valid(int[] state) { return validLayout(state); }

  void box(int i, int x, int y, int w, int h) {
    int slot = HEADER + 2 * i;
    if (!layoutBox(i, x, y, w, h, true)) {
      state[slot] = state[slot + 1] = 0;
      return;
    }
    state[slot] = (x << 16) | (y & 65535);
    state[slot + 1] = (w << 16) | h;
  }

  private void readBox(Client c, int group, int child, int i) {
    Widget widget = c.getWidget(group, child);
    if (widget == null || widget.isHidden()) return;
    Rectangle b = widget.getBounds();
    box(i, b.x, b.y, b.width, b.height);
    if (i >= TAB && shows(i)) state[ART + i - TAB] = sprite(widget);
  }

  static int sprite(Widget w) {
    if (w == null || w.isHidden()) return 0;
    int id = w.getSpriteId();
    return id > 0 && id < 65536 ? id : 0;
  }

  static void orbSprites(Client c, int[] target, int offset) {
    for (int i = 0; i < ORB_ART.length; i++)
      target[offset + i] = sprite(c.getWidget(InterfaceID.ORBS, ORB_ART[i]));
  }

  void read(Client c, int mode, int cw, int ch, int[] orbs) {
    Arrays.fill(state, 0);
    state[0] = mode;
    state[1] = cw;
    state[2] = ch;
    state[3] =
        (c.getVarbitValue(VarbitID.CHATBOX_TRANSPARENCY) > 0 ? CLEAR_CHAT : 0)
            | (c.getVarbitValue(VarbitID.SIDE_TRANSPARENCY) > 0 ? CLEAR_SIDE : 0);
    int[] children = classic() ? CLASSIC_CHILDREN : MODERN_CHILDREN;
    for (int i = 0; i < BOXES; i++) {
      int group = i < MAP ? InterfaceID.CHATBOX : i >= XP && i <= WIKI ? InterfaceID.ORBS : mode;
      int child = i < BACKGROUND ? COMMON_CHILDREN[i] : children[i - BACKGROUND];
      readBox(c, group, child, i);
    }
    if (orbs == null) orbSprites(c, state, ART + 14);
    else System.arraycopy(orbs, 0, state, ART + 14, ORB_ART.length);
  }

  private static PovLayout window(int cw, int ch, boolean classic) {
    var layout = new PovLayout(classic ? CLASSIC : MODERN, cw, ch);
    layout.box(CHAT, 0, ch - 165, 519, 142);
    layout.box(CHANNELS, 0, ch - 23, 519, 23);
    return layout;
  }

  private void classicTabs(int x, int y) {
    for (int i = 0; i < 14; i++)
      box(TAB + i, x + BAR_X[i % 7], y + (i < 7 ? 0 : 298), 33, 36);
  }

  private void placeOrbs(int x, int y) {
    box(XP, x, y, 27, 27);
    box(HP, x, y + 20, 57, 34);
    box(PRAYER, x, y + 54, 57, 34);
    box(RUN, x + 10, y + 86, 57, 34);
    box(SPECIAL, x + 32, y + 111, 57, 34);
  }

  private static PovLayout fixedFrame(boolean expanded) {
    var layout = window(PovProjection.FIXED_WIDTH, PovProjection.FIXED_HEIGHT, true);
    if (expanded) layout.box(CHAT, 0, 0, 0, 0);
    layout.box(MAP, 569, 9, 147, 151);
    layout.box(COMPASS, 545, 4, 32, 33);
    layout.box(BACKGROUND, 542, 204, 201, 262);
    layout.classicTabs(522, 168);
    layout.placeOrbs(516, 21);
    layout.box(WORLD, 735, 107, 30, 30);
    layout.box(WIKI, 724, 143, 40, 14);
    return layout;
  }

  static PovLayout legacy(int cw, int ch, int[] p, boolean classic) {
    var layout = window(cw, ch, classic);
    layout.box(MAP, cw - 158, 8, 152, 152);
    layout.box(COMPASS, cw - 177, 5, 35, 35);
    layout.box(MAP_FRAME, cw - 182, 0, 182, 166);
    layout.placeOrbs(cw - 211, 27);
    layout.box(WORLD, cw - 34, 137, 30, 30);
    layout.box(WIKI, cw - 43, 173, 40, 14);
    boolean open = p.length == 6 && p[0] != 0;
    if (classic) {
      int x = open ? p[1] - 25 : cw - 241, y = open ? p[2] - 37 : ch - 335;
      layout.box(UPPER, x, y, 241, 37);
      layout.box(LOWER, x, y + 298, 241, 37);
      layout.box(BACKGROUND, x + 20, y + 27, 200, 281);
      layout.classicTabs(x, y);
    } else {
      boolean stacked = open ? ch - p[2] - p[4] >= 76 && ch - p[2] - p[4] <= 82 : cw < 1000;
      if (open) layout.box(BACKGROUND, p[1] - 7, p[2] - 7, 204, 275);
      int x = cw - (stacked ? 231 : 429), y = ch - (stacked ? 72 : 36);
      layout.box(UPPER, x, y, 231, 36);
      layout.box(LOWER, cw - (stacked ? 231 : 198), ch - 36, stacked ? 231 : 198, 36);
      for (int i = 0; i < 7; i++) layout.box(TAB + i, x + i * 33, y, 33, 36);
      for (int i = 7; i < 14; i++) {
        if (i == 10) layout.box(TAB + i, cw - 28, 2, 26, 23);
        else {
          int column = i == 7 ? 4 : 14 - i;
          layout.box(TAB + i, cw - column * 33, ch - 36, 33, 36);
        }
      }
    }
    return layout;
  }
}
