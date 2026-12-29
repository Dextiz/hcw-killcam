package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.PovSchema.*;
import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.Color;
import java.awt.Graphics2D;
import java.util.*;
import java.util.function.ToIntFunction;
import net.runelite.api.*;
import net.runelite.api.gameval.InterfaceID;

final class PovOptions {
  private static final int CAST = PovCapture.verb("Cast");
  private static final Color ORANGE = new Color(0xff9040);
  private static final int MAX_LABELS = 192;
  private final Map<Integer, String> labels = new LinkedHashMap<>();
  private final Iterator<Map.Entry<Integer, String>> definitions;
  private static final Color[] INK = {Color.WHITE, Color.WHITE, Color.YELLOW, ORANGE, Color.CYAN, Color.GREEN, Color.GREEN};

  @lombok.RequiredArgsConstructor
  static final class Capture {
    private final ToIntFunction<Actor> actorKey;
    private final int[] menuFields = new int[WIDTHS[MENU]], targetFields = new int[WIDTHS[OPTIONS]],
        hoverFields = new int[WIDTHS[HOVER]];

    void hover(Client c, Buffer out, long t) {
      var menu = c.isMouseoverTextEnabled() ? c.getMenu() : null;
      var entries = menu == null ? null : menu.getMenuEntries();
      if (entries != null && entries.length >= 2) {
        var top = entries[entries.length - 1];
        int source = PovCapture.group(top);
        int verb = source < 0 ? 0 : PovCapture.verb(top.getOption());
        if (verb > 0 && top.getType() != MenuAction.CANCEL) {
          int[] hover = hoverFields;
          hover[0] = verb;
          hover[1] = min(510, entries.length - 2);
          hover[2] = level(c.getLocalPlayer());
          target(c, top, source, PovCapture.item(top, source), hover, 3);
          out.put(HOVER, t, hover);
          return;
        }
      }
      out.put(HOVER, t, NONE);
    }

    void menu(Client c, Buffer out, long t, PovCapture.Gate gate) {
      var menu = c.getMenu();
      if (menu == null || !gate.contains(menu.getMenuX() + menu.getMenuWidth() / 2, menu.getMenuY())) {
        close(out, t);
        return;
      }
      var entries = menu.getMenuEntries();
      int[] m = menuFields, targets = targetFields;
      m[0] = menu.getMenuX();
      m[1] = menu.getMenuY();
      m[2] = menu.getMenuWidth();
      m[3] = menu.getMenuHeight();
      m[4] = max(0, min(c.getMenuScroll(), entries.length));
      targets[0] = level(c.getLocalPlayer());
      int count = 0, top = entries.length - 1 - m[4];
      int visible = m[3] >= 37 ? min(16, (m[3] - 22) / 15) : 16;
      for (int i = top; i >= 0 && i > top - visible; i--) {
        var e = entries[i];
        if (e == null) continue;
        int source = PovCapture.group(e), verb = PovCapture.verb(e.getOption());
        if (source < 0 || verb == 0) continue;
        int n = 5 + 3 * count;
        m[n] = verb;
        m[n + 1] = source;
        m[n + 2] = PovCapture.item(e, source);
        target(c, e, source, m[n + 2], targets, 1 + 3 * count++);
      }
      if (count == 0) {
        close(out, t);
        return;
      }
      out.putPrefix(MENU, t, m, 5 + count * 3);
      out.putPrefix(OPTIONS, t, targets, 1 + count * 3);
    }

    static void close(Buffer out, long t) { out.clear(t, MENU, OPTIONS); }

    private static int level(Actor a) {
      if (a == null) return 0;
      int level = a.getCombatLevel();
      return level > 0 && level <= 65535 ? level : 0;
    }

    private void target(Client c, MenuEntry e, int source, int item, int[] v, int n) {
      MenuAction type = e.getType();
      String action = type.name();
      int kind = EMPTY, id = 0, level = 0;
      if (source == InterfaceID.MAGIC_SPELLBOOK || source == InterfaceID.PRAYERBOOK) {
        kind = source == InterfaceID.PRAYERBOOK ? PRAYER : SPELL;
        id = e.getParam1() & 65535;
      } else if (item > 0) {
        kind = ITEM;
        id = item;
      } else if (action.startsWith("PLAYER_") || action.endsWith("_ON_PLAYER")) {
        Player p = e.getPlayer();
        if (p != null) {
          kind = PERSON;
          id = actorKey.applyAsInt(p);
          level = level(p);
        }
      } else if (action.startsWith("NPC_") || action.endsWith("_ON_NPC")
          || type == MenuAction.EXAMINE_NPC) {
        NPC npc = e.getNpc();
        if (npc != null) {
          var composition = npc.getTransformedComposition();
          kind = MONSTER;
          id = composition == null ? npc.getId() : composition.getId();
          level = level(npc);
        }
      } else if (action.startsWith("GAME_OBJECT_") || action.endsWith("_ON_GAME_OBJECT")
          || type == MenuAction.EXAMINE_OBJECT) {
        kind = OBJECT;
        id = e.getIdentifier();
        if (id >= 0 && id <= 0xfffff) {
          var def = c.getObjectDefinition(id);
          if (def != null && def.getImpostorIds() != null) {
            var current = def.getImpostor();
            if (current != null) id = current.getId();
          }
        }
      } else if (action.startsWith("GROUND_ITEM_") || action.endsWith("_ON_GROUND_ITEM")
          || type == MenuAction.EXAMINE_ITEM_GROUND) {
        kind = ITEM;
        id = e.getIdentifier();
      }
      if (!valid(kind, id, level)) kind = id = level = 0;
      v[n] = kind;
      v[n + 1] = id;
      v[n + 2] = level;
    }
  }

  private static int key(int kind, int id) { return (kind << 20) | id; }

  PovOptions(ReplayClip clip) {
    var tape = clip.pov;
    for (Row row : tape.rows(OPTIONS))
      for (int i = 1; i < row.v.length; i += 3) reserve(row.v[i], row.v[i + 1]);
    for (Row row : tape.rows(HOVER)) if (row.v.length == 6) reserve(row.v[3], row.v[4]);
    for (Row row : tape.rows(MENU))
      for (int i = 7; i < row.v.length; i += 3) reserve(ITEM, row.v[i]);
    for (Row row : tape.rows(ACTION)) if (row.v.length == 6) reserve(ITEM, row.v[2]);
    for (Row row : tape.rows(GEAR)) if (row.v.length == 22) reserve(ITEM, row.v[8]);
    if (!clip.publicTrack && !clip.fromRelay)
      labels.replaceAll((k, old) -> k >>> 20 == PERSON ? clip.names.get(k & 0xfffff) : old);
    definitions = labels.entrySet().iterator();
  }

  private void reserve(int kind, int id) {
    if (kind >= PERSON && kind <= OBJECT && (kind != ITEM || id > 0) && labels.size() < MAX_LABELS)
      labels.put(key(kind, id), null);
  }

  String item(int id) { return labels.get(key(ITEM, id)); }

  static boolean named(String name) {
    return name != null && !name.isBlank() && !"null".equalsIgnoreCase(name) && name.length() <= 80;
  }

  boolean load(Client client, int maxItem) {
    for (int i = 0; i < 6 && definitions.hasNext(); i++) {
      var entry = definitions.next();
      int kind = entry.getKey() >>> 20, id = entry.getKey() & 0xfffff;
      try {
        String name = kind == MONSTER ? client.getNpcDefinition(id).getName()
            : kind == OBJECT ? client.getObjectDefinition(id).getName()
            : kind == ITEM && id < maxItem ? client.getItemDefinition(id).getName() : null;
        if (named(name)) entry.setValue(name);
      } catch (RuntimeException unavailable) {}
    }
    return !definitions.hasNext();
  }

  private static int menuWidth(int[] m) { return max(106, min(480, m[2])); }

  private static int menuHeight(int[] m) {
    int height = 22 + (m.length - 5) / 3 * 15;
    return m[3] >= 37 ? min(m[3], height) : height;
  }

  static boolean contains(int[] m, int u, int v) {
    return m.length >= 8 && u >= m[0] && v >= m[1] && u < m[0] + menuWidth(m) && v < m[1] + menuHeight(m);
  }

  void paintMenu(Graphics2D g, Sample frame, int[] cursor) {
    var m = frame.at(MENU);
    if (m.length < 8) return;
    int x = m[0], y = m[1], w = menuWidth(m), rows = (m.length - 5) / 3;
    int height = menuHeight(m);
    var detail = frame.at(OPTIONS);
    if (detail.length != 1 + rows * 3) detail = NONE;
    menuFrame(g, x, y, w, height, "Choose Option");
    var clip = g.getClip();
    g.clipRect(x + 2, y + 18, w - 4, height - 20);
    int[] mp = m[3] >= height + 15 ? NONE : cursor;
    for (int i = 0; i < rows; i++) {
      int v = m[5 + 3 * i], id = m[7 + 3 * i], base = y + 32 + 15 * i;
      boolean over = mp.length == 3 && mp[0] >= x && mp[0] < x + w && mp[1] > base - 13 && mp[1] <= base + 2;
      draw(g, x + 3, base, v, over, detail, 1 + i * 3, detail.length > 0 ? detail[0] : 0, id, frame);
    }
    g.setClip(clip);
  }

  void paintHover(Graphics2D g, Sample frame) {
    var h = frame.at(HOVER);
    if (h.length != 6 || frame.at(MENU).length != 0 || frame.at(DRAG).length != 0) return;
    var cam = frame.at(CAM);
    int x = 4 + (cam.length == 12 ? cam[6] : 0), y = 16 + (cam.length == 12 ? cam[7] : 0);
    g.setFont(BOLD);
    int right = draw(g, x, y, h[0], false, h, 3, h[2], 0, frame);
    if (h[1] > 0) part(g, " / " + h[1] + " more options", right, y, Color.WHITE);
  }

  int draw(Graphics2D g, int x, int y, int verb, boolean highlight, int[] v,
      int start, int combat, int fallback, Sample frame) {
    if (verb <= 0 || verb >= PovCapture.VERBS.length) return x;
    x = part(g, PovCapture.VERBS[verb], x, y, highlight ? Color.YELLOW : Color.WHITE);
    int kind = fallback > 0 ? ITEM : EMPTY, id = fallback, level = 0;
    if (v.length >= start + 3) {
      kind = v[start];
      id = v[start + 1];
      level = v[start + 2];
    }
    String name = labels.get(key(kind, id));
    if (kind == SPELL) name = PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, id, 0);
    if (kind == PRAYER) {
      var icons = frame.at(ICONS);
      for (int i = 0; i < icons.length && name == null; i += 6)
        if (icons[i + 5] == id) name = PovLabels.name(InterfaceID.PRAYERBOOK, id, icons[i]);
    }
    if (name == null) return x;
    if (verb == CAST && kind != SPELL) {
      var vital = frame.at(VITAL);
      String spell = vital.length == 16 ? PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, vital[11], 0) : null;
      if (spell != null) {
        x = part(g, " " + spell, x, y, Color.GREEN);
        x = part(g, " ->", x, y, Color.WHITE);
      }
    }
    Color ink = kind >= 0 && kind < INK.length ? INK[kind] : Color.WHITE;
    x = part(g, " " + name, x, y, ink);
    if (level > 0)
      x = part(g, "  (level-" + level + ")", x, y, level == combat ? Color.YELLOW : level > combat ? Color.RED : Color.GREEN);
    return x;
  }

  static int part(Graphics2D g, String text, int x, int y, Color color) {
    text(g, text, x, y, color);
    return x + g.getFontMetrics().stringWidth(text);
  }
}
