package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.Rectangle;
import java.util.Arrays;
import org.junit.Test;

public class FixedHideChatTest {
  static int[] expanded() {
    int[] camera = PovFixedTest.eye();
    camera[9] = 476;
    return camera;
  }

  static PovTrack toggle() {
    var tape = PovFixedTest.tape();
    tape.rows(CAM).add(new Row(500, expanded()));
    tape.rows(CAM).add(new Row(1000, PovFixedTest.eye()));
    return tape;
  }

  @Test public void onlyExactExpandedFixedViewportSwitchesWorldAndProjection() throws Exception {
    byte[] base = {5, 6, 9};
    var clip = ReplayFixture.clip(243);
    clip.pov = PovTrack.decode(toggle().encode(base), base);
    var raster = new ReplayRaster(clip.pov, true);
    for (int time : new int[]{499, 500, 999, 1000, 900, 0}) {
      var camera = clip.pov.at(CAM, time);
      boolean expanded = time >= 500 && time < 1000;
      assertTrue(PovProjection.fixed(camera));
      assertFalse(PovProjection.resizable(camera));
      raster.resolution.update(765, true, time);
      raster.sizeFor(camera);
      assertTrue(raster.fixedWorld);
      assertEquals(516, raster.width);
      assertEquals(expanded ? 480 : 338, raster.height);
      assertTrue(PovProjection.apply(clip, raster, time, 20, 20, 0));
      assertEquals(expanded ? 242 : 171, raster.povCenterY, .01f);
      assertEquals(260, raster.povCenterX, .01f);
      assertEquals(512, raster.povFocal, .01f);
    }
    for (int i = 6; i <= 11; i++) {
      var camera = expanded();
      camera[i]--;
      assertFalse(PovProjection.fixed(camera));
    }
  }

  @Test public void clickAreaGrowsWithWorldButNotOverTextOrChannels() {
    var scene = new Rectangle(4,4,512,476);
    var gate = new PovCapture.Gate(scene, new Rectangle(0,480,519,23), new Rectangle(), new Rectangle(), 0, true);
    assertTrue(gate.contains(4,338));
    assertTrue(gate.contains(515,479));
    assertFalse(gate.contains(100,480));
    assertFalse(gate.contains(516,479));
    assertFalse(new PovCapture.Gate(scene, new Rectangle(0,338,519,165), new Rectangle(), new Rectangle(), 0, true)
        .contains(300,401));
  }

  @Test public void extraWorldRowsReplacePaperAtNativeAndDoubleSizeThenChatReturns() {
    var tape = toggle();
    var hud = new PovHud(tape, null, "Player");
    var raster = new ReplayRaster(tape, true);
    for (int scale : new int[]{1, 2}) {
      int width = 765 * scale, height = 503 * scale;
      int[] pixels = new int[width * height];
      var output = ReplayScale.packedImage(pixels, width, height, false);
      for (int time : new int[]{0, 500, 1000, 750}) {
        boolean hidden = time >= 500 && time < 1000;
        raster.resolution.update(width, true, time);
        raster.sizeFor(tape.at(CAM, time));
        assertEquals(516 * scale, raster.width);
        assertEquals((hidden ? 480 : 338) * scale, raster.height);
        Arrays.fill(raster.rgb, 0x11a3b4);
        raster.output.compose(raster, output, pixels, hud, null, time);
        assertEquals(0x11a3b4, output.getRGB(85*scale, 310*scale) & 0xffffff);
        assertEquals(hidden, (output.getRGB(90*scale, 410*scale) & 0xffffff) == 0x11a3b4);
        assertNotEquals(0x11a3b4, output.getRGB(85*scale, 490*scale) & 0xffffff);
        assertNotEquals(0x11a3b4, output.getRGB(623*scale, 416*scale) & 0xffffff);
      }
    }
  }
}
