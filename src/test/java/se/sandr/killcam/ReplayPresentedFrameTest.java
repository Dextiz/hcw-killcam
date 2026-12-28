package se.sandr.killcam;

import static java.awt.event.MouseEvent.*;
import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.recording;
import static se.sandr.killcam.ReplayRaster.Pass.*;

import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayPresentedFrameTest {
  private static Object field(Object host, String name) throws Exception {
    var f = host.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(host);
  }

  private static MouseEvent mouse(Viewer v, int event, int button, int x, int y) {
    return new MouseEvent(v.canvas, event, 0, 0, x, y, 1, false, button);
  }

  private static void send(Viewer v, ReplayRaster r, ReplayRaster.Pass pass, int t, String label) {
    r.targets.clear();
    r.targets.actor(-1, label, 1, 1);
    Arrays.fill(r.targets.pixels, r.targets.current);
    r.pass = pass;
    r.alternate = pass == COMPANION;
    r.header.clear().putInt(9).put((byte)4).put((byte)2).putShort((short)t).putShort((short)42).putShort((short)50);
    v.window.frame(r.header.array(), r);
  }

  private static ReplayMenu inspect(Viewer v, int x, int y) throws Exception {
    v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, 0, 0));
    assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 3, x, y)).isConsumed());
    assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 3, x, y)).isConsumed());
    assertTrue(v.window.mouseClicked(mouse(v, MOUSE_CLICKED, 3, x, y)).isConsumed());
    return (ReplayMenu) field(v.window, "inspection");
  }

  private static ReplayClip withMenu(boolean pk) {
    var c = recording(pk);
    c.pov.rows(PovTrack.MENU).add(new PovTrack.Row(0, new int[]{200,132,180,52,0,2,0,0,18,0,0}));
    c.pov.rows(PovTrack.MENU).add(new PovTrack.Row(5000, PovTrack.NONE));
    return c;
  }

  @Test public void visibleRecordingMenuCoversActorsUntilTheNextPaint() throws Exception {
    for (boolean split : new boolean[]{true, false}) try (var v = new Viewer()) {
      if (split) {
        v.size.setSize(1542,609);
        v.window.setReplayArea(100);
      }
      v.window.open(9, withMenu(false));
      if (split) v.window.perspective(9, withMenu(true));
      v.paint();
      var r = new ReplayRaster();
      int x = split ? 1018 : 245, y = split ? 215 : 157;
      for (int t : new int[]{2500, 5000}) {
        if (split) send(v, r, COMPANION, t, "PK");
        send(v, r, split ? FOCUS : SINGLE, t, "Victim");
        if (t == 2500) v.paint();
        assertNotNull(inspect(v, x, y + 34));
        assertNull(inspect(v, x, y));
        if (split) assertNull(inspect(v, 249, y));
      }
      v.paint();
      assertNotNull(inspect(v, x, y));
      if (split) assertNotNull(inspect(v, 249, y));
    }
  }

  @Test public void hiddenChatOpensTheLowerWorldOnlyInTheRecordedPane() throws Exception {
    for (boolean split : new boolean[]{true, false}) try (var v = new Viewer()) {
      if (split) {
        v.size.setSize(1542,609);
        v.window.setReplayArea(100);
      }
      var victim = recording(false);
      victim.pov = FixedHideChatTest.toggle();
      v.window.open(9, victim);
      if (split) v.window.perspective(9, recording(true));
      v.paint();
      var r = new ReplayRaster(victim.pov, true);
      for (int time : new int[]{0, 500, 1000, 750}) {
        if (split) {
          r.sizeFor(PovFixedTest.eye());
          send(v, r, COMPANION, time, "PK");
        }
        r.sizeFor(victim.pov.at(PovTrack.CAM, time));
        send(v, r, split ? FOCUS : SINGLE, time, "Victim");
        v.paint();
        int x = split ? 1018 : 245;
        int y = split ? 456 : 398;
        assertEquals("time " + time + " split " + split, time >= 500 && time < 1000, inspect(v, x, y) != null);
        if (split) assertNull(inspect(v, 249, y));
      }
    }
  }

  @Test public void aDismissedMenuStillCoversTheActorUntilTheNextPaint() throws Exception {
    try (var v = new Viewer()) {
      v.window.open(9, recording(false));
      v.paint();
      send(v, new ReplayRaster(), SINGLE, 5000, "Example Name");
      v.paint();
      assertNotNull(inspect(v, 250, 220));
      v.paint();
      assertTrue(((Rectangle)field(v.window, "paintedInspection")).contains(250, 244));
      v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, 0, 0));
      assertNull(field(v.window, "inspection"));
      assertNull(inspect(v, 250, 244));
      v.paint();
      assertNotNull(inspect(v, 250, 244));
    }
  }

  @Test public void releasingOrDraggingOutsideExamineDoesNotNeedAnotherMouseMove() throws Exception {
    for (boolean drag : new boolean[]{true, false}) try (var v = new Viewer()) {
      v.window.open(9, recording(false));
      v.paint();
      send(v, new ReplayRaster(), SINGLE, 5000, "Example Name");
      v.paint();
      assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 3, 250, 220)).isConsumed());
      v.paint();
      assertNotNull(field(v.window, "inspection"));
      if (drag) {
        assertTrue(v.window.mouseDragged(mouse(v, MOUSE_DRAGGED, 0, 450, 220)).isConsumed());
        assertNull(field(v.window, "inspection"));
      }
      assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 3, 450, 220)).isConsumed());
      assertNull(field(v.window, "inspection"));
      v.paint();
      assertTrue(((Rectangle)field(v.window, "paintedInspection")).isEmpty());
    }
  }

  @Test public void simultaneousClickInsideExamineOutsideReplayStaysInsideViewer() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1400,850);
      v.window.setReplayArea(25);
      v.window.open(9, recording(false));
      v.paint();
      send(v, new ReplayRaster(), SINGLE, 2500, "Example Name");
      v.paint();
      var b = v.window.getBounds();
      int x = b.x + 20, y = b.y + 130;
      assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 3, x, y)).isConsumed());
      v.paint();
      int px = b.x - 12, py = y + 26;
      assertTrue(((Rectangle)field(v.window, "inspectBounds")).contains(px, py));
      assertFalse(b.contains(px, py));
      v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, px, py));
      assertTrue(v.window.pointerOverReplay());
      assertTrue(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 1, px, py)).isConsumed());
      assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 1, px, py)).isConsumed());
      assertTrue(v.window.mouseClicked(mouse(v, MOUSE_CLICKED, 1, px, py)).isConsumed());
      assertTrue(v.window.mouseReleased(mouse(v, MOUSE_RELEASED, 3, x, y)).isConsumed());
      assertFalse(v.window.mousePressed(mouse(v, MOUSE_PRESSED, 1, 2, 2)).isConsumed());
    }
  }

  @Test public void lootRemainsVisibleAndInspectableInBothPanesDuringCameraGaps() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      for (boolean pk : new boolean[]{false, true}) {
        var clip = recording(pk);
        clip.pov.rows(PovTrack.CAM).set(0, new PovTrack.Row(4000, PovFixedTest.eye()));
        if (pk) v.window.perspective(9, clip);
        else v.window.open(9, clip);
      }
      v.paint();
      var r = new ReplayRaster();
      for (var pass : List.of(COMPANION, FOCUS)) {
        var drop = new ReplayLoot.Drop(5, 4151, 1L, 0, 5000);
        r.targets.loot.add(new ReplayLootView.Item(drop, "Demo whip", 4151), 5, 354, 204);
        r.pass = pass;
        r.alternate = pass == COMPANION;
        r.header.clear().putInt(9).put((byte)0).put((byte)2).putShort((short)3000).putShort((short)42).putShort((short)50);
        v.window.frame(r.header.array(), r);
      }
      v.paint();
      var b = v.window.getBounds();
      var split = new ReplaySplit(b.width, b.height);
      for (boolean pk : new boolean[]{true, false}) {
        var pane = split.pane(pk, ReplayWindow.WIDTH, ReplayWindow.HEIGHT);
        var menu = inspect(v, b.x + pane.x + pane.width / 2, b.y + pane.y + pane.height / 2);
        assertNotNull(menu);
        assertEquals("Demo whip", menu.rows.get(0).target.strip());
      }
    }
  }

  @Test public void nonBreakingSpacesInTheRecordingNameKeepTheRecordersLevel() throws Exception {
    try (var v = new Viewer()) {
      var pk = recording(true);
      pk.name = "Blue\u00a0Moon";
      pk.levels.observe(0, stats(50));
      v.window.open(9, pk);
      v.paint();
      send(v, new ReplayRaster(), SINGLE, 3000, pk.name);
      v.paint();
      assertEquals("  (level-63)", inspect(v, 250, 220).rows.get(0).suffix);
    }
  }

  @Test public void inspectShowsAnHpLevelUpBeforeTheNextSkillSampleAndAfterRewind() throws Exception {
    try (var v = new Viewer()) {
      var c = recording(true);
      c.levels.observe(0, stats(50));
      c.pov.rows(PovTrack.VITAL).add(new PovTrack.Row(2920,
          new int[]{42,51,50,50,9900,1000,1,0,0,0,0,-1,-1,0,0,0}));
      v.window.open(9, c);
      v.paint();
      var raster = new ReplayRaster();
      for (int time : new int[]{2900, 2940, 2900, 2940}) {
        send(v, raster, SINGLE, time, c.name);
        v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, 0, 0));
        v.paint();
        int level = time < 2920 ? 63 : 64;
        assertEquals(level, ReplayMenu.combat(c.displayLevels(time)));
        assertEquals("  (level-" + level + ")", inspect(v, 250, 220).rows.get(0).suffix);
      }
    }
  }

  @Test public void removedCameraCannotLeaveAnEnrichedExamineMenuOnThePrimary() throws Exception {
    try (var v = new Viewer()) {
      var c = recording(true);
      v.window.open(9, c);
      v.window.perspective(9, recording(false));
      v.paint();
      var r = new ReplayRaster();
      r.targets.actor(-1, "Mega Hard", 1, 1, 113);
      Arrays.fill(r.targets.pixels, r.targets.current);
      r.header.clear().putInt(9).put((byte)4).put((byte)2).putShort((short)3000).putInt(0);
      v.window.frame(r.header.array(), r);
      v.paint();
      assertEquals("  (level-113)", inspect(v, 250, 220).rows.get(0).suffix);
      v.window.perspective(9, null);
      assertNull(field(v.window, "inspection"));
      assertNull(inspect(v, 250, 220));
      send(v, r, SINGLE, 3000, "Mega Hard");
      v.paint();
      assertEquals("", inspect(v, 250, 220).rows.get(0).suffix);
    }
  }

  @Test public void blackMarginsOfAResizedViewportBlockInspection() throws Exception {
    try (var v = new Viewer()) {
      var c = recording(false);
      var cam = PovResizableTest.eye(1000,700);
      cam[6] = 100;
      cam[7] = 70;
      cam[8] = 800;
      cam[9] = 550;
      var layout = PovResizableTest.geometry(PovLayout.MODERN, 1000, 700, 0);
      new PovLayout(layout).box(PovLayout.MAP, 720,120,152,152);
      c.pov.rows(PovTrack.CAM).set(0, new PovTrack.Row(0, cam));
      c.pov.rows(PovTrack.LAYOUT).add(new PovTrack.Row(0, layout));
      v.size.setSize(1000,700);
      v.window.setReplayArea(100);
      v.window.open(9, c);
      v.paint();
      var r = new ReplayRaster(c.pov, true);
      r.sizeFor(cam);
      send(v, r, SINGLE, 3000, "Example");
      v.paint();
      assertNotNull(inspect(v, 250, 300));
      assertNull(inspect(v, 780, 180));
      assertNull(inspect(v, 50, 300));
    }
  }

  @Test public void switchingFromSplitDiscardsBothInspectionMapsBeforeRepaint() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      v.window.open(9, recording(false));
      v.window.perspective(9, recording(true));
      v.paint();
      var r = new ReplayRaster();
      send(v, r, COMPANION, 2500, "PK");
      send(v, r, FOCUS, 2500, "Victim");
      v.paint();
      send(v, r, SINGLE, 3500, "Victim");
      assertNull(inspect(v, 249, 215));
      assertNull(inspect(v, 1018, 215));
      v.paint();
      assertNull(field(v.window, "inspection"));
    }
  }

  private static ReplayLevels.State stats(int attack) {
    byte[] skills = new byte[48];
    Arrays.fill(skills, (byte)50);
    skills[0] = skills[1] = (byte)attack;
    return new ReplayLevels.State(skills, 1150 + attack);
  }

  @Test public void draggingTheTimelineKeepsSkillsOnTheVisibleFrame() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1100,700);
      var c = ReplayFixture.clip(243);
      c.levels.observe(0,stats(50));
      v.window.setReplayArea(85);
      var track = v.window.open(9,c);
      track.items.select(3);
      v.paint();
      var r = new ReplayRaster();
      for (int t : new int[]{2900,3000,13700}) {
        r.header.clear().putInt(9).put((byte)0).put((byte)2).putShort((short)t)
            .putShort((short)c.healthAt(t).hp).putShort((short)50);
        v.window.frame(r.header.array(),r);
        v.paint();
        if (t == 2900) {
          var line = ((ReplayBar) field(field(v.window,"layout"),"bar")).timeline;
          var b = v.window.getBounds();
          assertTrue(v.window.mousePressed(mouse(v,MOUSE_PRESSED,1,
              b.x + line.x + line.width - 25,b.y + line.y + line.height / 2)).isConsumed());
          v.paint();
          assertTrue((int)field(v.window,"time") > 10000);
        }
        assertEquals(t,track.items.time);
        assertEquals(c.healthAt(t).hp,((ReplayLevels.State)field(field(track.items,"skills"),"drawn")).current(1));
      }
    }
  }

  @Test public void examineUsesThePaintedCombatLevelInEachPaneIncludingBackwardSeeks() throws Exception {
    for (boolean split : new boolean[]{false, true}) try (var v = new Viewer()) {
      var pk = recording(true);
      var other = recording(false);
      pk.levels.observe(1000, stats(50));
      pk.levels.observe(9000, stats(51));
      other.levels.observe(0, stats(75));
      if (split) {
        v.size.setSize(1542,609);
        v.window.setReplayArea(100);
      }
      v.window.open(9, pk);
      if (split) v.window.perspective(9, other);
      v.paint();
      var r = new ReplayRaster();
      for (int t : new int[]{2940, 9000, 200}) {
        if (split) send(v, r, COMPANION, t, other.name);
        send(v, r, split ? FOCUS : SINGLE, t, pk.name);
        if (t == 9000) assertEquals("  (level-63)", inspect(v, 250, 220).rows.get(0).suffix);
        v.window.mouseMoved(mouse(v, MOUSE_MOVED, 0, 0, 0));
        v.paint();
        String suffix = t == 200 ? "" : t < 9000 ? "  (level-63)" : "  (level-64)";
        assertEquals(suffix, inspect(v, 250, 220).rows.get(0).suffix);
        if (split) assertEquals("  (level-" + ReplayMenu.combat(stats(75)) + ")",
            inspect(v, 1019, 220).rows.get(0).suffix);
      }
    }
  }

  @Test public void splitReleasesOversizedPresentationBuffersAfterSwitchFromFullScreen() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(3840,2160);
      v.window.setReplayArea(100);
      var pk = recording(true);
      for (var view : List.of(v.window.open(9, pk), v.window.perspective(9, recording(false)))) {
        for (int i = 0; i < 250 && !view.pov.loaded(); i++) view.pov.load(null, null, 0, null);
        assertTrue(view.pov.loaded());
      }
      v.paint();
      var r = new ReplayRaster(pk.pov, true);
      r.sizeFor(PovFixedTest.eye());
      for (int i = 0; i < 3; i++) send(v, r, SINGLE, 8000, "PK");
      for (int i = 0; i < 3; i++) {
        send(v, r, COMPANION, 8000, "Victim");
        send(v, r, FOCUS, 8000, "PK");
      }
      var displayed = field(v.window, "displayed");
      for (var frame : List.of(displayed, field(displayed, "companion"),
          field(v.window, "spare"), field(v.window, "companionSpare"))) {
        int n = ((int[]) field(frame, "pixels")).length;
        assertTrue("Retained pixels per pane " + n, n <= ReplayScale.MAX_PIXELS / 2);
      }
    }
  }

  @Test public void switchingCamerasReusesPixelAndTargetArraysWithoutRevivingMenus() throws Exception {
    try (var v = new Viewer()) {
      v.size.setSize(1542,609);
      v.window.setReplayArea(100);
      var pk = recording(true);
      for (var view : List.of(v.window.open(9, pk), v.window.perspective(9, recording(false)))) {
        for (int i = 0; i < 250 && !view.pov.loaded(); i++) view.pov.load(null, null, 0, null);
        assertTrue(view.pov.loaded());
      }
      var g = new java.awt.image.BufferedImage(1542,609,1).createGraphics();
      var arrays = new java.util.IdentityHashMap<Object, Boolean>();
      var masks = new java.util.IdentityHashMap<Object, Boolean>();
      try {
        v.window.render(g);
        var r = new ReplayRaster(pk.pov, true);
        for (int i = 0; i < 37; i++) {
          boolean split = i % 6 >= 3;
          if (split) {
            r.sizeFor(PovFixedTest.eye());
            send(v, r, COMPANION, 8000, "Victim");
          }
          r.sizeFor(PovFixedTest.eye());
          send(v, r, split ? FOCUS : SINGLE, 8000, "PK");
          v.window.render(g);
          Object displayed = field(v.window, "displayed");
          if (i < 12) continue;
          arrays.put(field(displayed, "pixels"), true);
          masks.put(((ReplayTargets)field(v.window, "paintedTargets")).pixels, true);
          if (split) {
            arrays.put(field(field(displayed, "companion"), "pixels"), true);
            masks.put(((ReplayTargets)field(v.window, "companionTargets")).pixels, true);
          } else {
            assertNull(field(displayed, "companion"));
            assertNull(field(v.window, "companionTargets"));
          }
        }
        assertTrue("Cached frame arrays: " + arrays.size(), arrays.size() <= 4);
        assertTrue("Cached target maps: " + masks.size(), masks.size() <= 7);
        assertNotNull(field(v.window, "parkedSplit"));
        v.window.end();
        for (String name : List.of("displayed", "spare", "companionSpare", "parkedSplit", "pending", "paintedTargets", "companionTargets"))
          assertNull(field(v.window, name));
      } finally { g.dispose(); }
    }
  }
}
