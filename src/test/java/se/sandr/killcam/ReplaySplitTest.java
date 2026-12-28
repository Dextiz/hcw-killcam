package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Frame;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;
import se.sandr.killcam.ReplayRaster.Pass;

public class ReplaySplitTest {
  private static int pause(Viewer viewer, boolean pk, int time) throws Exception {
    viewer.engine.playHistoryDeath(entry(recording(pk), 3000), 243);
    int id = viewer.await(false, 5, -1).id;
    viewer.engine.control(id, 't', time, 0);
    viewer.await(false, 4, time);
    return id;
  }

  private static void pair(Viewer viewer, ReplayClip second) throws Exception {
    var request = viewer.requests.poll(5, TimeUnit.SECONDS);
    assertNotNull(request);
    request.accept(entry(second, 3550));
    assertNotNull(viewer.paired.poll(5, TimeUnit.SECONDS));
  }

  private static Frame both(Viewer v, boolean other, int t) throws Exception {
    Frame focus = v.await(other, 4, t);
    Frame companion = v.companions.poll(5, TimeUnit.SECONDS);
    assertNotNull(companion);
    assertTrue(focus.split && companion.split);
    assertNotEquals(focus.other, companion.other);
    assertEquals(focus.time, companion.time);
    assertEquals(focus.id, companion.id);
    assertEquals(focus.flags, companion.flags);
    return focus;
  }

  @Test public void aPrefetchedCameraIsUnseenUntilItActuallyAppearsInSplitScreen() throws Exception {
    try (var v = new Viewer()) {
      var first = entry(recording(true), 3000);
      var second = entry(recording(false), 3550);
      v.size.setSize(1542, 609);
      v.window.setReplayArea(100);
      var viewed = new java.util.ArrayList<java.util.UUID>();
      v.window.onViewed(viewed::add);
      v.engine.playHistoryDeath(first, 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 6240, 0);
      v.await(false, 4, 6240);
      v.requests.poll(5, TimeUnit.SECONDS).accept(second);
      assertNotNull(v.paired.poll(5, TimeUnit.SECONDS));
      assertTrue(viewed.isEmpty());
      paintRegion(v, new Rectangle());
      assertTrue(viewed.isEmpty());
      v.paint();
      assertEquals(List.of(first.id), viewed);
      v.engine.control(id, 'v', SPLIT_SCREEN, 0);
      both(v, false, 6240);
      assertEquals(List.of(first.id), viewed);
      paintRegion(v, new Rectangle(0, 0, 760, 609));
      assertEquals(List.of(first.id), viewed);
      v.paint();
      v.paint();
      assertEquals(List.of(first.id, second.id), viewed);
    }
  }

  private static void paintRegion(Viewer v, Rectangle clip) {
    var image = new BufferedImage(v.size.width, v.size.height, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.setClip(clip);
      var r = v.window.getBounds();
      g.translate(r.x, r.y);
      r.setSize(v.window.render(g));
    } finally { g.dispose(); }
  }

  @Test public void fourthTabUsesOneClockAndReturnsToTheChosenPlayer() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      try (var v = new Viewer()) {
        int id = pause(v, firstPk, 10_020);
        pair(v, recording(!firstPk));
        var sound = v.window.effects();
        v.click(357);
        assertEquals(firstPk ? 42 : 0, both(v, false, 10_020).hp);
        v.paint();
        assertSame(sound, v.window.effects());
        var bounds = v.window.getBounds();
        assertTrue(bounds.width > 2 * bounds.height);
        v.engine.control(id, 't', 9300, 0);
        both(v, false, 9300);
        v.click(firstPk ? 50 : 150);
        assertFalse(v.await(false, 4, 9300).split);
        v.click(firstPk ? 150 : 50);
        v.await(true, 4, 9300);
        v.click(357);
        both(v, true, 9300);
        v.click(260);
        assertFalse(v.await(true, 2, 9300).split);
        v.click(357);
        both(v, true, 9300);
        v.engine.audience(Set.of("no match"));
        assertFalse(v.await(false, 4, 9300).split);
        v.paint();
        assertEquals(new Rectangle(0,0,765,503), v.window.getBounds());
        assertEquals(1, v.opens.get());
        assertEquals(0, v.alerts.get());
      }
    }
  }

  @Test public void splitOnlySeeksWithinBothRecordingsAndRestoresLongerLeadIn() throws Exception {
    try (var v = new Viewer()) {
      int id = pause(v, true, 0);
      var other = recording(false);
      other.availableFrom = other.frames.get(1).time;
      other.frames.remove(0);
      assertTrue(other.availableFrom > 0);
      pair(v, other);
      v.click(355);
      both(v, false, other.availableFrom);
      v.engine.control(id, 't', 0, 0);
      both(v, false, other.availableFrom);
      v.click(260);
      v.await(false, 2, other.availableFrom);
      v.engine.control(id, 't', 0, 0);
      assertFalse(v.await(false, 2, 0).split);
    }
  }

  @Test public void splitStopsAtTheLastCommonObservationAndSingleCamerasRecoverTheirOwnEnd() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      try (var v = new Viewer()) {
        int id = pause(v, firstPk, 13100);
        var shortClip = recording(!firstPk);
        shortClip.frames.removeIf(f -> f.time > 10300);
        int end = shortClip.frames.get(shortClip.frames.size() - 1).time;
        pair(v, shortClip);
        v.engine.control(id, 'v', SPLIT_SCREEN, 13100);
        both(v, false, end);
        v.engine.control(id, 't', 13100, 0);
        both(v, false, end);
        v.engine.control(id, 'v', REPLAY_3D, end);
        v.await(false, 2, end);
        v.engine.control(id, 't', 13100, 0);
        v.await(false, 2, 13100);
        v.engine.control(id, 'v', firstPk ? DEATH_CAM : PK_CAM, 13100);
        v.await(true, 4, end);
        v.engine.control(id, 'v', firstPk ? PK_CAM : DEATH_CAM, end);
        v.await(false, 4, end);
        v.engine.control(id, 't', 13100, 0);
        v.await(false, 4, 13100);
      }
    }
  }

  @Test public void splitIsInertWithoutAPairAndDropsFailedSecondPass() throws Exception {
    try (var v = new Viewer()) {
      int id = pause(v, true, 6100);
      v.click(355);
      assertTrue(v.commands.isEmpty());
      v.engine.control(id, 'v', SPLIT_SCREEN, 0);
      v.engine.control(id, 't', 6111, 0);
      assertFalse(v.await(false, 4, 6111).split);
      pair(v, recording(false));
      v.failSplit = true;
      v.click(355);
      assertFalse(v.await(false, 4, 6111).split);
      v.click(355);
      assertEquals(List.of(SPLIT_SCREEN), v.commands);
      assertEquals(1, v.opens.get());
    }
  }

  @Test public void failedCameraBeforeTheOriginalStartsClampsToItsFirstFrame() throws Exception {
    try (var v = new Viewer()) {
      var first = recording(false);
      first.frames.remove(0);
      first.availableFrom = first.frames.get(0).time;
      assertTrue(first.availableFrom > 0);
      v.engine.playHistoryDeath(entry(first, 3000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 9300, 0);
      v.await(false, 4, 9300);
      pair(v, recording(true));
      v.engine.control(id, 'v', PK_CAM, 0);
      v.await(true, 4, 9300);
      v.failAlternateFrame = true;
      v.engine.control(id, 't', 0, 0);
      assertEquals(id, v.await(false, 4, first.availableFrom).id);
    }
  }

  @Test public void failingIndividualCameraReturnsToPausedOriginalAtTheSameTime() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      for (boolean free : new boolean[]{false, true}) try (var v = new Viewer()) {
        int id = pause(v, firstPk, 9300);
        pair(v, recording(!firstPk));
        if (free) {
          v.engine.control(id, 'v', firstPk ? DEATH_CAM : PK_CAM, 9300);
          v.await(true, 4, 9300);
        }
        v.failAlternateFrame = true;
        int view = free ? REPLAY_3D : firstPk ? DEATH_CAM : PK_CAM;
        v.engine.control(id, 'v', view, 9300);
        assertEquals(id, v.await(false, 4, 9300).id);
        v.engine.control(id, 't', 9350, 0);
        assertFalse(v.await(false, 4, 9350).split);
        assertEquals(1, v.opens.get());
      }
    }
  }

  @Test public void compactTabFitsMixedRecordingSizesAndBlocksCameraGestures() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(240,160);
      v.window.setReplayArea(100);
      int id = pause(v, true, 9300);
      var wide = recording(false);
      var hud = new PovTrack.Buffer();
      hud.put(PovTrack.CAM, 0, PovResizableTest.eye(1416,800));
      hud.put(PovTrack.LAYOUT, 0, PovResizableTest.geometry(PovLayout.MODERN,1416,800,0));
      wide.pov = hud.take(0,0);
      pair(v, wide);
      v.click(169);
      both(v, false, 9300);
      v.paint();
      assertTrue(new Rectangle(v.size).contains(v.window.getBounds()));
      v.engine.control(id, 'o', 123, 123);
      v.engine.control(id, 't', 9350, 0);
      both(v, false, 9350);
      v.click(145);
      assertFalse(v.await(false, 2, 9350).split);
    }
  }

  private static void pass(Viewer v, ReplayRaster r, Pass pass, boolean other, int time, int rgb) {
    Arrays.fill(r.rgb, rgb);
    r.alternate = other;
    r.pass = pass;
    r.header.clear().putInt(9).put((byte)4).put((byte)2).putShort((short)time).putShort((short)1).putShort((short)99);
    v.window.frame(r.header.array(), r);
  }

  private static void colors(BufferedImage image, int pk, int death) {
    assertEquals(pk, image.getRGB(250,220) & 0xffffff);
    assertEquals(death, image.getRGB(1019,220) & 0xffffff);
  }

  private static MouseEvent mouse(Viewer v, int event, int button, int x, int y) {
    return new MouseEvent(v.canvas, event, 0, 0, x, y, 1, false, button);
  }

  @Test public void sharedControlsPauseSeekAndResumeBothViews() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      pause(v, true, 9020);
      pair(v, recording(false));
      v.click(357);
      both(v, false, 9020);
      v.paint();
      var bar = ReplayVolumeTest.wideBar(1542, 609);
      int middle = bar.trackStart + bar.trackWidth / 2;
      assertTrue(v.window.mousePressed(mouse(v, MouseEvent.MOUSE_PRESSED, 1, middle, 582)).isConsumed());
      assertTrue(v.window.mouseReleased(mouse(v, MouseEvent.MOUSE_RELEASED, 1, middle, 582)).isConsumed());
      both(v, false, 7000);
      v.paint();
      assertTrue(v.window.mousePressed(mouse(v, MouseEvent.MOUSE_PRESSED, 1, 27, 582)).isConsumed());
      assertTrue(v.window.mouseReleased(mouse(v, MouseEvent.MOUSE_RELEASED, 1, 27, 582)).isConsumed());
      for (int i=0; i<5; i++) {
        Frame main = v.await(false, 5, -1);
        Frame other = v.companions.poll(5, TimeUnit.SECONDS);
        assertNotNull(other);
        assertTrue(main.split && other.split);
        assertEquals(main.time, other.time);
        assertTrue(main.time >= 7000);
      }
    }
  }

  @Test public void bothPanesInspectTheVisibleRecordingEvenWhenRenderingIsAhead() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      v.window.open(9, recording(false));
      v.window.perspective(9, recording(true));
      v.paint();
      var r = new ReplayRaster();
      var field = ReplayWindow.class.getDeclaredField("inspection");
      field.setAccessible(true);
      for (int i=0; i<4; i++) {
        for (boolean other : new boolean[]{true,false}) {
          r.targets.clear();
          r.targets.actor(-1, (other ? "PK" : "Death") + i, 1, 1);
          Arrays.fill(r.targets.pixels, r.targets.current);
          pass(v,r,other ? Pass.COMPANION : Pass.FOCUS,other,8100+i,0);
        }
        if (i%2 == 0) v.paint();
        for (int x : new int[]{250,1019,680,1449}) {
          assertTrue(v.window.mousePressed(mouse(v, MouseEvent.MOUSE_PRESSED, 3, x,220)).isConsumed());
          var menu = (ReplayMenu) field.get(v.window);
          if (x==250 || x==1019) {
            assertNotNull(menu);
            assertEquals((x==250 ? "PK" : "Death") + (i-i%2), menu.rows.get(0).target.strip());
          } else assertNull(menu);
          v.window.mouseReleased(mouse(v, MouseEvent.MOUSE_RELEASED, 3, x,220));
        }
      }
    }
  }

  @Test public void removalDuringScrubbingCancelsTheGestureAndKeepsPrimaryUsable() {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      v.window.open(9, recording(false));
      v.window.perspective(9, recording(true));
      v.paint();
      var r = new ReplayRaster();
      pass(v,r,Pass.COMPANION,true,3200,0x552211);
      pass(v,r,Pass.FOCUS,false,3200,0x99cc77);
      v.paint();
      assertTrue(v.window.mousePressed(mouse(v, MouseEvent.MOUSE_PRESSED, 1, 700,582)).isConsumed());
      v.window.perspective(9,null);
      v.window.mouseDragged(mouse(v, MouseEvent.MOUSE_DRAGGED, 0, 510,582));
      v.window.mouseReleased(mouse(v, MouseEvent.MOUSE_RELEASED, 1, 510,582));
      v.paint();
      assertTrue(v.window.getBounds().width < ReplaySplit.WIDTH);
      v.click(150);
      assertEquals(List.of(REPLAY_3D),v.commands);
    }
  }

  @Test public void compactCaptionsKeepBothPlayersHealthVisible() {
    for (int width : new int[]{144,200,233,240,300,480,765}) {
      var split = new ReplaySplit(width,160);
      var image = new BufferedImage(width,160,BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      try {
        for (boolean pk : new boolean[]{true,false}) {
          int span = ReplaySplit.panelWidth(width) / 2;
          int x = (pk ? width / 2 : width) - span;
          split.caption(g,pk,"Test player",99,99);
          int[] full = image.getRGB(x,34,span,16,null,0,span);
          split.caption(g,pk,"Test player",1,99);
          int[] low = image.getRGB(x,34,span,16,null,0,span);
          assertFalse("Hidden HP for " + pk + " at " + width, Arrays.equals(full,low));
        }
      } finally { g.dispose(); }
    }
  }

  @Test public void twoUncroppedScreensFitFromCompactToUltrawide() {
    for (int w : new int[]{144,240,480,765,1213,1542,1920,3840,8192}) {
      for (int h : new int[]{88,160,503,609,1080,2160}) {
        var canvas = new Rectangle(w,h);
        for (int area : new int[]{0,5,50,100}) {
          Rectangle bounds = ReplaySplit.bounds(canvas,area);
          assertTrue(canvas.contains(bounds));
          assertTrue(bounds.width >= ReplayWindow.MIN_DRAG_WIDTH);
          var layout = new ReplaySplit(bounds.width,bounds.height);
          var left = layout.pane(true,765,503);
          var right = layout.pane(false,1920,1080);
          assertFalse(left.isEmpty() || right.isEmpty());
          assertTrue(left.x + left.width < right.x);
          assertFalse(layout.controls.intersects(left) || layout.controls.intersects(right));
          assertEquals(left.width * 503.0 / 765, left.height, 1);
          assertEquals(right.width * 1080.0 / 1920, right.height, 1);
        }
      }
    }
  }

  @Test public void windowPublishesOnlyCompleteFramesAndAlwaysPlacesPKOnLeft() {
    for (boolean pk : new boolean[]{true, false}) {
      try (var v = new Viewer()) {
        v.size.setSize(1542,609);
        v.window.setReplayArea(100);
        v.window.open(9, recording(pk));
        v.window.perspective(9, recording(!pk));
        v.paint();
        var r = new ReplayRaster();
        pass(v, r, Pass.COMPANION, true, 4100, pk ? 0x2266ac : 0xdd8222);
        pass(v, r, Pass.FOCUS, false, 4100, pk ? 0xdd8222 : 0x2266ac);
        colors(v.paint(), 0xdd8222, 0x2266ac);
        pass(v, r, Pass.COMPANION, true, 4400, 0x553377);
        colors(v.paint(), 0xdd8222, 0x2266ac);
        pass(v, r, Pass.FOCUS, false, 4450, 0x337755);
        colors(v.paint(), 0xdd8222, 0x2266ac);
        pass(v, r, Pass.COMPANION, true, 4600, 0x553377);
        pass(v, r, Pass.FOCUS, false, 4600, 0x337755);
        pass(v, r, Pass.COMPANION, true, 4800, 0xdc5908);
        pass(v, r, Pass.FOCUS, false, 4800, 0x9de760);
        colors(v.paint(), pk ? 0x9de760 : 0xdc5908, pk ? 0xdc5908 : 0x9de760);
        pass(v, r, Pass.COMPANION, true, 4900, 0x335599);
        v.window.perspective(9, null);
        pass(v, r, Pass.FOCUS, false, 4900, 0x664422);
        v.paint();
        assertNotEquals(ReplaySplit.WIDTH, v.window.getBounds().width);
      }
    }
  }
}
