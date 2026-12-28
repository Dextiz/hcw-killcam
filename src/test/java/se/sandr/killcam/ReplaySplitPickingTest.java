package se.sandr.killcam;

import static java.awt.event.MouseEvent.*;
import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.recording;
import static se.sandr.killcam.ReplayRaster.Pass.*;

import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplaySplitPickingTest {
  private static final int SKY = 0x242b2a, REAR = 0xcf6a16, FRONT = 0x189ac6;

  private static BufferedImage paint(Viewer v, int width, int height) {
    v.size.setSize(width, height);
    v.window.setReplayArea(100);
    var pk = recording(true);
    for (var t : new ReplayWindow.Track[]{v.window.open(9, pk), v.window.perspective(9, recording(false))}) {
      for (int i = 0; i < 250 && !t.pov.loaded(); i++) t.pov.load(null, null, 0, null);
      assertTrue(t.pov.loaded());
    }
    var r = new ReplayRaster(pk.pov, true);
    for (int i = 0; i < 2; i++) {
      v.paint();
      r.resolution.update(v.window.replayWidth(), true, 1000 + i * 100);
      for (var pass : new ReplayRaster.Pass[]{COMPANION, FOCUS}) {
        r.pass = pass;
        r.alternate = pass == COMPANION;
        r.sizeFor(PovFixedTest.eye());
        r.reset(0, 0, 0, 0, 0, 1000);
        float[] center = {r.width / 2, r.height / 2, 1};
        r.targets.actor(12, r.alternate ? "Other" : "Mage", 1, 1);
        r.dot(center, 36, REAR);
        r.targets.actor(13, r.alternate ? "Another" : "Guard", 1, 1);
        r.dot(center, 19, FRONT);
        r.header.clear().putInt(9).put((byte)4).put((byte)2).putShort((short)3000).putInt(0);
        v.window.frame(r.header.array(), r);
      }
    }
    return v.paint();
  }

  private static MouseEvent mouse(Viewer v, int type, int button, int x, int y) {
    return new MouseEvent(v.canvas, type, 0, 0, x, y, 1, false, button);
  }

  private static void at(Viewer v, BufferedImage image, int x, int y, int color) throws Exception {
    assertEquals(color, image.getRGB(x, y) & 0xffffff);
    v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, 0, 0));
    assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 3, x, y)).isConsumed());
    assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 3, x, y)).isConsumed());
    assertTrue(v.window.mouseClicked(mouse(v, MOUSE_CLICKED, 3, x, y)).isConsumed());
    var field = ReplayWindow.class.getDeclaredField("inspection");
    field.setAccessible(true);
    var menu = (ReplayMenu) field.get(v.window);
    if (color == SKY) assertNull(menu);
    else {
      assertNotNull(menu);
      assertEquals(color == FRONT ? "Guard" : "Mage", menu.rows.get(0).target.strip());
      assertEquals(color == FRONT ? "Mage" : "Guard", menu.rows.get(1).target.strip());
    }
  }

  @Test public void normalAndCappedSplitMatchVisibleNpcAndSceneryAtTheBoundary() throws Exception {
    try (var v = new Viewer()) {
      var image = paint(v, 1542, 609);
      for (int sign : new int[]{-1, 1}) {
        at(v, image, 262 + sign * 19, 227, FRONT);
        at(v, image, 262 + sign * 20, 227, REAR);
        at(v, image, 262 + sign * 36, 227, REAR);
        at(v, image, 262 + sign * 37, 227, SKY);
      }
      at(v, paint(v, 2880, 1620), 454, 389, REAR);
    }
  }

  @Test public void splitDragUsesTheImageAlreadyOnScreenUntilTheWorkerCatchesUp() throws Exception {
    try (var v = new Viewer()) {
      paint(v, 1920, 1080);
      var bounds = v.window.getBounds();
      int x = bounds.width - 5, y = bounds.height - 5;
      assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 1, x, y)).isConsumed());
      assertTrue(v.window.mouseDragged(mouse(v, MOUSE_DRAGGED, 0, x - 370, y)).isConsumed());
      assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 1, x - 370, y)).isConsumed());
      var image = v.paint();
      assertEquals(1550, v.window.getBounds().width);
      at(v, image, 268, 209, REAR);
      at(v, image, 255, 192, REAR);
    }
  }
}
