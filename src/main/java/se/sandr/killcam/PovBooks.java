package se.sandr.killcam;

import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.regex.Pattern;
import net.runelite.api.Client;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.widgets.Widget;
import static net.runelite.api.gameval.InterfaceID.*;

final class PovBooks {
  private static final int GLOW = SpriteID.Prayerglow.ACTIVATED;

  private static long highlights(int[] icons) {
    long buttons = 0;
    for (int i = 0; i < icons.length; i += 6) {
      int child = icons[i + 5];
      if (icons[i] == GLOW && child >= 0 && child < 64) buttons |= 1L << child;
    }
    return buttons;
  }

  private static boolean active(long buttons, int button, int bit, int[] vital) {
    if (buttons != 0) return button >= 0 && button < 64 && (buttons & (1L << button)) != 0;
    return vital.length == 16 && bit >= 0 && (vital[8] & (1 << bit)) != 0;
  }

  static void draw(
      Graphics2D g, Map<Integer, BufferedImage> art, int tab, int[] icons, int[] vital) {
    boolean prayer = tab == PRAYERBOOK;
    long buttons = prayer ? highlights(icons) : 0;
    BufferedImage glow = prayer ? art.get(GLOW) : null;
    for (int i = 0; i < icons.length; i += 6) {
      int sprite = icons[i], px = icons[i + 1], py = icons[i + 2], w = icons[i + 3],
          h = icons[i + 4], button = icons[i + 5];
      if (w <= 0 || h <= 0 || w > 80 || h > 80) continue;
      int cx = px + w / 2, cy = py + h / 2;
      if (prayer && (buttons == 0 || glow == null)) {
        int bit = PovLabels.prayer(sprite);
        if (bit >= 0 && active(buttons, button, bit, vital)) {
          if (glow != null) center(g, glow, cx, cy);
          else {
            g.setColor(new Color(230, 197, 72, 148));
            g.fillOval(px - 1, py - 1, w + 2, h + 2);
          }
        }
      }
      fit(g, art.get(sprite), cx, cy, w, h, true, true);
      if (prayer && button == (Prayerbook.LEVEL & 65535)
          && vital.length == 16
          && vital[2] >= 0
          && vital[3] > 0) {
        g.setFont(NORMAL);
        text(g, vital[2] + "/" + vital[3], px + w + 3, cy + 5, Color.YELLOW);
      }
      if (tab == MAGIC_SPELLBOOK && vital.length == 16 && button == vital[11]) {
        outline(g, Color.WHITE, px - 1, py - 1, w + 1, h + 1);
      }
    }
  }

  static final int MAX = 8 + 5 * 3;
  private static final Color TITLE = new Color(0xff981f);
  private static final Pattern LEVEL = Pattern.compile("(?i)\\blevel\\s+(\\d{1,3})\\b");
  private static final Pattern COUNT_TEXT =
      Pattern.compile("([0-9][0-9,]{0,9})\\s*/\\s*([0-9]{1,4})");
  private static final Pattern TAG = Pattern.compile("<[^<>]{1,40}>");

  static boolean tooltip(int id) {
    return id == Prayerbook.TOOLTIP
        || id == Prayerbook.INFO
        || id == MagicSpellbook.TOOLTIP
        || id == MagicSpellbook.INFOLAYER;
  }

  static final class Capture {
    private final int[] tip = new int[MAX], runeX = new int[5], runeId = new int[5], countX = new int[5];
    private int group, amounts, ids, visited;

    void read(Client c, Buffer out, long t, int tab, int[] icons, int count, int mx, int my) {
      if (tab == PRAYERBOOK || tab == MAGIC_SPELLBOOK) {
        for (int i = count - 6; i >= 0; i -= 6) {
          if (!inside(mx, my, icons, i + 1) || PovLabels.name(tab, icons[i + 5], icons[i]) == null) continue;
          boolean prayer = tab == PRAYERBOOK;
          Widget w =
              c.getWidget(
                  prayer ? Prayerbook.TOOLTIP : MagicSpellbook.TOOLTIP);
          if (!visible(w))
            w =
                c.getWidget(
                    prayer ? Prayerbook.INFO : MagicSpellbook.INFOLAYER);
          if (!visible(w)) break;
          Rectangle rect = w.getBounds();
          if (rect == null) break;
          group = tab;
          amounts = ids = visited = 0;
          Arrays.fill(tip, 0);
          tip[0] = tab;
          tip[1] = icons[i + 5];
          tip[2] = icons[i];
          tip[3] = rect.x;
          tip[4] = rect.y;
          tip[5] = rect.width;
          tip[6] = rect.height;
          readParts(w, 0);
          for (int k = 0; k < amounts; k++) {
            int best = 27;
            for (int j = 0; j < ids; j++) {
              int diff = Math.abs(runeX[j] - countX[k]);
              if (diff < best) {
                best = diff;
                tip[8 + 3 * k] = runeId[j];
              }
            }
          }
          int length = 8 + 3 * amounts;
          if (PovSchema.tooltip(tip, length)) {
            out.putPrefix(TOOLTIP, t, tip, length);
            return;
          }
          break;
        }
      }
      out.put(TOOLTIP, t, NONE);
    }

    private static boolean visible(Widget w) { return w != null && !w.isHidden() && tooltip(w.getId()); }

    private void readParts(Widget w, int depth) {
      if (w == null || depth > 4 || ++visited > 48 || (w.getId() >>> 16) != group || w.isHidden())
        return;
      int kind = w.getType();
      if (kind == 0) {
        children(w.getChildren(), depth);
        children(w.getStaticChildren(), depth);
      } else if (kind == 4 || kind == 8) {
        String source = w.getText();
        if (source == null || source.length() > 400) return;
        String digits = TAG.matcher(source).replaceAll("").trim();
        var level = LEVEL.matcher(digits);
        if (level.find()) tip[7] = Integer.parseInt(level.group(1));
        var quantity = COUNT_TEXT.matcher(digits);
        if (amounts < 5 && quantity.matches() && group == MAGIC_SPELLBOOK) {
          String value = quantity.group(1).replace(",", "");
          if (value.length() > 9) return;
          Rectangle r = w.getBounds();
          countX[amounts] = r.x + r.width / 2;
          tip[9 + 3 * amounts] = Integer.parseInt(value);
          tip[10 + 3 * amounts++] = Integer.parseInt(quantity.group(2));
        }
      } else if (kind == 5 && ids < 5) {
        int id = w.getItemId();
        if (id <= 0 || !PovLabels.rune(id)) return;
        Rectangle r = w.getBounds();
        runeX[ids] = r.x + r.width / 2;
        runeId[ids++] = id;
      }
    }

    private void children(Widget[] children, int depth) {
      if (children != null)
        for (int i = 0; i < Math.min(48, children.length) && visited < 48; i++)
          readParts(children[i], depth + 1);
    }
  }

  static Map<Integer, String[]> descriptions(Client client, PovTrack tape) {
    var needed = new HashSet<Integer>();
    for (Row r : tape.rows(TOOLTIP))
      if (r.v.length >= 8 && r.v[0] == MAGIC_SPELLBOOK) needed.add(r.v[1]);
    if (needed.isEmpty()) return Map.of();
    Map<Integer, String[]> result = new HashMap<>();
    try {
      for (int book : client.getEnum(net.runelite.api.EnumID.SPELLBOOKS).getIntVals())
        for (int id : client.getEnum(book).getIntVals()) {
          var spell = client.getItemDefinition(id);
          int button = spell.getIntValue(net.runelite.api.ParamID.SPELL_BUTTON);
          if (button >>> 16 != MAGIC_SPELLBOOK || !needed.remove(button & 65535)) continue;
          String text = spell.getStringValue(602);
          if (text != null && !text.isBlank()) {
            text = PovOptions.plain(text.replace("<br>", "\n"));
            result.put(button & 65535, text.replaceAll("(?=.{31})(.{1,28}) ", "$1\n").split("\n"));
          }
          if (needed.isEmpty()) return result;
        }
    } catch (RuntimeException unavailable) {}
    return result;
  }

  static void tooltip(Graphics2D parent, Sample frame, Map<Long, BufferedImage> stacks,
      boolean filtered, Map<Integer, String[]> spells) {
    int[] tip = frame.at(TOOLTIP), panel = frame.at(PANEL);
    if (tip.length < 8 || panel.length != 6 || panel[0] != tip[0] || frame.at(PovTrack.MENU).length != 0)
      return;
    String name = PovLabels.name(tip[0], tip[1], tip[2]);
    if (name == null) return;
    boolean magic = tip[0] == MAGIC_SPELLBOOK;
    String[] lines = magic && spells != null ? spells.get(tip[1]) : null;
    int x = tip[3], y = tip[4], w = tip[5], h = tip[6];
    if (magic) {
      w = Math.min(180, panel[3]);
      h = (tip.length > 8 ? 64 : 24) + (lines == null ? 0 : lines.length * 14);
      x = panel[1] + (panel[3] - w) / 2;
      y = panel[2] + panel[4] - 20 - h;
      int[] mouse = frame.at(POINTER);
      if (mouse.length == 3 && mouse[1] >= y - 4) y = panel[2];
    }
    int cx = w / 2;
    var g = (Graphics2D) parent.create(x, y, w, h);
    try {
      fill(g, magic ? new Color(0, 0, 0, 200) : Color.BLACK, 0, 0, w, h);
      outline(g, new Color(0x635845), 1, 1, w - 3, h - 3);
      String title = (tip[7] > 0 ? "Level " + tip[7] + ": " : "") + name;
      g.setFont(NORMAL);
      if (width(g, title) > w - 6)
        g.setFont(SMALL);
      centerText(g, title, cx, Math.min(h - 2, magic ? 14 : 16), TITLE);
      if (tip[0] == PRAYERBOOK && h >= 32) {
        int[] vital = filtered ? NONE : frame.at(VITAL);
        int bit = PovLabels.prayer(tip[2]);
        boolean active = active(highlights(frame.at(ICONS)), tip[1], bit, vital);
        boolean disabled = bit >= 0 && PovLabels.OFF[bit] == tip[2];
        if (active || disabled || vital.length == 16) {
          centerText(
              g,
              active ? "Active" : disabled ? "Unavailable" : "Inactive",
              cx,
              31,
              active ? Color.GREEN : Color.WHITE);
        }
      } else {
        int slots = (tip.length - 8) / 3;
        g.setFont(SMALL);
        if (lines != null)
          for (int i = 0; i < lines.length; i++)
            centerText(g, lines[i], cx, 29 + i * 14, TITLE);
        for (int k = 0; k < slots; k++) {
          int n = 8 + 3 * k,
              have = tip[n + 1],
              cost = tip[n + 2],
              px = (2 * k + 1) * w / (slots * 2);
          var rune = stacks.get(key(tip[n], 1));
          if (rune != null && h >= 64)
            g.drawImage(rune, px - rune.getWidth() / 2, h - 14 - rune.getHeight(), null);
          String count = amount(have, 10_000);
          centerText(g, count + "/" + cost, px, h - 6, have >= cost ? Color.GREEN : Color.RED);
        }
      }
    } finally {
      g.dispose();
    }
  }

}
