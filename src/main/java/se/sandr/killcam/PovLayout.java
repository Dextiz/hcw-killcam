package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.Rectangle;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;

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
  static final int CLEAR_CHAT = 1, CLEAR_SIDE = 2;
  static final int HEADER = 4, ART = HEADER + BOXES * 2;
  static final int SIZE = ART + 14 + 8;
  private static final int[] CLASSIC_TABS = {
    66, 67, 68, 69, 70, 71, 72, 50, 51, 52, 53, 54, 55, 56
  };
  private static final int[] MODERN_TABS = {59, 60, 61, 62, 63, 64, 65, 44, 45, 46, 35, 47, 48, 49};
  private static final int[] ORBS = {6, 7, 18, 26, 34, 49, 53};
  static final int[] ORB_ART = {11, 17, 22, 25, 30, 33, 38, 42};
  private static final int[] BAR_X = {4, 38, 71, 104, 137, 170, 204};
  private final int[] state;

  PovLayout(int[] state) {
    this.state = state;
  }

  boolean classic() {
    return state[0] == CLASSIC;
  }

  int width() {
    return state[1];
  }

  int height() {
    return state[2];
  }

  boolean transparent(int flag) {
    return (state[3] & flag) != 0;
  }

  int x(int i) {
    return state[HEADER + i * 2] >> 16;
  }

  int y(int i) {
    return (short) state[HEADER + i * 2];
  }

  int w(int i) {
    return state[HEADER + i * 2 + 1] >>> 16;
  }

  int h(int i) {
    return state[HEADER + i * 2 + 1] & 65535;
  }

  boolean shows(int i) {
    return w(i) > 0 && h(i) > 0;
  }

  Rectangle bounds(int i) {
    return new Rectangle(x(i), y(i), w(i), h(i));
  }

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

  int tabIcon(int i, int fallback) {
    return art(i, fallback);
  }

  int orbIcon(int i, int fallback) {
    return art(14 + i, fallback);
  }

  private int art(int index, int fallback) {
    int id = state[ART + index];
    return id == 0 ? fallback : id;
  }

  static int firstArt() {
    return ART;
  }

  static boolean supported(int mode) {
    return mode == CLASSIC || mode == MODERN;
  }

  static boolean valid(int[] state) {
    return PovSchema.layout(state);
  }

  void box(int i, int x, int y, int w, int h) {
    int slot = HEADER + 2 * i;
    if (!PovSchema.layoutBox(i, x, y, w, h, true)) {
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

  void read(Client c, int mode, int cw, int ch) {
    Arrays.fill(state, 0);
    state[0] = mode;
    state[1] = cw;
    state[2] = ch;
    state[3] =
        (c.getVarbitValue(VarbitID.CHATBOX_TRANSPARENCY) > 0 ? CLEAR_CHAT : 0)
            | (c.getVarbitValue(VarbitID.SIDE_TRANSPARENCY) > 0 ? CLEAR_SIDE : 0);
    readBox(c, InterfaceID.CHATBOX, 34, CHAT);
    readBox(c, InterfaceID.CHATBOX, 1, CHANNELS);
    readBox(c, mode, 30, MAP);
    readBox(c, mode, 29, COMPASS);
    readBox(c, mode, 32, MAP_FRAME);
    for (int i = 0; i < ORBS.length; i++) readBox(c, InterfaceID.ORBS, ORBS[i], XP + i);
    for (int i = 0; i < ORB_ART.length; i++)
      state[ART + 14 + i] = sprite(c.getWidget(InterfaceID.ORBS, ORB_ART[i]));
    readBox(c, mode, classic() ? 38 : 70, BACKGROUND);
    readBox(c, mode, classic() ? 58 : 50, UPPER);
    readBox(c, mode, classic() ? 42 : 36, LOWER);
    int[] tabs = classic() ? CLASSIC_TABS : MODERN_TABS;
    for (int i = 0; i < tabs.length; i++) readBox(c, mode, tabs[i], TAB + i);
  }

  static PovLayout legacy(int cw, int ch, int[] p, boolean classic) {
    var layout = new PovLayout(new int[SIZE]);
    layout.state[0] = classic ? CLASSIC : MODERN;
    layout.state[1] = cw;
    layout.state[2] = ch;
    layout.box(CHAT, 0, ch - 165, 519, 142);
    layout.box(CHANNELS, 0, ch - 23, 519, 23);
    layout.box(MAP, cw - 158, 8, 152, 152);
    layout.box(COMPASS, cw - 177, 5, 35, 35);
    layout.box(MAP_FRAME, cw - 182, 0, 182, 166);
    layout.box(XP, cw - 211, 27, 27, 27);
    layout.box(HP, cw - 211, 47, 57, 34);
    layout.box(PRAYER, cw - 211, 81, 57, 34);
    layout.box(RUN, cw - 201, 113, 57, 34);
    layout.box(SPECIAL, cw - 179, 138, 57, 34);
    layout.box(WORLD, cw - 34, 137, 30, 30);
    layout.box(WIKI, cw - 43, 173, 40, 14);
    boolean open = p.length == 6 && p[0] != 0;
    if (classic) {
      int x = open ? p[1] - 25 : cw - 241, y = open ? p[2] - 37 : ch - 335;
      layout.box(UPPER, x, y, 241, 37);
      layout.box(LOWER, x, y + 298, 241, 37);
      layout.box(BACKGROUND, x + 20, y + 27, 200, 281);
      for (int i = 0; i < 14; i++)
        layout.box(TAB + i, x + BAR_X[i % 7], y + (i < 7 ? 0 : 298), 33, 36);
    } else {
      boolean stacked = open ? ch - p[2] - p[4] >= 76 && ch - p[2] - p[4] <= 82 : cw < 1000;
      if (open) layout.box(BACKGROUND, p[1] - 7, p[2] - 7, 204, 275);
      int x = cw - (stacked ? 231 : 429), y = ch - (stacked ? 72 : 36);
      layout.box(UPPER, x, y, 231, 36);
      layout.box(LOWER, cw - (stacked ? 231 : 198), ch - 36, stacked ? 231 : 198, 36);
      for (int i = 0; i < 7; i++) layout.box(TAB + i, x + i * 33, y, 33, 36);
      layout.box(TAB + 7, cw - 132, ch - 36, 33, 36);
      layout.box(TAB + 8, cw - 198, ch - 36, 33, 36);
      layout.box(TAB + 9, cw - 165, ch - 36, 33, 36);
      layout.box(TAB + 10, cw - 28, 2, 26, 23);
      for (int i = 11; i < 14; i++) layout.box(TAB + i, cw - (14 - i) * 33, ch - 36, 33, 36);
    }
    return layout;
  }
}
