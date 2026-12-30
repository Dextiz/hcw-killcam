package se.sandr.killcam;

import static se.sandr.killcam.PovPaint.*;
import java.awt.*;
import java.util.*;
import net.runelite.api.Client;
import net.runelite.api.Quest;
import net.runelite.api.gameval.InterfaceID.Questlist;
import net.runelite.api.widgets.Widget;

final class PovQuests {
  static final int TITLE = -250;
  private static final Color GOLD = new Color(0xff981f);
  private static final Map<Integer, String> names = new HashMap<>();
  private static final Map<String, Integer> ids = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  static {
    for (Quest q : Quest.values()) if (q.getId() >= 0 && q.getId() < 65000) names.put(q.getId(), q.getName());
    int id = 65000;
    for (String s : new String[]{"In Progress", "Members", "Free", "Miniquests", "Completed", "Not Started"})
      names.put(id++, s);
    names.forEach((key, name) -> ids.put(name, key));
  }

  static int read(Client c, Rectangle panel, int[] out) {
    var data = java.nio.IntBuffer.wrap(out);
    data.put(TITLE).put(panel.x).put(panel.y).put(1).put(1).put(0);
    Widget list = c.getWidget(Questlist.LIST), area = c.getWidget(Questlist.LIST_CONTAINER);
    if (list == null || area == null || list.isHidden()) return 6;
    Rectangle clip = panel.intersection(area.getBounds());
    Widget[] children = list.getChildren();
    if (children != null) for (Widget row : children) {
      if (row == null || row.isSelfHidden() || row.getType() != 4 || data.remaining() < 6) continue;
      Rectangle b = row.getBounds();
      if (!clip.intersects(b)) continue;
      String label = PovOptions.plain(row.getText());
      Integer id = label == null ? null : ids.get(label.replace('\u00a0', ' ').trim());
      if (id == null) continue;
      int color = row.getTextColor();
      int style = id >= 65000 ? 4 : color == 0xff00 ? 3 : color == 0xffff00 ? 2 : 1;
      data.put(TITLE-style).put(b.x).put(b.y).put(1).put(Math.max(1, Math.min(b.height, 60))).put(id);
    }
    return data.position();
  }

  static void draw(Graphics2D g, int x, int y, int w, int h, int[] rows) {
    Graphics2D p = (Graphics2D) g.create(x, y, w, h);
    p.setFont(BOLD);
    centerText(p, "Quest List", w/2, 15, GOLD);
    p.clipRect(4, 22, w-8, h-26);
    p.setColor(new Color(0x332a21));
    p.fillRect(0, 0, w, h);
    for (int i = 6; i+5 < rows.length; i += 6) {
      String name = names.get(rows[i+5]);
      if (name == null) continue;
      int style = TITLE-rows[i];
      p.setFont(style == 4 ? BOLD : SMALL);
      text(p, name, rows[i+1]-x, rows[i+2]-y+rows[i+4]/2+4,
          style == 4 ? GOLD : style == 3 ? Color.GREEN : style == 2 ? Color.YELLOW : Color.RED);
    }
    p.dispose();
  }
}
