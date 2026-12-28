package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import net.runelite.api.gameval.InterfaceID;
import org.junit.Test;

public final class PovFixedTest {
  static int[] eye() {
    return new int[] {0, -2000, 2000, 0, 2048, 512, 4, 4, 512, 334, 765, 503};
  }

  static PovTrack tape() {
    var b = new Buffer();
    b.put(CAM, 0, eye());
    b.put(PANEL, 0, InterfaceID.INVENTORY, 547, 205, 190, 261, 0);
    b.put(VITAL, 0, 58, 99, 99, 99, 9910, 1000, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0);
    b.put(CLICKS, 7080, 335, 325, 1);
    b.put(ACTION, 7100, 2, 0, 0, -1, 335, 325);
    b.put(POINTER, 7190, 650, 293, 0);
    b.put(POINTER, 7350, NONE);
    b.put(PANEL, 7540, InterfaceID.WORNITEMS, 547, 205, 190, 261, 0);
    b.put(GEAR, 7540, new int[22]);
    b.put(PANEL, 7990, InterfaceID.STATS, 547, 205, 190, 261, 0);
    b.put(PANEL, 8200, InterfaceID.PRAYERBOOK, 547, 205, 190, 261, 0);
    b.put(PANEL, 8500, InterfaceID.MAGIC_SPELLBOOK, 547, 205, 190, 261, 0);
    b.put(PANEL, 8900, InterfaceID.COMBAT_INTERFACE, 547, 205, 190, 261, 0);
    b.put(PANEL, 9290, NONE);
    return b.take(0, 0);
  }

  @Test
  public void oldRecordingUsesTheNativeViewportAndNoFakeZoom() throws Exception {
    var clip = ReplayFixture.clip(243);
    byte[] base = {9, 5, 0};
    byte[] legacy = tape().encode(base);
    assertEquals(0x504f5601, ByteBuffer.wrap(legacy).getInt());
    clip.pov = PovTrack.decode(legacy, base);
    assertEquals(0, clip.pov.total(MINIMAP));
    var raster = new ReplayRaster();
    assertTrue(PovProjection.apply(clip, raster, 300, 20, 20, 0));
    float[] projected = raster.project(20 * 128, 20 * 128, 0);
    assertEquals(260, projected[0], .02);
    assertEquals(171, projected[1], .02);
    assertEquals(512, raster.povFocal, .001);
    int[] resizable = eye();
    resizable[8] = 765;
    assertFalse(PovProjection.fixed(resizable));
    assertFalse(PovProjection.fixed(NONE));
    assertEquals(4, PovMinimap.zoom(NONE), .0001);
  }

  @Test
  public void mapZoomYawAndLateSeeksRoundTripWithoutChangingTheBase() throws Exception {
    byte[] base = {2, 0, 1};
    var tape = tape();
    tape.rows(MINIMAP).add(new Row(0, new int[] {0, 1024}));
    tape.rows(MINIMAP).add(new Row(7000, new int[] {4096, 1536}));
    byte[] packet = tape.encode(base);
    assertEquals(0x504f5602, ByteBuffer.wrap(packet).getInt());
    var restored = PovTrack.decode(packet, base);
    assertEquals(Math.PI / 2, PovMinimap.angle(eye(), restored.at(MINIMAP, 7110)), .0001);
    assertEquals(6, PovMinimap.zoom(restored.at(MINIMAP, 7110)), .0001);
    assertEquals(4, PovMinimap.zoom(restored.at(MINIMAP, 6999)), .0001);
    assertArrayEquals(new byte[] {2, 0, 1}, base);
    assertThrows(IOException.class, () -> PovTrack.decode(packet, new byte[] {9}));
    tape.rows(MINIMAP).add(new Row(9200, new int[] {-1, -1}));
    assertThrows(IOException.class, () -> PovTrack.decode(tape.encode(base), base));
  }

  @Test
  public void fixedBarsAndMapAreAllowedButNeverChatOrOffCanvas() {
    var gate =
        new PovCapture.Gate(
            new Rectangle(4, 4, 512, 334),
            new Rectangle(),
            new Rectangle(547, 205, 190, 261),
            new Rectangle(),
            4,
            true);
    for (int[] point :
        new int[][] {{4, 4}, {515, 337}, {642, 84}, {532, 51}, {739, 184}, {527, 480}, {582, 222}})
      assertTrue(Arrays.toString(point), gate.contains(point[0], point[1]));
    for (int[] point :
        new int[][] {{200, 338}, {518, 483}, {440, 494}, {740, 503}, {765, 15}, {-1, 5}})
      assertFalse(Arrays.toString(point), gate.contains(point[0], point[1]));
    var shielded =
        new PovCapture.Gate(
            new Rectangle(),
            new Rectangle(500, 0, 265, 503),
            new Rectangle(),
            new Rectangle(),
            4,
            true);
    assertFalse(shielded.contains(642, 84));
    assertFalse(shielded.contains(572, 487));
  }

  @Test
  public void chatKeepsThePlayerPromptButNeverPrintsActionsOrHitpointChanges() {
    var t = tape();
    int[] hit = t.at(VITAL, 0).clone();
    hit[0] = 0;
    t.rows(VITAL).add(new Row(8000, hit));
    var hud = new PovHud(t, null, "Pilot");
    var world = new BufferedImage(708, 408, BufferedImage.TYPE_INT_RGB);
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    hud.composeFixed(image, world, null, 0);
    int[] clean = image.getRGB(0, 338, 519, 142, null, 0, 519);
    assertTrue(Arrays.stream(image.getRGB(145, 378, 210, 48, null, 0, 210)).distinct().count() > 1);
    for (int t0 : new int[] {7100, 8000, 12000, 500}) {
      hud.composeFixed(image, world, null, t0);
      assertArrayEquals(clean, image.getRGB(0, 338, 519, 142, null, 0, 519));
    }
    new PovHud(t, null, "Second").composeFixed(image, world, null, 8000);
    assertArrayEquals(
        Arrays.copyOf(clean, 519 * 120), image.getRGB(0, 338, 519, 120, null, 0, 519));
    assertFalse(Arrays.equals(clean, image.getRGB(0, 338, 519, 142, null, 0, 519)));
  }

  @Test
  public void fixedTitleHasDarkCutAndLightLipAcrossThePaper() {
    var frame = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var world = new BufferedImage(512, 334, BufferedImage.TYPE_INT_RGB);
    new PovHud(tape(), null, "Pilot").composeFixed(frame, world, null, 0);
    var image = frame.getSubimage(0, 338, 519, 142);
    int paper = image.getRGB(90, 60);
    int[] cut = image.getRGB(135, 30, 225, 65, null, 0, 225);
    assertTrue(Arrays.stream(cut).anyMatch(p -> p < paper));
    assertTrue(Arrays.stream(cut).anyMatch(p -> p > paper));
    assertTrue(Arrays.stream(cut).distinct().count() >= 5);
    assertTrue(Arrays.stream(image.getRGB(135, 30, 17, 65, null, 0, 17)).anyMatch(p -> p != paper));
    assertTrue(Arrays.stream(image.getRGB(349, 30, 14, 65, null, 0, 14)).anyMatch(p -> p != paper));
  }

  @Test
  public void clicksAndTabChangesSeekBackToTheExactSamePixels() {
    var t = tape();
    var hud = new PovHud(t, ReplayFixture.clip(243).levels, "Pilot");
    var world = new BufferedImage(708, 408, BufferedImage.TYPE_INT_RGB);
    var pixels = ((java.awt.image.DataBufferInt) world.getRaster().getDataBuffer()).getData();
    Arrays.fill(pixels, 0x338822);
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    hud.composeFixed(image, world, null, 7190);
    int[] expected = image.getRGB(0, 0, 765, 503, null, 0, 765);
    assertEquals(0xff338822, image.getRGB(4, 4));
    assertEquals(0xff338822, image.getRGB(515, 337));
    assertNotEquals(0xff338822, image.getRGB(516, 80));
    assertNotEquals(0xff338822, image.getRGB(7, 338));
    assertEquals(0xffffffff, image.getRGB(653, 301));
    hud.composeFixed(image, world, null, 100);
    assertNotEquals(0xffffffff, image.getRGB(653, 301));
    assertEquals(0xff338822, image.getRGB(335, 325));
    int[] samples = {0, 7540, 8000, 8230, 8500, 8900, 9300};
    int[] selected = {3, 4, 1, 5, 6, 0, -1};
    for (int i = 0; i < samples.length; i++) {
      assertEquals(selected[i], PovFixed.selected(t.at(PANEL, samples[i])));
      hud.composeFixed(image, world, null, samples[i]);
    }
    hud.composeFixed(image, world, null, 7190);
    assertArrayEquals(expected, image.getRGB(0, 0, 765, 503, null, 0, 765));
  }

  @Test
  public void reusedMinimapClipsKeepExactEdgesAcrossRotationHidingAndRewind() {
    var t = tape();
    t.rows(MINIMAP).add(new Row(100, new int[] {0, 1024}));
    t.rows(MINIMAP).add(new Row(200, new int[] {8373, 1536}));
    t.rows(MINIMAP).add(new Row(300, new int[] {4096, 0}));
    var map = new PovMinimap();
    var atlas = new BufferedImage(236, 236, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < 236; y++)
      for (int x = 0; x < 236; x++) atlas.setRGB(x, y, (x << 16) | (y << 8) | 91);
    var art = Map.of(169, atlas.getSubimage(15, 25, 50, 50));
    map.begin(atlas, 29.5f, 27, null, null);
    map.actor(40, 25, false, -1);
    int[] a = new int[765 * 503], b = new int[a.length];
    var original = ReplayScale.packedImage(a, 765, 503, true);
    var reused = ReplayScale.packedImage(b, 765, 503, true);
    try (var clips = new PovMinimap.FixedClips(reused)) {
      for (int time : new int[] {0, 110, 210, 310, 220, 30, 120}) {
        Arrays.fill(a, 0xff627384);
        Arrays.fill(b, 0xff627384);
        var g = original.createGraphics();
        var h = reused.createGraphics();
        try {
          PovPaint.pixelHints(g, true);
          PovPaint.pixelHints(h, true);
          PovMinimap.paint(g, art, t.sample(time), map, null);
          PovMinimap.paint(h, art, t.sample(time), map, null, clips);
          assertArrayEquals("Time " + time, a, b);
        } finally {
          h.dispose();
          g.dispose();
        }
      }
    }
  }

  @Test
  public void minimapTracksActorsRotatesAndDoesNotKeepActorsAfterSeek() {
    var t = tape();
    t.rows(MINIMAP).add(new Row(0, new int[] {0, 1024}));
    t.rows(MINIMAP).add(new Row(600, new int[] {4096, 2048}));
    var map = new PovMinimap();
    map.begin(new BufferedImage(164, 164, BufferedImage.TYPE_INT_RGB), 20, 20, null, null);
    map.actor(22, 20, false, -1);
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      PovMinimap.paint(g, Map.of(), t.sample(10), map, null);
      assertEquals(Color.YELLOW.getRGB(), image.getRGB(650, 84));
      assertEquals(Color.WHITE.getRGB(), image.getRGB(642, 84));
      PovMinimap.paint(g, Map.of(), t.sample(610), map, null);
      assertEquals(Color.YELLOW.getRGB(), image.getRGB(642, 100));
      assertEquals(Color.BLACK.getRGB(), image.getRGB(650, 84));
      map.repeat();
      PovMinimap.paint(g, Map.of(), t.sample(610), map, null);
      assertEquals(Color.BLACK.getRGB(), image.getRGB(642, 100));
    } finally {
      g.dispose();
    }
  }

  @Test
  public void minimapStaysBlackWithoutVisibleMapEvenWhenSeekingBack() throws Exception {
    var t = tape();
    t.rows(MINIMAP).add(new Row(100, new int[] {0, 1024}));
    t.rows(MINIMAP).add(new Row(200, new int[] {0, 0}));
    var map = new PovMinimap();
    map.begin(new BufferedImage(164, 164, BufferedImage.TYPE_INT_RGB), 20, 20, null, null);
    map.actor(22, 20, false, -1);
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      for (int time : new int[] {160, 220, 170, 50}) {
        PovMinimap.paint(g, Map.of(), t.sample(time), map, null);
        boolean visible = time >= 100 && time < 200;
        assertEquals((visible ? Color.YELLOW : Color.BLACK).getRGB(), image.getRGB(650, 84));
        assertEquals((visible ? Color.WHITE : Color.BLACK).getRGB(), image.getRGB(642, 84));
      }
    } finally {
      g.dispose();
    }
  }

  @Test
  public void fixedFrameFitsAndPreservesPerspectiveAtBothSizes() {
    var bounds = new Rectangle(0, 0, 765, 503);
    assertEquals(bounds, ReplayWindow.fixedBounds(bounds, 0));
    for (int width : new int[] {320, 512, 765, 900, 1440, 1920, 3840}) {
      Rectangle canvas = new Rectangle(0, 0, width, width * 2 / 3);
      for (int area : new int[] {0, 10, 20, 50, 100}) {
        var box = ReplayWindow.fixedBounds(canvas, area);
        assertTrue(canvas.contains(box));
        assertEquals(box.width * 503. / 765, box.height, 1.0);
        int at = (int) Math.floor((335.5 / 765) * box.width);
        assertEquals(335, ReplayWindow.toNative(at, box.width, 765), .5 * 765 / box.width + 1);
      }
    }
  }
}
