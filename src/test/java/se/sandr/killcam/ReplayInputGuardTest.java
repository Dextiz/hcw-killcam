package se.sandr.killcam;

import static java.awt.event.MouseEvent.*;
import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayRaster.Pass.*;

import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayInputGuardTest {
  private static MouseEvent mouse(Viewer v, int event, int button, int x, int y) {
    return new MouseEvent(v.canvas, event, 0, 0, x, y, 1, false, button);
  }

  private static void click(Viewer v, int x, int y, int button, boolean captured) {
    assertEquals(captured, v.window.mousePressed(mouse(v, MOUSE_PRESSED, button, x, y)).isConsumed());
    assertEquals(captured, v.window.mouseReleased(mouse(v, MOUSE_RELEASED, button, x, y)).isConsumed());
    assertEquals(captured, v.window.mouseClicked(mouse(v, MOUSE_CLICKED, button, x, y)).isConsumed());
  }

  private static void input(Viewer v, int x, int y, boolean captured) {
    v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, x, y));
    assertEquals(captured, v.window.pointerOverReplay());
    for (int button : new int[]{BUTTON1, BUTTON2, BUTTON3}) click(v, x, y, button, captured);
    var wheel = new MouseWheelEvent(v.canvas, MOUSE_WHEEL, 0, 0, x, y, 0, false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1);
    assertEquals(captured, v.window.mouseWheelMoved(wheel).isConsumed());
  }

  private static void frame(Viewer v, ReplayRaster.Pass pass, boolean alternate, int flags) {
    var r = new ReplayRaster();
    r.pass = pass;
    r.alternate = alternate;
    r.targets.actor(-1, "Example Name", 1, 1);
    Arrays.fill(r.targets.pixels, r.targets.current);
    Arrays.fill(r.rgb, alternate ? 0xaa5533 : 0x2266ac);
    r.header.putInt(9).put((byte)flags).put((byte)2).putShort((short)3000).putInt(0);
    v.window.frame(r.header.array(), r);
  }

  @Test public void failedActiveCameraProtectsTheOldPictureUntilThePrimaryIsPainted() throws Exception {
    try (var v = new Viewer()) {
      v.engine.playHistoryDeath(entry(recording(false), 3000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 9300, 0);
      v.await(false, 4, 9300);
      v.requests.poll(5, TimeUnit.SECONDS).accept(entry(recording(true), 3550));
      assertNotNull(v.paired.poll(5, TimeUnit.SECONDS));
      v.engine.control(id, 'v', ReplayPlayback.PK_CAM, 9300);
      v.await(true, 4, 9300);
      v.paint();
      assertTrue(v.window.getBounds().contains(250, 180));
      v.failAlternateFrame = true;
      v.engine.control(id, 't', 9400, 0);
      assertEquals(id, v.await(false, 4, 9400).id);
      input(v, 250, 180, true);
      assertTrue(v.commands.isEmpty());
      v.paint();
      v.click(150);
      assertEquals(ReplayPlayback.REPLAY_3D, (int) v.commands.get(0));
    }
  }

  @Test public void losingSplitGuardsBothPanesButReleasesTheOldAreaOnRepaint() {
    try (var v = new Viewer()) {
      v.size.setSize(1542, 609);
      v.window.setReplayArea(100);
      v.window.open(9, recording(false));
      v.window.perspective(9, recording(true));
      frame(v, COMPANION, true, 4);
      frame(v, FOCUS, false, 4);
      var painted = v.paint();
      assertEquals(0xaa5533, painted.getRGB(250, 220) & 0xffffff);
      assertEquals(0x2266ac, painted.getRGB(1019, 220) & 0xffffff);
      v.window.perspective(9, null);
      input(v, 250, 220, true);
      input(v, 1019, 220, true);
      v.paint();
      assertFalse(v.window.getBounds().contains(250, 220));
      input(v, 250, 220, false);
      input(v, 1019, 220, true);
    }
  }

  @Test public void dismissedExamineOutsideTheLostCameraGuardsOnlyItsLastPaintedArea() {
    try (var v = new Viewer()) {
      v.size.setSize(1400, 850);
      v.window.setReplayArea(25);
      v.window.open(9, recording(false));
      v.window.perspective(9, recording(true));
      frame(v, SINGLE, true, 4);
      v.paint();
      var b = new Rectangle(v.window.getBounds());
      int x = b.x - 12, y = b.y + 130;
      click(v, b.x + 20, y, BUTTON3, true);
      assertEquals(0x5d5447, v.paint().getRGB(x, y) & 0xffffff);
      assertFalse(b.contains(x, y));
      v.window.perspective(9, null);
      input(v, 2, 2, false);
      input(v, x, y + 26, true);
      frame(v, SINGLE, false, 4);
      v.paint();
      input(v, x, y + 26, false);
    }
  }

  @Test public void pendingPovDoesNotExposeTheActorBeneathThePainted3dProfile() {
    try (var v = new Viewer()) {
      var view = v.window.open(9, recording(false));
      frame(v, SINGLE, false, 2);
      var image = v.paint();
      var b = v.window.getBounds();
      int x = b.x + view.profile.area.x + 20, y = b.y + view.profile.area.y + 8;
      assertTrue(view.profile.area.contains(x - b.x, y - b.y));
      assertNotEquals(0x2266ac, image.getRGB(x, y) & 0xffffff);
      frame(v, SINGLE, false, 4);
      click(v, x, y, BUTTON3, true);
      assertEquals(0x2266ac, v.paint().getRGB(x, y) & 0xffffff);
    }
  }
}
