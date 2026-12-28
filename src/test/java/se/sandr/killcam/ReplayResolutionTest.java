package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class ReplayResolutionTest {
  @Test
  public void fixedDoublesTheRasterButNotTheCameraOrHealthBar() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    var r = new ReplayRaster(clip.pov, true);
    int[] backing = r.rgb;
    for (int scale : new int[] {1, 2, 1, 2}) {
      r.resolution.update(765 * scale, false, 200);
      r.sizeFor(PovFixedTest.eye());
      assertTrue(PovProjection.apply(clip, r, 100, 20, 20, 0));
      assertSame(backing, r.rgb);
      assertEquals(516 * scale, r.width);
      assertEquals(338 * scale, r.height);
      float[] p = r.project(2560, 2560, 0);
      assertEquals(260 * scale, p[0], .01);
      assertEquals(171 * scale, p[1], .01);
      assertEquals(512 * scale, r.povFocal, .01);
      ReplayDecoration.overheads(r, java.util.Map.of(), new float[] {20, 20}, -15, null, 25, 30);
      int green = 0, red = 0;
      for (int i = 0; i < r.width * r.height; i++) {
        if (r.rgb[i] == 0xff00) green++;
        if (r.rgb[i] == 0xff0000) red++;
      }
      assertEquals(25 * 5 * scale * scale, green);
      assertEquals(5 * 5 * scale * scale, red);
    }
    r.sizeFor(PovTrack.NONE);
    r.reset(0, 0, 0, 0, 0, 640);
    assertFalse(r.fixedWorld);
    assertEquals(ReplayRaster.FOCAL * r.width / ReplayWindow.WIDTH, r.povFocal, .01);
    assertSame(backing, r.rgb);
  }

  @Test
  public void hugeAndMixedClientsNeverEscapeTheAllocatedStrideEvenBeforeFirstPaint() {
    var b = new PovTrack.Buffer();
    b.put(PovTrack.CAM, 0, PovResizableTest.eye(16384, 16384));
    var r = new ReplayRaster(b.take(0, 0), true);
    int[] backing = r.rgb;
    byte[] hitMap = r.targets.pixels;
    assertTrue(backing.length <= PovProjection.MAX_PIXELS);
    for (int target : new int[] {0, 144, 512, 1280, 3840, Integer.MAX_VALUE}) {
      r.resolution.update(target, true, 500);
      for (int[] eye :
          new int[][] {
            PovResizableTest.eye(16384, 16384),
            PovResizableTest.eye(320, 16384),
            PovResizableTest.eye(16384, 240),
            PovResizableTest.eye(1274, 964),
            PovFixedTest.eye(),
            PovTrack.NONE
          }) {
        r.sizeFor(eye);
        assertTrue(r.width > 0 && r.height > 0 && (long) r.width * r.height <= backing.length);
        assertSame(backing, r.rgb);
        assertSame(hitMap, r.targets.pixels);
        assertEquals(r.width, r.targets.width);
        assertEquals(r.height, r.targets.height);
        r.reset(0, 0, 0, 0, 0, 640);
      }
    }
  }

  @Test
  public void pauseRefinesTheSameFrameAndCollapsesRepeatedDragEvents() {
    var q = new ReplayResolution();
    assertFalse(q.update(765, false, 500));
    q.rendered(500, 10_000_000L);
    assertFalse(q.update(800, true, 525));
    assertFalse(q.update(1000, true, 570));
    assertTrue(q.update(1100, true, 580));
    q.rendered(580, 55_000_000L);
    assertFalse(q.update(1100, true, 700));
    assertTrue(q.update(1530, true, 710));
    assertEquals(1032, q.width(516, 338, 765, ReplayResolution.MAX_DETAIL, false));
    q.rendered(710, 55_000_000L);
    assertFalse(q.update(1530, true, 1710));
    assertFalse(q.update(1530, false, 1720));
  }

  @Test
  public void aSingleSlowFrameDoesNotReduceQualityAndSteadyFastFramesRecover() {
    var q = new ReplayResolution();
    int cap = ReplayResolution.MAX_DETAIL;
    q.update(1530, false, 500);
    q.rendered(500, 90_000_000L);
    assertEquals(1032, q.width(516, 338, 765, cap, false));
    for (int i = 1; i <= 30; i++) q.rendered(500 + i * 40, 35_000_000L);
    int reduced = q.width(516, 338, 765, cap, false);
    assertTrue(reduced >= 516 && reduced < 1032);
    for (int i = 1; i <= 160; i++) q.rendered(1700 + i * 20, 5_000_000L);
    assertEquals(1032, q.width(516, 338, 765, cap, false));
  }

  @Test
  public void integerUiIsExactAndHalfCoveredPixelsBlendWithoutColourBleed() {
    int[] src = {0xffff0000, 0xff0000ff};
    var grid = new ReplayScale.Grid();
    int[] dst = new int[6];
    grid.draw(src, 2, 1, dst, 4, 4, 1, true);
    assertArrayEquals(new int[] {src[0], src[0], src[1], src[1], 0, 0}, dst);
    Arrays.fill(dst, 0x00449933);
    grid.draw(src, 2, 1, dst, 3, 3, 1, true);
    assertEquals(0xff800080, dst[1]);
    grid.draw(new int[] {0, 0, 0}, 3, 1, dst, 3, 3, 1, true);
    assertEquals(src[0], dst[0]);
    assertEquals(src[1], dst[2]);
    grid.draw(new int[] {0x80008000}, 1, 1, dst, 1, 1, 1, true);
    assertEquals(0x7f8000, dst[0] & 0xffffff);
    for (int alpha = 0; alpha <= 255; alpha++) {
      dst[0] = 0xffffff;
      grid.draw(new int[] {alpha * 0x01010101}, 1, 1, dst, 1, 1, 1, true);
      assertEquals("White over white, alpha " + alpha, 0xffffff, dst[0] & 0xffffff);
    }
  }

  @Test
  public void lowerDetailKeepsNativeResizableSharpAndOneHitpointVisible() {
    var b = new PovTrack.Buffer();
    int[] camera = PovResizableTest.eye(1274, 964);
    b.put(PovTrack.CAM, 0, camera);
    var r = new ReplayRaster(b.take(0, 0), true);
    r.resolution.update(1274, false, 200);
    for (int i = 1; i <= 30; i++) r.resolution.rendered(200 + i * 50, 40_000_000L);
    r.sizeFor(camera);
    assertEquals(1274, r.width);
    assertEquals(964, r.height);
    r.resolution.update(390, false, 2500);
    r.sizeFor(camera);
    assertEquals(637, r.width);
    r.reset(0, 0, 0, 0, 0, 640);
    r.healthBar(101, 200, 1);
    assertEquals(0x00ff00, r.rgb[100 * r.width + 51]);
    assertEquals(0xff0000, r.rgb[100 * r.width + 52]);
  }

  @Test
  public void strongReductionKeepsThinLinesInAlternatingPixelsAndReusesBothFrames() {
    var r = new ReplayRaster(null, true);
    r.sizeFor(PovTrack.NONE);
    int[] original = r.rgb;
    for (int i = 0; i < r.width * r.height; i++) r.rgb[i] = (i & 1) == 0 ? 0 : 0xffffff;
    var image =
        new java.awt.image.BufferedImage(177, 102, java.awt.image.BufferedImage.TYPE_INT_RGB);
    int[] pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
    r.output.compose(r, image, pixels, null, null, 0);
    for (int pixel : pixels) assertEquals(0x808080, pixel);
    Arrays.fill(r.rgb, 0x3377aa);
    r.output.compose(r, image, pixels, null, null, 0);
    for (int pixel : pixels) assertEquals(0x3377aa, pixel);
    assertSame(original, r.rgb);
  }

  @Test
  public void hitTestCanDistinguishAdjacentPhysicalPixelsAtTwoTimesScale() {
    var r = new ReplayRaster(null, true);
    r.resolution.update(1530, false, 200);
    r.sizeFor(PovFixedTest.eye());
    r.targets.actor(-1, "Pilot", 10, 10);
    r.targets.pixels[322 * r.width + 420] = r.targets.current;
    assertNotNull(r.targets.menuAt(420, 322, 1032, 676, 210, 161, "Other", 100, null));
    assertNull(r.targets.menuAt(421, 322, 1032, 676, 210, 161, "Other", 100, null));
  }
}
