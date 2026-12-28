package se.sandr.killcam;

import static java.awt.event.MouseEvent.*;
import static org.junit.Assert.*;

import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import org.junit.Test;

public class ReplayControlVisibilityTest {
  private final JPanel canvas = new JPanel();
  private final Dimension size = new Dimension(765, 503);
  private final List<Character> commands = new ArrayList<>();
  private final List<Integer> views = new ArrayList<>();
  private long now;
  private int savedArea;
  private Point savedPosition;
  private ReplayWindow replay;

  private BufferedImage paint() {
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      Rectangle r = replay.getBounds();
      g.translate(r.x, r.y);
      r.setSize(replay.render(g));
    } finally { g.dispose(); }
    return image;
  }

  private ReplayWindow.Track open(int area, boolean paired, boolean real) {
    replay = new ReplayWindow(() -> size, savedPosition, p -> savedPosition = p, a -> savedArea = a,
        (id, op, a, b) -> {
          commands.add(op);
          if (op == 'v') views.add(a);
        }, () -> now);
    var clip = paired ? ReplayPairTest.recording(true) : ReplayFixture.clip(243);
    clip.levels.observe(0, Replay12Test.stats(50, 115, 1920));
    replay.setReplayArea(area);
    var track = replay.open(1, clip);
    if (paired) replay.perspective(1, ReplayPairTest.recording(false));
    var raster = new ReplayRaster(clip.pov, real);
    if (real) raster.sizeFor(clip.pov.at(PovTrack.CAM, 1000));
    raster.header.clear().putInt(1).put((byte) (real ? 5 : 3)).put((byte) 2).putShort((short) 1000).putInt(0);
    replay.frame(raster.header.array(), raster);
    now = 0;
    paint();
    replay.mouseMoved(event(MOUSE_MOVED, at(55, 40), NOBUTTON));
    now = 420;
    paint();
    return track;
  }

  private Point at(int x, int y) {
    var r = replay.getBounds();
    return new Point(r.x + x, r.y + y);
  }

  private Point center(Rectangle local) {
    assertFalse(local.isEmpty());
    return at(local.x + local.width / 2, local.y + local.height / 2);
  }

  private MouseEvent event(int type, Point p, int button) {
    return new MouseEvent(canvas, type, 0, 0, p.x, p.y, 1, false, button);
  }

  private void click(Point point) {
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, point, BUTTON1)).isConsumed());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, point, BUTTON1)).isConsumed());
    assertTrue(replay.mouseClicked(event(MOUSE_CLICKED, point, BUTTON1)).isConsumed());
  }

  @Test public void focusLossCancelsPendingClicksAndDragsWithoutCapturingFreshOutsideInput() {
    open(0, false, false);
    Point close = at(replay.getBounds().width - 18, 17), scene = at(210, 105);
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, close, BUTTON1)).isConsumed());
    replay.focusLost();
    assertFalse(replay.pointerOverReplay());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, close, BUTTON1)).isConsumed());
    assertTrue(replay.mouseClicked(event(MOUSE_CLICKED, close, BUTTON1)).isConsumed());
    assertTrue(commands.isEmpty());
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, scene, BUTTON1)).isConsumed());
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, scene, BUTTON2)).isConsumed());
    replay.focusLost();
    Point outside = new Point(8, 428);
    assertFalse(replay.mousePressed(event(MOUSE_PRESSED, outside, BUTTON2)).isConsumed());
    assertFalse(replay.mouseDragged(event(MOUSE_DRAGGED, new Point(9,429), NOBUTTON)).isConsumed());
    assertFalse(replay.mouseReleased(event(MOUSE_RELEASED, outside, BUTTON2)).isConsumed());
    assertFalse(replay.mouseClicked(event(MOUSE_CLICKED, outside, BUTTON2)).isConsumed());
    assertTrue(commands.isEmpty());
    click(close);
    assertEquals(List.of('x'), commands);
  }

  @Test public void invisibleOpeningConsumesClicksWithoutTriggeringControls() {
    open(0, false, false);
    replay.open(2, ReplayFixture.clip(243));
    now = 0;
    paint();
    Point close = at(replay.getBounds().width - 18, 17);
    click(close);
    assertTrue(commands.isEmpty());
    now = 80;
    paint();
    click(at(21, replay.getBounds().height - 24));
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, close, BUTTON1)).isConsumed());
    now = 420;
    paint();
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, close, BUTTON1)).isConsumed());
    assertTrue(commands.isEmpty());
    click(close);
    assertEquals(List.of('x'), commands);
  }

  @Test public void losingFocusRollsBackResizeAndCapturesTheOldButtonOnly() {
    open(0, false, false);
    var before = new Rectangle(replay.getBounds());
    Point grip = at(before.width - 4, before.height - 4);
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, grip, BUTTON1)).isConsumed());
    assertTrue(replay.mouseDragged(event(MOUSE_DRAGGED, at(175, 75), NOBUTTON)).isConsumed());
    paint();
    assertNotEquals(before, replay.getBounds());
    replay.focusLost();
    paint();
    assertEquals(before, replay.getBounds());
    var drag = new MouseEvent(canvas, MOUSE_DRAGGED, 0, BUTTON1_DOWN_MASK, 2, 4, 0, false, NOBUTTON);
    assertTrue(replay.mouseDragged(drag).isConsumed());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, grip, BUTTON1)).isConsumed());
    replay.focusLost();
    assertTrue(replay.mouseClicked(event(MOUSE_CLICKED, grip, BUTTON1)).isConsumed());
    assertNull(savedPosition);
    assertEquals(0, savedArea);
    assertTrue(commands.isEmpty());
  }

  @Test public void equipmentDoesNotHideOrTriggerTheCameraTabs() {
    for (int area : new int[]{7, 9, 11, 24, 30, 35, 65}) {
      var track = open(area, true, false);
      click(center(track.profile.toggle));
      paint();
      click(center(track.items.worn));
      paint();
      Rectangle panel = track.items.panel;
      assertFalse("area " + area, panel.isEmpty());
      assertTrue("area " + area, panel.y >= (replay.getBounds().width < 280 ? 30 : 32));
      click(at(panel.x + 5, panel.y + 5));
      assertTrue(commands.isEmpty());
    }
  }

  @Test public void automaticNoticeStaysClearOfCameraButtons() {
    for (int area : new int[]{11, 20, 40, 100}) {
      open(area, true, true);
      var inbox = new ReplayInbox();
      inbox.offer(Replay12Test.entry(1, 1));
      var camera = new ReplayCamera(inbox, id -> fail("Replaced replay"), null, p -> fail());
      replay.camera(camera, true);
      paint();
      int width = replay.getBounds().width;
      var tabs = new ReplayViewSwitch(2, 2, width - (width < 280 ? 60 : 72), 28, true, true);
      for (Rectangle key : new Rectangle[]{tabs.pk, tabs.death, tabs.threeD, tabs.split}) {
        for (int x = key.x; x < key.x + key.width; x++) assertFalse(camera.contains(at(x, 16)));
      }
      click(center(tabs.split));
      assertEquals(List.of(ReplayPlayback.SPLIT_SCREEN), views);
      views.clear();
    }
  }

  @Test public void smallCanvasKeepsTheResizeGripAndPreservesTheUnreadNotice() {
    size.setSize(180, 120);
    open(1, true, false);
    var inbox = new ReplayInbox();
    inbox.offer(Replay12Test.entry(1, 1));
    var camera = new ReplayCamera(inbox, id -> fail("Replaced replay"), null, p -> fail());
    replay.camera(camera, true);
    paint();
    var r = replay.getBounds();
    assertFalse(camera.contains(at(r.width - 12, r.height - 15)));
    assertFalse(camera.contains(at(r.width - 28, r.height - 22)));
    int start = r.width;
    resize(20);
    assertTrue(r.width > start);
    assertTrue(commands.isEmpty());
    assertEquals(1, inbox.count());
    size.setSize(765, 503);
    paint();
    boolean reachable = false;
    for (int x = 0; x < size.width; x += 16)
      for (int y = 0; y < size.height; y += 16) reachable |= camera.contains(new Point(x, y));
    assertTrue(reachable);
  }

  private void resize(int dx) {
    var r = replay.getBounds();
    Point grip = at(r.width - 4, r.height - 4);
    Point end = new Point(grip.x + dx, grip.y);
    assertTrue(replay.mousePressed(event(MOUSE_PRESSED, grip, BUTTON1)).isConsumed());
    assertTrue(replay.mouseDragged(event(MOUSE_DRAGGED, end, NOBUTTON)).isConsumed());
    assertTrue(replay.mouseReleased(event(MOUSE_RELEASED, end, BUTTON1)).isConsumed());
    paint();
  }

  @Test public void savedMinimumStillSeparatesHeaderAndTimelineAfterDownsizingCanvas() {
    size.setSize(1920, 1080);
    open(0, false, false);
    resize(-900);
    assertEquals(1, savedArea);
    size.setSize(765, 503);
    open(savedArea, false, false);
    var r = replay.getBounds();
    assertTrue(new Rectangle(size).contains(r));
    assertTrue(r.width >= ReplayWindow.MIN_DRAG_WIDTH);
    click(at(r.width - 22, r.height - 34));
    assertEquals(List.of('t'), commands);
    resize(120);
    assertTrue(replay.getBounds().width > ReplayWindow.MIN_DRAG_WIDTH);
  }

  @Test public void compactStatsShowRecordedDataAndCanExpandWithoutReopening() {
    var track = open(9, false, false);
    click(center(track.items.stats));
    BufferedImage first = paint();
    var panel = new Rectangle(track.items.panel);
    assertFalse(panel.isEmpty());
    assertTrue(panel.y >= 30 && panel.y + panel.height <= replay.getBounds().height - 38);
    assertFalse(panel.intersects(track.items.stats));
    click(center(panel));
    assertTrue(commands.isEmpty());
    track.clip.levels.observe(1000, Replay12Test.stats(50, 115, 2001));
    BufferedImage second = paint();
    Point p = at(panel.x, panel.y);
    assertFalse(java.util.Arrays.equals(
        first.getRGB(p.x, p.y, panel.width, panel.height, null, 0, panel.width),
        second.getRGB(p.x, p.y, panel.width, panel.height, null, 0, panel.width)));
    resize(420);
    assertEquals(266, track.items.panel.height);
    assertTrue(commands.isEmpty());
  }
}
