package se.sandr.killcam;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;

public class ReplayOverlayPlacementTest {
  private static final int BLOCK = 0x2374c3, ZERO = 0x97e9f2, AMOUNT = 0xfebf7e;

  private static ReplayClip fight(int view, boolean moving) throws Exception {
    var c = ReplayPlayerBarsTest.pk();
    var icons = ReplayFixture.sample(0, 243).overheads;
    icons.player_bar = true;
    c.overheads.clear();
    c.overheads.add(new ReplayClip.Overheads(0, icons));
    c.names.remember(25, "Mega Hard", 113);
    for (var f : c.frames) {
      f.state.actor.x = 3223;
      f.state.actor.y = 3218;
      f.state.actor.yaw = 0;
      f.state.hp = 10;
      f.state.max_hp = 50;
    }
    for (var f : c.crowd.frames) for (var m : f.members) {
      m.actor.x = !moving ? 3223 : f.time < 9600 ? 3221 : f.time >= 9900 ? 3225 : 3223;
      m.actor.y = 3218;
      m.actor.yaw = 0;
      m.actor.playerBar = 27;
    }
    c = ReplayCodec.decode(ReplayCodec.encodePrivate(c));
    if (view != 0) {
      int[] cam = view == 1 ? PovFixedTest.eye() : PovResizableTest.eye(940, 720);
      cam[1] = -4000;
      cam[2] = 4000;
      c.pov = new PovTrack();
      c.pov.rows(PovTrack.CAM).add(new PovTrack.Row(0, cam));
    }
    return c;
  }

  private static void style(ReplayScene scene, int id, int background, int digit) {
    var s = new ReplaySprites.Style();
    s.cycles = 70;
    s.fade = -1;
    s.font = 494;
    s.format = "%1";
    s.color = digit;
    s.sprites = new int[] {-1, -1, id, -1};
    scene.hitsplats.put(id, s);
    int[] body = new int[22 * 22], glyph = new int[3 * 7];
    Arrays.fill(body, background);
    Arrays.fill(glyph, 1);
    scene.sprites.put(id, new ReplayDecoration.Sprite(22, 22, 0, 0, 0, body));
    for (char c = '0'; c <= '9'; c++)
      scene.sprites.put(0x40000000 | s.font << 8 | c, new ReplayDecoration.Sprite(3, 7, 0, 5, 4, glyph));
  }

  static ReplayScene scene(ReplayClip c) {
    var s = new ReplayScene(c);
    style(s, ReplaySprites.DAMAGE_ME, 0xbd1000, AMOUNT);
    style(s, ReplaySprites.BLOCK_ME, BLOCK, ZERO);
    var b = ByteBuffer.allocate(112).putInt(4).putInt(2);
    for (int[] v : new int[][] {{-39,0,0},{39,0,0},{39,-175,0},{-39,-175,0}})
      for (int n : v) b.putFloat(n);
    for (int[] face : new int[][] {{0,1,2},{0,2,3}}) {
      for (int n : face) b.putInt(n);
      b.putInt(0x6844).putInt(0).putInt(-1).putInt(0);
    }
    ReplayMesh mesh = new ReplayMesh(b.flip());
    for (var pose : s.assets().poses) s.meshes.put(pose.id, mesh);
    return s;
  }

  private static long count(int[] image, int color) {
    return Arrays.stream(image).filter(p -> (p & 0xffffff) == color).count();
  }

  private static int[] image(ReplayRaster r, int width, int height) {
    if (r.resolution == null) return Arrays.copyOf(r.rgb, r.width * r.height);
    int[] pixels = new int[width * height];
    r.output.compose(r, ReplayScale.packedImage(pixels, width, height, false),
        pixels, null, null, 0);
    return pixels;
  }

  @Test public void amountsAndBothBarsSurviveCrossingSeekingAndNativeExport() throws Exception {
    for (int view = 0; view < 3; view++) for (boolean interactive : new boolean[]{true, false}) {
      var c = fight(view, true);
      var s = scene(c);
      var r = new ReplayRaster(c.pov, interactive);
      var playback = new ReplayPlayback(c, 0);
      if (view == 0) playback.camera = new ReplayPlayback.Camera(0, 252, 2050);
      int[] previous = null;
      for (int t : new int[]{9600, 9650, 9700, 9750, 9800, 12000, 9700}) {
        s.renderPixels(r, 1, t, playback);
        int[] pixels = image(r, r.fixedWorld ? 765 : r.width, r.fixedWorld ? 503 : r.height);
        if (t == 12000) {
          assertEquals(0, count(pixels, ZERO) + count(pixels, AMOUNT));
          continue;
        }
        assertEquals(165, count(pixels, 0xff00));
        assertEquals(135, count(pixels, 0xff0000));
        assertEquals(21, count(pixels, ZERO));
        assertEquals(63, count(pixels, AMOUNT));
        if (t == 9700) {
          if (previous != null) assertArrayEquals(previous, pixels);
          previous = pixels;
          int p = 0;
          while (p < r.width * r.height && r.targets.pixels[p] == 0) p++;
          var menu = r.targets.menu(p % r.width, p / r.width, r.width, r.height, c.name, 126, null);
          assertNotNull(menu);
          assertEquals(2, menu.rows.size());
          assertEquals(" Mega Hard", menu.rows.get(1).target);
          assertEquals("  (level-113)", menu.rows.get(1).suffix);
        }
      }
    }
  }

  @Test public void stackedBarsStayVisibleAfterTheHudMasksTheViewportMargins() throws Exception {
    var c = fight(2, false);
    for (var f : c.crowd.frames) for (var m : f.members)
      m.actor.motion = new KillCamRuntime.MotionData(74, 64, -1, 0, false);
    int[] full = PovResizableTest.eye(1000, 700);
    full[5] = 1168;
    int[] inset = full.clone();
    inset[7] = 70;
    inset[9] = 560;
    var cameras = c.pov.rows(PovTrack.CAM);
    cameras.set(0, new PovTrack.Row(0, inset));
    cameras.add(new PovTrack.Row(3000, full));
    var hud = new PovHud(c.pov, c.levels, c.name);
    var s = scene(c);
    var r = new ReplayRaster(c.pov, true);
    var playback = new ReplayPlayback(c, 0);
    int[] pixels = new int[1000 * 700];
    var image = ReplayScale.packedImage(pixels, 1000, 700, false);
    for (int time : new int[]{2900, 3000, 2900}) {
      s.renderPixels(r, 1, time, playback);
      r.output.compose(r, image, pixels, hud, hud.resizeAt(time), time);
      assertEquals(165, count(pixels, 0xff00));
      assertEquals(135, count(pixels, 0xff0000));
      assertEquals(time == 3000 ? 135 : 0, count(Arrays.copyOf(pixels, 70 * 1000), 0xff00));
    }
  }

  @Test public void displacedHitGroupsRespectBothMarginsInAHalfSizePane() throws Exception {
    var c = fight(2, false);
    int[] camera = PovResizableTest.eye(1000, 700);
    camera[6] = 100;
    camera[7] = 70;
    camera[8] = 800;
    camera[9] = 560;
    c.pov.rows(PovTrack.CAM).set(0, new PovTrack.Row(0, camera));
    var r = new ReplayRaster(c.pov, false);
    scene(c).renderPixels(r, 1, 2900, new ReplayPlayback(c, 0));
    var hits = new ReplayDecoration.Placement(10);
    hits.reserve(r, 500, 350);
    hits.add(1, 100, 286, 20, 20);
    int first = hits.size();
    var lower = hits.add(2, 100, 290, 20, 20);
    assertTrue(hits.settle(first, 500, 350, false));
    assertEquals(264, lower.y);
    hits.add(3, 419, 35, 18, 280);
    first = hits.size();
    var right = hits.add(4, 421, 100, 20, 20);
    assertTrue(hits.settle(first, 500, 350, false));
    assertEquals(397, right.x);
    assertEquals(100, right.y);
  }

  @Test public void simultaneousBlockAndDamageKeepBothSlotsEvenWhenStacked() throws Exception {
    var c = fight(0, false);
    var s = scene(c);
    var r = new ReplayRaster(null, true);
    s.renderPixels(r, 1, 9600, new ReplayPlayback(c, 0));
    var pixels = image(r, r.width, r.height);
    assertEquals(21, count(pixels, ZERO));
    assertEquals(63, count(pixels, AMOUNT));
    assertArrayEquals(pixels, image(r, r.width, r.height));
  }

  @Test public void unobstructedSlotsKeepTheirProjectedOffsets() throws Exception {
    var c = fight(0, false);
    c.overheads.clear();
    for (var f : c.crowd.frames) for (var m : f.members) {
      m.actor.x = 3226;
      m.actor.playerBar = -1;
    }
    var s = scene(c);
    var playback = new ReplayPlayback(c, 0);
    playback.camera = new ReplayPlayback.Camera(0, 252, 2050);
    var r = new ReplayRaster();
    s.renderPixels(r, 1, 9600, playback);
    float[] p = r.spritePoint((3226 - c.origin.x + ReplayGround.RADIUS + .5f) * 128,
        (3218 - c.origin.y + ReplayGround.RADIUS + .5f) * 128, 145);
    int index = (Math.round(p[1]) - 1) * r.width + Math.round(p[0]);
    assertEquals(ZERO, r.rgb[index]);
    assertEquals(AMOUNT, r.rgb[index - 20 * r.width]);
  }

  @Test public void smallestSplitPreservesEvenFilteredBarEdges() throws Exception {
    int width = ReplayWindow.MIN_DRAG_WIDTH;
    var pane = new ReplaySplit(width, ReplaySplit.heightFor(width)).pane(true, 765, 503);
    var c = fight(1, false);
    var s = scene(c);
    var r = new ReplayRaster(c.pov, true);
    var playback = new ReplayPlayback(c, 0);
    r.resolution.update(pane.width, false, 100);
    s.renderPixels(r, 1, 9600, playback);
    int[] actual = image(r, pane.width, pane.height);
    assertTrue(count(actual, BLOCK) > 0);
    r.hits.clear();
    int[] bars = image(r, pane.width, pane.height);
    c.overheads.clear();
    for (var f : c.crowd.frames) for (var m : f.members) m.actor.playerBar = -1;
    s.renderPixels(r, 1, 9600, playback);
    r.hits.clear();
    int[] bare = image(r, pane.width, pane.height);
    int checked = 0;
    for (int i = 0; i < bars.length; i++) if (bars[i] != bare[i]) {
      assertEquals(bars[i], actual[i]);
      checked++;
    }
    assertTrue(checked > 0);
  }

  @Test public void reducedAndEnlargedPanesPreserveBarPixels() throws Exception {
    for (int view = 0; view < 3; view++) {
      var c = fight(view, false);
      var s = scene(c);
      var r = new ReplayRaster(c.pov, true);
      var playback = new ReplayPlayback(c, 0);
      int w = view == 0 ? 708 : view == 1 ? 765 : 940;
      int h = view == 0 ? 408 : view == 1 ? 503 : 720;
      for (int width : new int[]{285, 380, 537, w, w * 2}) {
        int height = (int) Math.round(width * (double) h / w);
        r.resolution.update(width, false, 100);
        s.renderPixels(r, 1, 9600, playback);
        int[] actual = image(r, width, height);
        assertTrue(count(actual, BLOCK) > 0);
        r.hits.clear();
        int[] bars = image(r, width, height);
        int checked = 0;
        for (int i = 0; i < bars.length; i++) {
          int rgb = bars[i] & 0xffffff;
          if (rgb == 0xff00 || rgb == 0xff0000) {
            assertEquals(bars[i], actual[i]);
            checked++;
          }
        }
        assertTrue(checked > 0);
      }
    }
  }
}
