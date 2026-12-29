package se.sandr.killcam;

import static se.sandr.killcam.PovLayout.*;
import static se.sandr.killcam.PovProjectiles.*;
import static se.sandr.killcam.PovTrack.*;
import java.io.IOException;
import java.util.List;
import net.runelite.api.gameval.InterfaceID;
import static se.sandr.killcam.ReplayItems.*;

final class PovSchema {
  private PovSchema() {}

  static int[] visible(int id, int[] row) { return project(id, row, false); }

  // Local rows with hidden fields must never alias the public copy, even when the
  // hidden fields were already zero. A relay needs only the verdict and never writes.
  private static int[] project(int id, int[] v, boolean verify) {
    if (v.length == 0) return v;
    switch (id) {
      case ACTION:
        if (verify) return between(v[1], 0, 1) && (v[3] | v[4] | v[5]) == 0 ? v : null;
        return new int[] {v[0], v[1] == 0 ? 0 : 1, v[2], 0, 0, 0};
      case VITAL:
        if (verify) return (v[8] | v[13] | v[14] | v[15]) == 0 ? v : null;
        v = v.clone();
        v[8] = v[13] = v[14] = v[15] = 0;
        break;
      case MENU:
        if (verify) return v[4] == 0 && each(v, 6, 3, 0, 0) ? v : null;
        v = v.clone();
        v[4] = 0;
        for (int i = 6; i < v.length; i += 3) v[i] = 0;
        break;
      case HOVER:
      case OPTIONS:
        if (!verify) v = v.clone();
        for (int i = id == HOVER ? 3 : 1; i < v.length; i += 3) {
          if (v[i] != PERSON) continue;
          if (verify) return null;
          v[i] = v[i + 1] = v[i + 2] = 0;
        }
    }
    return v;
  }

  static final int EMPTY = 0, PERSON = 1, MONSTER = 2, ITEM = 3, OBJECT = 4, SPELL = 5, PRAYER = 6;

  static boolean between(int value, int min, int max) { return value >= min && value <= max; }

  private static boolean fields(int[] row, int offset, int[] limits) {
    for (int i = 0; i < limits.length; i += 2)
      if (!between(row[offset + i / 2], limits[i], limits[i + 1])) return false;
    return true;
  }

  static boolean each(int[] row, int offset, int step, int min, int max) {
    for (int i = offset; i < row.length; i += step)
      if (!between(row[i], min, max)) return false;
    return true;
  }

  static boolean valid(int type, int id, int level) {
    if (id < 0 || !between(level, 0, 65535)) return false;
    switch (type) {
      case EMPTY: return id == 0 && level == 0;
      case PERSON: return id <= 65535 && level <= 126;
      case MONSTER: return id <= 65535;
      case OBJECT: return id <= 0xfffff && level == 0;
      case ITEM: return between(id, 1, MAX_ID) && level == 0;
      case SPELL: return level == 0 && PovLabels.slot(InterfaceID.MAGIC_SPELLBOOK, id, 0) >= 0;
      case PRAYER:
        return level == 0 && between(id, InterfaceID.Prayerbook.PRAYER1 & 65535,
            InterfaceID.Prayerbook.PRAYER30 & 65535);
      default: return false;
    }
  }

  static boolean validMenu(int[] v) {
    if (!between(v[0], 0, 126)) return false;
    for (int i = 1; i < v.length; i += 3)
      if (!valid(v[i], v[i + 1], v[i + 2])) return false;
    return true;
  }

  private static final int[] HOVER_LIMITS = {1, PovLabels.VERB_COUNT - 1, 0, 510, 0, 126};
  private static final int[] TIP_LIMITS = {0, 65535, 1, 65535, 0, 16384, 0, 16384,
      40, 360, 14, 320, 0, 126};
  private static final int[] RUNE_LIMITS = {0, 999999999, 1, 9999};
  private static final int[] SHOT_LIMITS = {1, 65535, 0, 65535, 0, 250, 1, 250,
      -RANGE, RANGE, -RANGE, RANGE, -4096, 4096, 0, 2047};

  static boolean tooltip(int[] tip, int length) {
    if (length > tip.length || !between(length, 8, PovBooks.MAX) || (length - 8) % 3 != 0
        || !fields(tip, 1, TIP_LIMITS) || PovLabels.slot(tip[0], tip[1], tip[2]) < 0)
      return false;
    for (int i = 8; i < length; i += 3)
      if (!PovLabels.rune(tip[i]) || !fields(tip, i + 1, RUNE_LIMITS)) return false;
    return true;
  }

  static boolean projectile(int[] v) {
    return v.length == 8 && fields(v, 0, SHOT_LIMITS) && v[AGE] <= v[LIFE];
  }

  static boolean sound(int id, int dx, int dy, int range) {
    if (id < 0 || id >= 65535) return false;
    if (range == -1) return dx == 0 && dy == 0;
    return range >= 0 && range <= 255 && dx >= -255 && dx <= 255 && dy >= -255 && dy <= 255;
  }

  private static final int[] DRAG_LIMITS = {0, 27, 1, MAX_ID, -20, 20, -18, 18};

  private static boolean numbers(int[] v, boolean buffs) {
    for (int i = 0; i < v.length; i += PovNumbers.STEP) {
      int x = v[i + 1] >> 16, y = (short) v[i + 1], w = v[i + 2] >>> 16, h = v[i + 2] & 65535;
      if (v[i] > 0
          && v[i + 4] != 0
          && (!buffs || v[i + 4] != PovNumbers.ITEM || v[i] > MAX_ID)) return false;
      if (v[i] == 0
          || !between(v[i], -1_000_000_000, 65535)
          || !numericBox(x, y, w, h)
          || (v[i + 3] >>> 24) == 0
          || (v[i + 4] & 0xc0) != 0
          || (v[i + 4] >>> PovNumbers.SUFFIX) >= PovNumbers.UNITS.length()) return false;
    }
    return true;
  }

  // These checks also run in the standalone relay. Only the protocol constants are shared
  // with the client layout. They are inlined, so no client UI classes are loaded here.
  static boolean supportedLayout(int mode) { return mode == CLASSIC || mode == MODERN; }

  static boolean layoutBox(int slot, int x, int y, int w, int h, boolean present) {
    int maximum = slot >= MAP ? 640 : 16384, minimum = present ? 1 : 0;
    return between(x, -16384, 16384) && between(y, -16384, 16384)
        && between(w, minimum, maximum) && between(h, minimum, maximum);
  }

  static boolean validLayout(int[] state) {
    if (state.length != SIZE || !supportedLayout(state[0]) || !between(state[1], 16, 16384)
        || !between(state[2], 16, 16384) || (state[3] & ~3) != 0) return false;
    for (int i = 0; i < BOXES; i++) {
      int pos = state[HEADER + i * 2], size = state[HEADER + i * 2 + 1];
      if (!layoutBox(i, pos >> 16, (short) pos, size >>> 16, size & 65535, false)) return false;
    }
    return each(state, ART, 1, 0, 65535);
  }

  static boolean numericBox(int x, int y, int w, int h) {
    return between(x, -2048, 16384) && between(y, -128, 16384)
        && between(w, 1, 2048) && between(h, 1, 128);
  }

  static boolean viewport(int zoom, int x, int y, int w, int h, int cw, int ch) {
    return between(zoom, 1, 65536) && x >= 0 && y >= 0 && between(cw, 16, 16384)
        && between(ch, 16, 16384) && between(w, 16, cw - x) && between(h, 16, ch - y);
  }

  static final List<Integer> TABS = List.of(InterfaceID.INVENTORY, InterfaceID.WORNITEMS,
      InterfaceID.PRAYERBOOK, InterfaceID.MAGIC_SPELLBOOK, InterfaceID.STATS,
      InterfaceID.COMBAT_INTERFACE);

  static boolean tab(int id) { return TABS.contains(id); }

  private static final int[] PANEL_LIMITS = {-640, 16384, -640, 16384, 0, 640, 0, 640, 0, 1};
  private static final int[] ICON_LIMITS = {-256, 65535, -640, 16384, -640, 16384,
      1, 190, 1, 60, 0, 65535};
  private static final int[] VITAL_HEAD = {0, 10000, 0, 1000, 0, 1, 0, 1};
  private static final int[] VITAL_TAIL = {0, 1, 0, 15, -1, 65535, -1, 27};
  private static final int[] MENU_LIMITS = {0, 16383, 0, 16383, 1, 2048, 1, 16384};

  static void check(int id, int[] v, boolean shared) throws IOException {
    if (shared && (!shareable(id) || project(id, v, true) == null)) throw new IOException("Private Real View row");
    if (v.length != 0 && !valid(id, v, shared))
      throw new IOException(id == DROPS || id == BUFFS ? "POV numeric overlay" : "Invalid POV channel " + id);
  }

  private static boolean valid(int id, int[] v, boolean shared) {
    switch (id) {
      case CAM:
        return each(v, 0, 1, -131072, 131072) && between(v[3], 0, 16383) && between(v[4], 0, 5000)
            && viewport(v[5], v[6], v[7], v[8], v[9], v[10], v[11]);
      case MINIMAP: return between(v[0], 0, 16383) && (v[1] == 0 || between(v[1], 64, 8192));
      case LAYOUT: return validLayout(v);
      case SOUND: return sound(v[0], v[1], v[2], v[3]);
      case PROJECTILE: return projectile(v);
      case DRAG: return fields(v, 0, DRAG_LIMITS);
      case TOOLTIP: return tooltip(v, v.length);
      case DOTS: return each(v, 0, 2, 0, 65535) && each(v, 1, 2, 3, 6);
      case HOVER: return fields(v, 0, HOVER_LIMITS) && valid(v[3], v[4], v[5]);
      case OPTIONS: return validMenu(v);
      case BUFFS:
      case DROPS: return numbers(v, id == BUFFS);
      case STATUS: return each(v, 0, 1, 0, 65535);
      case BAG:
      case GEAR: return each(v, 0, 2, 0, MAX_ID) && each(v, 1, 2, 0, Integer.MAX_VALUE);
      case VITAL:
        if (!shared) return true;
        for (int i = 0; i < 4; i++) if (!between(v[i], 0, 255)) return false;
        return fields(v, 4, VITAL_HEAD) && fields(v, 9, VITAL_TAIL);
    }
    if (!shared) return each(v, 0, 1, -1000000, 1000000);
    switch (id) {
      case POINTER:
      case CLICKS:
        return between(v[0], 0, 16383) && between(v[1], 0, 16383)
            && between(v[2], id == CLICKS ? 1 : 0, 5);
      case ACTION:
        return between(v[0], 0, PovLabels.VERB_COUNT - 1) && between(v[2], 0, MAX_ID);
      case PANEL: return (v[0] == 0 || tab(v[0])) && fields(v, 1, PANEL_LIMITS);
      case ICONS:
        for (int i = 0; i < v.length; i += 6)
          if (v[i] == 0 || !fields(v, i, ICON_LIMITS)) return false;
        return true;
      case MENU:
        return fields(v, 0, MENU_LIMITS) && each(v, 5, 3, 1, PovLabels.VERB_COUNT - 1)
            && each(v, 7, 3, 0, MAX_ID);
      case DEST: return each(v, 0, 1, -32768, 32768);
      default: return false;
    }
  }
}
