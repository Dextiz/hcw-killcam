package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.Rectangle;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;

final class PovDrag {
  private int downX = -1, downY = -1;

  void press(int x, int y) {
    downX = x;
    downY = y;
  }

  void clear(Buffer out, long t) {
    downX = downY = -1;
    out.put(DRAG, t, NONE);
  }

  void read(Client c, Buffer out, long t, Rectangle panel, int[] bag) {
    var w = c.isDraggingWidget() ? c.getDraggedWidget() : null;
    if (w != null && (w.getId() >>> 16) == InterfaceID.INVENTORY) {
      int slot = w.getIndex(), id = w.getItemId();
      if (slot >= 0 && slot < 28 && id > 0 && id <= ReplayItems.MAX_ID && bag[2 * slot] == id) {
        int dx = panel.x + 34 + 42 * (slot % 4) - downX,
            dy = panel.y + 23 + 36 * (slot / 4) - downY;
        if (Math.abs(dx) > 20 || Math.abs(dy) > 18) dx = dy = 0;
        out.put(DRAG, t, slot, id, dx, dy);
        return;
      }
    }
    out.put(DRAG, t, NONE);
  }

  static int[] current(Sample frame) {
    int[] drag = frame.at(DRAG), slots = frame.at(BAG);
    return drag.length == 4
            && slots.length == 56
            && slots[2 * drag[0]] == drag[1]
            && frame.at(POINTER).length == 3
        ? drag
        : NONE;
  }
}
