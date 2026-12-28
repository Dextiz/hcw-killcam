package se.sandr.killcam;

import static se.sandr.killcam.PovSchema.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntFunction;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.gameval.InterfaceID;

final class PovOptions {
  private static final int CAST = PovCapture.verb("Cast");
  private static final Color ORANGE = new Color(0xff9040);
  private static final int MAX_LABELS = 192;
  private final Map<Integer, String> labels = new LinkedHashMap<>();
  private final ArrayList<Integer> definitions = new ArrayList<>();
  private final Map<Integer, String> items;
  private int loaded;

  static final class Capture {
    private final ToIntFunction<Actor> actorKey;
    private final int[] menuFields = new int[WIDTHS[MENU]], targetFields = new int[WIDTHS[OPTIONS]],
        hoverFields = new int[WIDTHS[HOVER]];

    Capture(ToIntFunction<Actor> actorKey) {
      this.actorKey = actorKey;
    }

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
          hover[1] = Math.min(510, entries.length - 2);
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
      if (menu == null
          || !gate.contains(menu.getMenuX() + menu.getMenuWidth() / 2, menu.getMenuY())) {
        close(out, t);
        return;
      }
      var entries = menu.getMenuEntries();
      int[] m = menuFields, targets = targetFields;
      m[0] = menu.getMenuX();
      m[1] = menu.getMenuY();
      m[2] = menu.getMenuWidth();
      m[3] = menu.getMenuHeight();
      m[4] = Math.max(0, Math.min(c.getMenuScroll(), entries.length));
      targets[0] = level(c.getLocalPlayer());
      int count = 0, top = entries.length - 1 - m[4];
      int visible = m[3] >= 37 ? Math.min(16, (m[3] - 22) / 15) : 16;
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

    static void close(Buffer out, long t) {
      out.clear(t, MENU, OPTIONS);
    }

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
      } else if (action.startsWith("NPC_")
          || action.endsWith("_ON_NPC")
          || type == MenuAction.EXAMINE_NPC) {
        NPC npc = e.getNpc();
        if (npc != null) {
          var composition = npc.getTransformedComposition();
          kind = MONSTER;
          id = composition == null ? npc.getId() : composition.getId();
          level = level(npc);
        }
      } else if (action.startsWith("GAME_OBJECT_")
          || action.endsWith("_ON_GAME_OBJECT")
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
      } else if (action.startsWith("GROUND_ITEM_")
          || action.endsWith("_ON_GROUND_ITEM")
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

  private static int key(int kind, int id) {
    return (kind << 20) | id;
  }

  PovOptions(PovTrack tape, Map<Integer, String> items) {
    this.items = items;
    for (Row row : tape.rows(OPTIONS))
      for (int i = 1; i < row.v.length; i += 3) reserve(row.v[i], row.v[i + 1]);
    for (Row row : tape.rows(HOVER)) if (row.v.length == 6) reserve(row.v[3], row.v[4]);
  }

  private void reserve(int kind, int id) {
    if (kind == EMPTY || kind == SPELL || kind == PRAYER || labels.size() >= MAX_LABELS) return;
    int k = key(kind, id);
    if (labels.containsKey(k)) return;
    labels.put(k, null);
    if (kind != PERSON) definitions.add(k);
  }

  void roster(ReplayClip clip) {
    labels.replaceAll(
        (k, old) -> k >>> 20 == PERSON ? ReplayTargets.member(clip, k & 0xfffff) : old);
  }

  void load(Client client, int maxItem) {
    for (int n = 0; n < 4 && loaded < definitions.size(); n++) {
      int k = definitions.get(loaded++), id = k & 0xfffff;
      try {
        String name = null;
        switch (k >>> 20) {
          case MONSTER:
            name = client.getNpcDefinition(id).getName();
            break;
          case OBJECT:
            name = client.getObjectDefinition(id).getName();
            break;
          case ITEM:
            if (id < maxItem) name = client.getItemDefinition(id).getName();
            break;
          default:
            break;
        }
        if (name != null
            && !name.isBlank()
            && !"null".equalsIgnoreCase(name)
            && name.length() <= 80) labels.put(k, name);
      } catch (RuntimeException unavailable) {
      }
    }
  }

  int progress() {
    return loaded;
  }

  boolean ready() {
    return loaded == definitions.size();
  }

  void paintHover(Graphics2D g, Sample frame) {
    int[] h = frame.at(HOVER);
    if (h.length != 6 || frame.at(MENU).length != 0 || frame.at(DRAG).length != 0) return;
    int[] cam = frame.at(CAM);
    int x = 4 + (cam.length == 12 ? cam[6] : 0), y = 16 + (cam.length == 12 ? cam[7] : 0);
    g.setFont(PovPaint.BOLD);
    int right = draw(g, x, y, h[0], false, h, 3, h[2], 0, null, frame);
    if (h[1] > 0) part(g, " / " + h[1] + " more options", right, y, Color.WHITE);
  }

  int draw(
      Graphics2D g,
      int x,
      int y,
      int verb,
      boolean highlight,
      int[] v,
      int start,
      int combat,
      int fallback,
      PovLegacyMenu legacy,
      Sample frame) {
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
      int[] icons = frame.at(ICONS);
      for (int i = 0; i < icons.length && name == null; i += 6)
        if (icons[i + 5] == id) name = PovLabels.name(InterfaceID.PRAYERBOOK, id, icons[i]);
    }
    if (legacy != null && kind == EMPTY && legacy.accepts(verb)) {
      name = legacy.name;
      kind = legacy.player ? PERSON : MONSTER;
      level = legacy.level;
      combat = legacy.combat;
    }
    if (name == null && kind == ITEM) name = items.get(id);
    if (name == null) return x;
    if (verb == CAST && kind != SPELL) {
      int[] vital = frame.at(VITAL);
      String spell =
          vital.length == 16 ? PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, vital[11], 0) : null;
      if (spell != null) {
        x = part(g, " " + spell, x, y, Color.GREEN);
        x = part(g, " ->", x, y, Color.WHITE);
      }
    }
    Color ink =
        kind == ITEM
            ? ORANGE
            : kind == MONSTER
                ? Color.YELLOW
                : kind == OBJECT
                    ? Color.CYAN
                    : kind == PRAYER || kind == SPELL ? Color.GREEN : Color.WHITE;
    x = part(g, " " + name, x, y, ink);
    if (level > 0)
      x = part(g, "  (level-" + level + ")", x, y, ReplayMenu.levelColor(combat, level));
    return x;
  }

  static int part(Graphics2D g, String text, int x, int y, Color color) {
    PovHud.text(g, text, x, y, color);
    return x + g.getFontMetrics().stringWidth(text);
  }
}
