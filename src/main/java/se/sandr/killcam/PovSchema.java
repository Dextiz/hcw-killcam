package se.sandr.killcam;

import static se.sandr.killcam.PovProjectiles.*;
import static se.sandr.killcam.PovTrack.*;

import java.io.IOException;
import java.util.List;
import net.runelite.api.gameval.InterfaceID;

final class PovSchema {
  private PovSchema() {}

  static final int EMPTY = 0, PERSON = 1, MONSTER = 2, ITEM = 3, OBJECT = 4, SPELL = 5, PRAYER = 6;

  private static boolean between(int value, int min, int max) {
    return value >= min && value <= max;
  }

  private static boolean fields(int[] row, int offset, int[] limits) {
    for (int i = 0; i < limits.length; i += 2)
      if (!between(row[offset + i / 2], limits[i], limits[i + 1])) return false;
    return true;
  }

  private static boolean each(int[] row, int offset, int step, int min, int max) {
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
      case ITEM: return between(id, 1, ReplayItems.MAX_ID) && level == 0;
      case SPELL: return level == 0 && PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, id, 0) != null;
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

  private static final int[] HOVER_LIMITS = {1, PovLabels.VERBS.length - 1, 0, 510, 0, 126};
  private static final int[] TIP_LIMITS = {0, 65535, 1, 65535, 0, 16384, 0, 16384,
      40, 360, 14, 320, 0, 126};
  private static final int[] RUNE_LIMITS = {0, 999999999, 1, 9999};
  private static final int[] SHOT_LIMITS = {1, 65535, 0, 65535, 0, 250, 1, 250,
      -RANGE, RANGE, -RANGE, RANGE, -4096, 4096, 0, 2047};

  static boolean validHover(int[] v) {
    return v.length == 6 && fields(v, 0, HOVER_LIMITS) && valid(v[3], v[4], v[5]);
  }

  static boolean tooltip(int[] tip) { return tooltip(tip, tip.length); }

  static boolean tooltip(int[] tip, int length) {
    if (length > tip.length || !between(length, 8, PovBooks.MAX) || (length - 8) % 3 != 0
        || !fields(tip, 1, TIP_LIMITS) || PovLabels.name(tip[0], tip[1], tip[2]) == null)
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

  private static final int[] DRAG_LIMITS = {0, 27, 1, ReplayItems.MAX_ID, -20, 20, -18, 18};

  static boolean drag(int[] v) {
    return v.length == 4 && fields(v, 0, DRAG_LIMITS);
  }

  static boolean dots(int[] entries) {
    return each(entries, 0, 2, 0, 65535) && each(entries, 1, 2, 3, 6);
  }

  static boolean status(int[] v) {
    return v.length == 8 && each(v, 0, 1, 0, 65535);
  }

  static boolean numbers(int[] v, boolean buffs) {
    if (v.length > PovNumbers.MAX || v.length % PovNumbers.STEP != 0) return false;
    for (int i = 0; i < v.length; i += PovNumbers.STEP) {
      int x = v[i + 1] >> 16, y = (short) v[i + 1], w = v[i + 2] >>> 16, h = v[i + 2] & 65535;
      if (v[i] > 0
          && v[i + 4] != 0
          && (!buffs || v[i + 4] != PovNumbers.ITEM || v[i] > ReplayItems.MAX_ID)) return false;
      if (v[i] == 0
          || !between(v[i], -1_000_000_000, 65535)
          || !numericBox(x, y, w, h)
          || (v[i + 3] >>> 24) == 0
          || (v[i + 4] & 0xc0) != 0
          || (v[i + 4] >>> PovNumbers.SUFFIX) >= PovNumbers.UNITS.length()) return false;
    }
    return true;
  }

  static boolean numericBox(int x, int y, int w, int h) {
    return between(x, -2048, 16384) && between(y, -128, 16384)
        && between(w, 1, 2048) && between(h, 1, 128);
  }

  static boolean layoutBox(int slot, int x, int y, int w, int h, boolean present) {
    int maximum = slot >= PovLayout.MAP ? 640 : 16384, minimum = present ? 1 : 0;
    return between(x, -16384, 16384) && between(y, -16384, 16384)
        && between(w, minimum, maximum) && between(h, minimum, maximum);
  }

  static boolean layout(int[] state) {
    if (state.length != PovLayout.SIZE
        || state[0] != PovLayout.CLASSIC && state[0] != PovLayout.MODERN
        || state[1] < 16
        || state[2] < 16
        || state[1] > 16384
        || state[2] > 16384
        || (state[3] & ~3) != 0) return false;
    for (int i = 0; i < PovLayout.BOXES; i++) {
      int pos = PovLayout.HEADER + 2 * i, origin = state[pos], size = state[pos + 1];
      if (!layoutBox(i, origin >> 16, (short) origin, size >>> 16, size & 65535, false))
        return false;
    }
    for (int i = PovLayout.ART; i < state.length; i++)
      if (state[i] < 0 || state[i] > 65535) return false;
    return true;
  }

  private static final int[] CAMERA_LIMITS = {-131072, 131072, -131072, 131072,
      -131072, 131072, 0, 16383, 0, 5000, 1, 65536, 0, 131072, 0, 131072,
      16, 131072, 16, 131072, -131072, 16384, -131072, 16384};

  private static void require(boolean valid, String field) throws IOException {
    if (!valid) throw new IOException(field);
  }

  static void validate(int ch, int[] v) throws IOException {
    if (v.length == 0) return;
    switch (ch) {
      case CAM:
        require(each(v, 0, 1, -131072, 131072), "POV projection");
        require(fields(v, 0, CAMERA_LIMITS) && v[6] + v[8] <= v[10]
            && v[7] + v[9] <= v[11], "POV viewport");
        break;
      case MINIMAP:
        require(between(v[0], 0, 16383) && (v[1] == 0 || between(v[1], 64, 8192)), "POV minimap");
        break;
      case LAYOUT: require(layout(v), "POV gameframe"); break;
      case SOUND: require(sound(v[0], v[1], v[2], v[3]), "POV sound"); break;
      case PROJECTILE: require(projectile(v), "POV projectile"); break;
      case DRAG: require(drag(v), "POV inventory drag"); break;
      case TOOLTIP: require(tooltip(v), "POV tooltip"); break;
      case DOTS: require(dots(v), "POV dots"); break;
      case HOVER: require(validHover(v), "POV hover"); break;
      case OPTIONS: require(validMenu(v), "POV options"); break;
      case BUFFS:
      case DROPS: require(numbers(v, ch == BUFFS), "POV numeric overlay"); break;
      case STATUS: require(status(v), "POV status"); break;
      case BAG:
      case GEAR:
        require(each(v, 0, 2, 0, ReplayItems.MAX_ID) && each(v, 1, 2, 0, Integer.MAX_VALUE),
            "POV stack");
        break;
      case VITAL: break;
      default: require(each(v, 0, 1, -1000000, 1000000), "POV value");
    }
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

  static void publicRow(int channel, int[] v) throws IOException {
    if (v.length == 0) return;
    switch (channel) {
      case POINTER:
      case CLICKS:
        require(between(v[0], 0, 16383) && between(v[1], 0, 16383)
            && between(v[2], channel == CLICKS ? 1 : 0, 5), "Real View pointer");
        break;
      case ACTION:
        require(between(v[0], 0, PovLabels.VERBS.length - 1)
            && between(v[2], 0, ReplayItems.MAX_ID), "Real View action");
        break;
      case VITAL:
        for (int i = 0; i < 4; i++) require(between(v[i], 0, 255), "Real View levels");
        require(fields(v, 4, VITAL_HEAD) && fields(v, 9, VITAL_TAIL), "Real View status");
        break;
      case PANEL:
        require((v[0] == 0 || tab(v[0])) && fields(v, 1, PANEL_LIMITS), "Real View panel");
        break;
      case ICONS:
        for (int i = 0; i < v.length; i += 6)
          require(v[i] != 0 && fields(v, i, ICON_LIMITS), "Real View icon");
        break;
      case MENU:
        require(fields(v, 0, MENU_LIMITS), "Real View menu");
        require(each(v, 5, 3, 1, PovLabels.VERBS.length - 1)
            && each(v, 7, 3, 0, ReplayItems.MAX_ID), "Real View command");
        break;
      case DEST:
        require(each(v, 0, 1, -32768, 32768), "Real View destination");
        break;
      default:
    }
  }
}
