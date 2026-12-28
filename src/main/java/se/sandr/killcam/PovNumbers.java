package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.FontID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID.OrbIcon;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetType;

final class PovNumbers {
  static final int STEP = 5, MAX = STEP * 56;
  static final int ITEM = 1;
  private static final int GROUPED = 1 << 8, PLUS = 1 << 9, SHADOW = 1 << 10;
  static final int TIMER = 1 << 11, HOURS = 1 << 12, SUFFIX = 13;
  static final String UNITS = " smh%";
  private final int[] scratch = new int[MAX];
  private int size;

  void read(Client c, Buffer out, long t) {
    size = 0;
    for (int id = InterfaceID.XpDrops.DROPS_0; id <= InterfaceID.XpDrops.DROPS_6; id++) {
      Widget slot = c.getWidget(id);
      if (slot == null || slot.isHidden()) continue;
      Widget[] children = slot.getChildren();
      if (children == null) continue;
      for (int i = 0; i < Math.min(children.length, 25); i++)
        add(children[i], InterfaceID.XP_DROPS, slot.getOpacity());
    }
    out.putPrefix(DROPS, t, scratch, size);
    size = 0;
    buffs(c.getWidget(InterfaceID.BuffBar.BUFFS), 0);
    buffs(c.getWidget(InterfaceID.BuffBar.BUFF_DISPLAY), 0);
    out.putPrefix(BUFFS, t, scratch, size);
  }

  private void buffs(Widget root, int depth) {
    if (root == null
        || root.isHidden()
        || depth > 2
        || (root.getId() >>> 16) != InterfaceID.BUFF_BAR) return;
    Widget[] children = root.getChildren();
    if (children == null) return;
    for (int i = 0; i < Math.min(children.length, 96) && size < MAX; i++) {
      Widget child = children[i];
      if (child == null || (child.getId() >>> 16) != InterfaceID.BUFF_BAR || child.isHidden())
        continue;
      if (child.getType() == WidgetType.LAYER) buffs(child, depth + 1);
      else add(child, InterfaceID.BUFF_BAR, root.getOpacity());
    }
  }

  private void add(Widget w, int group, int opacity) {
    if (w == null || size >= MAX || (w.getId() >>> 16) != group || w.isHidden()) return;
    int value, color = 0, style = 0;
    int type = w.getType();
    if (type == WidgetType.GRAPHIC || (group == InterfaceID.BUFF_BAR && type == WidgetType.MODEL)) {
      int item = group == InterfaceID.BUFF_BAR ? w.getItemId() : -1;
      if (item > 0 && item <= ReplayItems.MAX_ID) {
        value = item;
        style = ITEM;
      } else {
        if (type != WidgetType.GRAPHIC) return;
        value = w.getSpriteId();
        if (value <= 0 || value > 65535) return;
      }
    } else if (type == WidgetType.TEXT) {
      String s = w.getText();
      if (s == null || s.isEmpty() || s.length() > 32) return;
      color = w.getTextColor() & 0xffffff;
      int start = 0, end = s.length();
      if (s.startsWith("<col=")) {
        int close = s.indexOf('>');
        if (close < 6 || close > 11) return;
        color = 0;
        for (int i = 5; i < close; i++) {
          int nibble = Character.digit(s.charAt(i), 16);
          if (nibble < 0) return;
          color = (color << 4) | nibble;
        }
        start = close + 1;
        if (s.endsWith("</col>")) end -= 6;
      }
      if (end <= start || end - start > 14) return;
      int amount = 0, digits = 0;
      for (int i = start; i < end; i++) {
        char c = s.charAt(i);
        if (group == InterfaceID.BUFF_BAR && digits > 0) {
          if (c == ':' && (style & HOURS) == 0) {
            style |= (style & TIMER) == 0 ? TIMER : HOURS;
            continue;
          }
          int unit = UNITS.indexOf(c);
          if (unit > 0 && i == end - 1) {
            style |= unit << SUFFIX;
            continue;
          }
        }
        if (c == ',' && digits > 0) {
          style |= GROUPED;
          continue;
        }
        if (c == '+' && i == start) {
          style |= PLUS;
          continue;
        }
        if (c < '0' || c > '9' || ++digits > 9) return;
        amount = amount * 10 + c - '0';
      }
      if (digits == 0) return;
      value = -amount - 1;
      int font = w.getFontId();
      style |= font == FontID.PLAIN_11 ? 1 : font == FontID.PLAIN_12 ? 2 : 0;
      style |= (w.getXTextAlignment() & 3) << 2 | (w.getYTextAlignment() & 3) << 4;
      if (w.getTextShadowed()) style |= SHADOW;
    } else return;
    Rectangle r = w.getBounds();
    if (r == null || !PovSchema.numericBox(r.x, r.y, r.width, r.height)) return;
    int alpha = 255 - Math.max(w.getOpacity() & 255, opacity & 255);
    if (alpha == 0) return;
    scratch[size++] = value;
    scratch[size++] = (r.x << 16) | (r.y & 65535);
    scratch[size++] = (r.width << 16) | r.height;
    scratch[size++] = (alpha << 24) | color;
    scratch[size++] = style;
  }

  private static int buffItem(int[] v, int i) {
    if (v[i + 4] == ITEM) return v[i];
    return v[i] == OrbIcon.RUN_ICON_SLOWED_DEPLETION ? ItemID._4DOSESTAMINA : 0;
  }

  static void reserve(
      PovTrack tape, Map<Integer, BufferedImage> art, Map<Long, BufferedImage> stacks) {
    int limit = art.size() + 64, itemLimit = stacks.size() + 32;
    for (int ch : new int[] {DROPS, BUFFS})
      for (Row row : tape.rows(ch))
        for (int i = 0; i < row.v.length; i += STEP) {
          if (row.v[i] <= 0) continue;
          int item = ch == BUFFS ? buffItem(row.v, i) : 0;
          if (item == 0) {
            if (art.size() < limit) art.putIfAbsent(row.v[i], null);
          } else if (stacks.size() < itemLimit) stacks.putIfAbsent(PovHud.key(item, 1), null);
        }
  }

  private static String label(int n, int style) {
    String text = Integer.toString(n);
    if ((style & GROUPED) != 0)
      for (int i = text.length() - 3; i > 0; i -= 3)
        text = text.substring(0, i) + "," + text.substring(i);
    if ((style & TIMER) != 0) {
      boolean hours = (style & HOURS) != 0;
      while (text.length() < (hours ? 5 : 3)) text = "0" + text;
      int p = text.length() - 2;
      text = text.substring(0, p) + ":" + text.substring(p);
      if (hours) text = text.substring(0, p - 2) + ":" + text.substring(p - 2);
    }
    if ((style >>> SUFFIX) > 0) text += UNITS.charAt(style >>> SUFFIX);
    return (style & PLUS) != 0 ? "+" + text : text;
  }

  static void paint(Sample frame, Graphics2D g, Map<Integer, BufferedImage> art,
      Map<Long, BufferedImage> stacks) {
    paint(frame.at(BUFFS), g, art, stacks);
    paint(frame.at(DROPS), g, art, null);
  }

  private static void paint(
      int[] v, Graphics2D g, Map<Integer, BufferedImage> art, Map<Long, BufferedImage> stacks) {
    if (v.length == 0) return;
    Font old = g.getFont();
    Composite composite = g.getComposite();
    try {
      for (int i = 0; i < v.length; i += STEP) {
        int x = v[i + 1] >> 16, y = (short) v[i + 1], w = v[i + 2] >>> 16, h = v[i + 2] & 65535;
        int a = v[i + 3] >>> 24, style = v[i + 4];
        g.setComposite(a == 255 ? composite : AlphaComposite.SrcOver.derive(a / 255f));
        if (v[i] > 0) {
          int item = stacks == null ? 0 : buffItem(v, i);
          BufferedImage icon = item == 0 ? art.get(v[i]) : stacks.get(PovHud.key(item, 1));
          if (icon == null) continue;
          PovPaint.fit(g, icon, x, y, w, h, false, item != 0);
          continue;
        }
        String text = label(-1 - v[i], style);
        int font = style & 3;
        g.setFont(font == 1 ? PovPaint.SMALL : font == 2 ? PovPaint.NORMAL : PovPaint.BOLD);
        int dx = w - g.getFontMetrics().stringWidth(text), dy = h - (font == 1 ? 8 : 11);
        int px = x + dx * Math.min(2, (style >> 2) & 3) / 2;
        int py = y + dy * Math.min(2, (style >> 4) & 3) / 2 + (font == 1 ? 10 : 13);
        Color ink = new Color(v[i + 3]);
        if ((style & SHADOW) != 0) PovHud.text(g, text, px, py, ink);
        else {
          g.setColor(ink);
          g.drawString(text, px, py);
        }
      }
    } finally {
      g.setFont(old);
      g.setComposite(composite);
    }
  }
}
