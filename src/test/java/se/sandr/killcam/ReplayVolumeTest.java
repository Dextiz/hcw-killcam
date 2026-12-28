package se.sandr.killcam;

import static java.awt.event.MouseEvent.*;
import static org.junit.Assert.*;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import org.junit.Test;

public class ReplayVolumeTest {
  static ReplayBar wideBar(int w, int h) {
    return new ReplayBar(new Rectangle(8, h - 44, w - 16, 36), new Rectangle(w - 16, h - 16, 16, 16));
  }

  private final JPanel canvas = new JPanel();
  private final List<Integer> saves = new ArrayList<>();
  private final List<Character> commands = new ArrayList<>();
  private final ReplayWindow replay = new ReplayWindow(() -> new Dimension(765, 503), null, p -> {}, a -> {},
      (i, c, a, b) -> commands.add(c), ReplayWindowFadeTest.settledClock());

  private MouseEvent event(int type, int x, int y, int button) {
    return new MouseEvent(canvas, type, 0, 0, x, y, 1, false, button);
  }

  private void open(boolean withSound) throws Exception {
    ReplayClip clip = withSound ? ReplayDemo.ENTRANA.load(243) : ReplayFixture.clip(243);
    if (!withSound) clip.pov = PovFixedTest.tape();
    replay.setReplayArea(100);
    replay.onVolume(saves::add);
    replay.open(1, clip);
    var raster = new ReplayRaster(clip.pov, true);
    raster.sizeFor(clip.pov.at(PovTrack.CAM, 1000));
    raster.header.clear().putInt(1).put((byte) 5).put((byte) 2).putShort((short) 1000).putInt(0);
    replay.frame(raster.header.array(), raster);
    var g = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB).createGraphics();
    try {
      replay.render(g);
      replay.mouseMoved(event(MOUSE_MOVED, 570, 477, NOBUTTON));
      replay.getBounds().setSize(replay.render(g));
    } finally { g.dispose(); }
    assertEquals(new Rectangle(0, 0, 765, 503), replay.getBounds());
  }

  private void click(int x, int button) {
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, x, 477, button)).isConsumed());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, x, 477, button)).isConsumed());
    assertTrue(replay.mouseClicked(event(MOUSE_CLICKED, x, 477, button)).isConsumed());
  }

  private void scroll(int x, int steps) {
    var wheel = new MouseWheelEvent(canvas, MOUSE_WHEEL, 0, 0, x, 477, 0, false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, steps);
    assertTrue(replay.mouseWheelMoved(wheel).isConsumed());
  }

  @Test public void buttonRestoresLastLevelAndWheelLeavesTheCameraAlone() throws Exception {
    open(true);
    assertEquals(100, replay.replayVolume());
    scroll(570, 3);
    assertEquals(85, replay.replayVolume());
    click(570, BUTTON1);
    assertEquals(0, replay.replayVolume());
    click(570, BUTTON1);
    assertEquals(85, replay.replayVolume());
    scroll(665, -8);
    scroll(665, -1);
    click(570, BUTTON3);
    assertEquals(List.of(85, 0, 85, 100), saves);
    assertTrue(commands.isEmpty());
  }

  @Test public void dragPreviewsImmediatelyButOnlySavesOnceAndKeepsTheLastPositiveLevel() throws Exception {
    open(true);
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, 651, 477, BUTTON1)).isConsumed());
    assertEquals(50, replay.replayVolume());
    assertTrue(replay.mouseDragged(event(MOUSE_DRAGGED, 900, 200, NOBUTTON)).isConsumed());
    assertEquals(100, replay.replayVolume());
    scroll(900, 1);
    assertEquals(100, replay.replayVolume());
    assertTrue(replay.mouseDragged(event(MOUSE_DRAGGED, 300, 477, NOBUTTON)).isConsumed());
    assertEquals(0, replay.replayVolume());
    assertTrue(saves.isEmpty());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, 637, 477, BUTTON1)).isConsumed());
    assertEquals(List.of(36), saves);
    click(597, BUTTON1);
    assertEquals(0, replay.replayVolume());
    replay.end();
    open(true);
    click(570, BUTTON1);
    assertEquals(36, replay.replayVolume());
    assertEquals(List.of(36, 0, 36), saves);
    assertTrue(commands.isEmpty());
  }

  @Test public void focusLossOrProfileChangesCannotSaveAnUnfinishedGesture() throws Exception {
    open(true);
    replay.setReplayVolume(false, 23);
    click(570, BUTTON1);
    assertEquals(23, replay.replayVolume());
    replay.mousePressed(event(MOUSE_PRESSED, 655, 477, BUTTON1));
    replay.focusLost();
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, 662, 477, BUTTON1)).isConsumed());
    assertEquals(23, replay.replayVolume());
    replay.mousePressed(event(MOUSE_PRESSED, 655, 477, BUTTON1));
    replay.setReplayVolume(true, 74);
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, 662, 477, BUTTON1)).isConsumed());
    assertEquals(74, replay.replayVolume());
    assertEquals(List.of(23), saves);
    assertTrue(commands.isEmpty());
  }

  @Test public void silentClipsConsumeClicksWithoutChangingPlaybackOrPreferences() throws Exception {
    replay.setReplayVolume(true, 42);
    open(false);
    assertNull(replay.effects());
    click(570, BUTTON1);
    click(659, BUTTON1);
    scroll(680, 1);
    assertEquals(42, replay.replayVolume());
    assertTrue(commands.isEmpty());
    assertTrue(saves.isEmpty());
    click(554, BUTTON1);
    assertEquals(List.of('t'), commands);
  }

  @Test public void everySizeLeavesSeparateSpaceForSeekingVolumeAndResizing() {
    for (int w : new int[]{144, 196, 276, 380, 468, 504, 765, 980, 1542, 2560}) {
      var bar = new Rectangle(8, 76, w - 16, 36);
      var grip = new Rectangle(w - 16, 104, 16, 16);
      ReplayBar controls = new ReplayBar(bar, grip);
      assertEquals(0, controls.timeAt(controls.trackStart, ReplayClip.LENGTH));
      assertEquals(ReplayClip.LENGTH, controls.timeAt(controls.speaker.x - 1, ReplayClip.LENGTH));
      assertTrue(controls.speaker.x - bar.x - controls.speaker.width >= 48);
      assertFalse(controls.speaker.intersects(controls.slider));
      assertFalse(controls.slider.intersects(grip));
      assertFalse(controls.label.intersects(grip));
      assertEquals(0, controls.level(controls.slider.x));
      assertEquals(100, controls.level(controls.slider.x + controls.slider.width - 1));
      assertEquals(50, controls.level(controls.slider.x + controls.slider.width / 2), 3);
    }
  }
}
