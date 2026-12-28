package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import org.junit.Test;

public class PovEquipmentTest {
  private static BufferedImage link(boolean vertical, boolean padded) {
    int w = vertical && !padded ? 6 : 36, h = !vertical && !padded ? 6 : 36;
    var img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    var g = img.createGraphics();
    g.setColor(Color.BLACK);
    g.fillRect(
        vertical && padded ? 15 : 0,
        !vertical && padded ? 15 : 0,
        vertical ? 6 : 36,
        vertical ? 36 : 6);
    g.dispose();
    return img;
  }

  private static BufferedImage gear(boolean padded, int scale) {
    var art = new HashMap<Integer, BufferedImage>();
    var frame = new PovFixed(PovFixedTest.tape(), art, "Tester", false);
    art.put(172, link(true, padded));
    art.put(173, link(false, padded));
    var image = new BufferedImage(190 * scale, 261 * scale, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    g.scale(scale, scale);
    frame.equipment(g, 0, 0);
    g.dispose();
    return image;
  }

  @Test
  public void trimmedAndPaddedChainsHaveTheSameNativeThickness() {
    for (int scale : new int[] {1, 2}) {
      var slim = gear(false, scale);
      var full = gear(true, scale);
      for (int x = 20 * scale; x < 60 * scale; x++)
        assertEquals(
            "vertical x=" + x, x >= 36 * scale && x < 42 * scale, slim.getRGB(x, 135 * scale) != 0);
      for (int y = 80 * scale; y < 121 * scale; y++)
        assertEquals(
            "horizontal y=" + y,
            y >= 97 * scale && y < 103 * scale,
            slim.getRGB(66 * scale, y) != 0);
      assertArrayEquals(
          full.getRGB(0, 0, 190 * scale, 200 * scale, null, 0, 190 * scale),
          slim.getRGB(0, 0, 190 * scale, 200 * scale, null, 0, 190 * scale));
    }
  }

  @Test
  public void stoneUsesTheNativeTextureAtItsRecordedCentreWithAFallback() {
    var art = new HashMap<Integer, BufferedImage>();
    var frame = new PovFixed(PovFixedTest.tape(), art, "Tester", false);
    var image = new BufferedImage(190, 261, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    frame.gearSlot(g, 39, 100);
    assertNotEquals(0, image.getRGB(39, 100));
    var tile = new BufferedImage(36, 36, BufferedImage.TYPE_INT_ARGB);
    tile.setRGB(0, 0, Color.GREEN.getRGB());
    tile.setRGB(35, 35, Color.YELLOW.getRGB());
    art.put(170, tile);
    frame.gearSlot(g, 151, 180);
    g.dispose();
    assertEquals(Color.GREEN.getRGB(), image.getRGB(133, 162));
    assertEquals(Color.YELLOW.getRGB(), image.getRGB(168, 197));
  }
}
