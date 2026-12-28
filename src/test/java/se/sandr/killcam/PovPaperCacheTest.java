package se.sandr.killcam;

import static org.junit.Assert.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import org.junit.Test;

public class PovPaperCacheTest {
  private static BufferedImage draw(PovFixed fixed, int w) {
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      PovPaint.pixelHints(g, true);
      fixed.chat(g, 0, 0, w, 142, PovFixed.ChatStyle.PAPER);
    } finally { g.dispose(); }
    return image;
  }

  private static BufferedImage cached(PovFixed fixed) throws Exception {
    var entry = PovFixed.class.getDeclaredField("paper");
    entry.setAccessible(true);
    Object frame = entry.get(fixed);
    if (frame == null) return null;
    var image = frame.getClass().getDeclaredField("image");
    image.setAccessible(true);
    return (BufferedImage) image.get(frame);
  }

  @Test
  public void changingGeometryDoesNotAllocatePaperAndStableFramesAreExact() throws Exception {
    var art = new LinkedHashMap<Integer, BufferedImage>();
    var frame = new PovFixed(new PovTrack(), art, "Pilot", true);
    for (int w = 300; w < 320; w++) {
      draw(frame, w);
      assertNull("cache must wait for stable geometry", cached(frame));
    }
    var direct = draw(frame, 519);
    assertNull(cached(frame));
    var reused = draw(frame, 519);
    assertNotNull(cached(frame));
    assertArrayEquals(direct.getRGB(0, 0, 765, 503, null, 0, 765),
        reused.getRGB(0, 0, 765, 503, null, 0, 765));
    var pixels = new BufferedImage(6, 6, BufferedImage.TYPE_INT_RGB);
    pixels.setRGB(1, 1, Color.RED.getRGB());
    art.put(1017, pixels);
    draw(frame, 519);
    assertNull("updated art invalidates cache", cached(frame));
    draw(frame, 519);
    assertNotNull(cached(frame));
  }
}
