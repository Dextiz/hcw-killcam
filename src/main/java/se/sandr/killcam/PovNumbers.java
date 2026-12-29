package se.sandr.killcam;

import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.FontID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID.OrbIcon;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetType;
import static net.runelite.api.gameval.InterfaceID.*;

final class PovNumbers {
  static final int STEP = 5, MAX = STEP * 56, ITEM = 1;
  private static final int GROUPED = 1 << 8, PLUS = 1 << 9, SHADOW = 1 << 10;
  static final int TIMER = 1 << 11, HOURS = 1 << 12, SUFFIX = 13;
  static final String UNITS = " smh%";
  private final int[] scratch = new int[MAX];
  private int size;

  void read(Client c, Buffer out, long t) {
    size = 0;
    for (int id = XpDrops.DROPS_0; id <= XpDrops.DROPS_6; id++)
      scan(c.getWidget(id), XP_DROPS, 0);
    out.putPrefix(DROPS, t, scratch, size);
    size = 0;
    scan(c.getWidget(BuffBar.BUFFS), BUFF_BAR, 0);
    scan(c.getWidget(BuffBar.BUFF_DISPLAY), BUFF_BAR, 0);
    out.putPrefix(BUFFS, t, scratch, size);
  }

  private void scan(Widget root, int group, int depth) {
    boolean buff = group == BUFF_BAR;
    if (root == null || root.isHidden() || depth > 2 || buff && (root.getId() >>> 16) != group) return;
    var children = root.getChildren();
    if (children == null) return;
    int limit = Math.min(children.length, buff ? 96 : 25);
    for (int i = 0; i < limit && size < MAX; i++) {
      Widget child = children[i];
      if (child == null || (child.getId() >>> 16) != group || child.isHidden()) continue;
      if (buff && child.getType() == WidgetType.LAYER) scan(child, group, depth + 1);
      else add(child, buff, root.getOpacity());
    }
  }

  private void add(Widget w, boolean buff, int opacity) {
    int value, color = 0, style = 0, type = w.getType();
    if (type == WidgetType.GRAPHIC || (buff && type == WidgetType.MODEL)) {
      int item = buff ? w.getItemId() : -1;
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
        if (c >= '0' && c <= '9') {
          if (++digits > 9) return;
          amount = amount * 10 + c - '0';
        } else if (c == '+' && i == start) style |= PLUS;
        else if (digits == 0) return;
        else if (c == ',') style |= GROUPED;
        else if (buff && c == ':' && (style & HOURS) == 0)
          style |= (style & TIMER) == 0 ? TIMER : HOURS;
        else if (buff && i == end - 1 && UNITS.indexOf(c) > 0) style |= UNITS.indexOf(c) << SUFFIX;
        else return;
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
          } else if (stacks.size() < itemLimit) stacks.putIfAbsent(key(item, 1), null);
        }
  }

  private static String label(int n, int style) {
    if ((style & (GROUPED | TIMER | PLUS)) == 0 && style >>> SUFFIX == 0) return Integer.toString(n);
    var text = new StringBuilder(16).append(n);
    if ((style & GROUPED) != 0)
      for (int i = text.length() - 3; i > 0; i -= 3) text.insert(i, ',');
    if ((style & TIMER) != 0) {
      boolean hours = (style & HOURS) != 0;
      while (text.length() < (hours ? 5 : 3)) text.insert(0, '0');
      int p = text.length() - 2;
      text.insert(p, ':');
      if (hours) text.insert(p - 2, ':');
    }
    if ((style >>> SUFFIX) > 0) text.append(UNITS.charAt(style >>> SUFFIX));
    if ((style & PLUS) != 0) text.insert(0, '+');
    return text.toString();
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
          BufferedImage icon = item == 0 ? art.get(v[i]) : stacks.get(key(item, 1));
          if (icon == null) continue;
          fit(g, icon, x, y, w, h, false, item != 0);
          continue;
        }
        String text = label(-1 - v[i], style);
        int font = style & 3;
        g.setFont(font == 1 ? SMALL : font == 2 ? NORMAL : BOLD);
        int dx = w - g.getFontMetrics().stringWidth(text), dy = h - (font == 1 ? 8 : 11);
        int px = x + dx * Math.min(2, (style >> 2) & 3) / 2;
        int py = y + dy * Math.min(2, (style >> 4) & 3) / 2 + (font == 1 ? 10 : 13);
        text(g, text, px, py, new Color(v[i + 3]), (style & SHADOW) != 0);
      }
    } finally {
      g.setFont(old);
      g.setComposite(composite);
    }
  }
}
