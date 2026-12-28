package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class ReplayHitQualityTest {
  private final Map<Integer, ReplayDecoration.Sprite> sprites = new HashMap<>();
  private final ReplaySprites.Style style = new ReplaySprites.Style();
  private final ReplayRaster raster = new ReplayRaster(null, true);
  private BufferedImage image;
  private int[] pixels;
  private static final int PAPER = 0x242b2a;

  public ReplayHitQualityTest() {
    style.cycles = 70;
    style.fade = -1;
    style.format = "%1";
    style.sprites = new int[] {-1, -1, 20, -1};
    style.font = 494;
    style.color = 0xffffff;
    int[] red = new int[22 * 22];
    Arrays.fill(red, 0xbd1000);
    sprites.put(20, new ReplayDecoration.Sprite(22, 22, 0, 0, 0, red));
    glyph('1', ".#.", "##.", ".#.", ".#.", ".#.", ".#.", "###");
    glyph('3', "###", "..#", "..#", "###", "..#", "..#", "###");
    glyph('0', "###", "#.#", "#.#", "#.#", "#.#", "#.#", "###");
  }

  private void glyph(char c, String... rows) {
    int w = rows[0].length(), h = rows.length;
    int[] glyph = new int[w * h];
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) if (rows[y].charAt(x) == '#') glyph[y * w + x] = 1;
    sprites.put(
        0x40000000 | style.font << 8 | c, new ReplayDecoration.Sprite(w, h, 0, 5, w + 1, glyph));
  }

  private void size(int w) {
    int h = (int) Math.round(w * (double) ReplayRaster.HEIGHT / ReplayRaster.WIDTH);
    image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    raster.resolution.update(w, false, 100);
    raster.sizeFor(PovTrack.NONE);
  }

  private String render(int x, int y, int amount) {
    raster.reset(0, 0, 0, 0, 0, 1);
    assertTrue(ReplayDecoration.hit(raster, sprites, style, x, y, amount, 0, 0));
    raster.output.compose(raster, image, pixels, null, null, 0);
    int w = image.getWidth(), h = image.getHeight(), x0 = w, y0 = h, x1 = -1, y1 = -1;
    for (int i = 0; i < pixels.length; i++)
      if ((pixels[i] & 0xffffff) != PAPER) {
        x0 = Math.min(x0, i % w);
        x1 = Math.max(x1, i % w);
        y0 = Math.min(y0, i / w);
        y1 = Math.max(y1, i / w);
      }
    assertTrue(x1 >= x0 && y1 >= y0);
    int hash = 1;
    for (int iy = y0; iy <= y1; iy++)
      for (int ix = x0; ix <= x1; ix++) hash = 31 * hash + (pixels[iy * w + ix] & 0xffffff);
    return (x1 - x0 + 1) + "x" + (y1 - y0 + 1) + "-" + Integer.toHexString(hash);
  }

  @Test
  public void movingOnePixelDoesNotChangeTheShapeOrBrightnessOfTheDigits() {
    for (int width : new int[] {1320, 537, 708, 1104, 1416}) {
      size(width);
      for (int amount : new int[] {13, 0}) {
        String expected = render(300, 170, amount);
        for (int p = 1; p <= 6; p++)
          assertEquals(
              "width " + width + ", value " + amount + ", step " + p,
              expected,
              render(300 + p, 170 + p, amount));
      }
    }
  }

  @Test
  public void twoTimesSizeKeepsTheExactNativePixelsIncludingFontShadow() {
    size(708);
    style.ascent = 10;
    render(300, 170, 13);
    assertEquals(0xffffff, pixels[168 * 708 + 297] & 0xffffff);
    assertEquals(0, pixels[169 * 708 + 298] & 0xffffff);
    int[] nativePixels = pixels;
    size(1416);
    render(300, 170, 13);
    for (int y = 150; y < 190; y++)
      for (int x = 280; x < 320; x++)
        for (int dy = 0; dy < 2; dy++)
          for (int dx = 0; dx < 2; dx++)
            assertEquals(
                nativePixels[y * 708 + x] & 0xffffff,
                pixels[(2 * y + dy) * 1416 + 2 * x + dx] & 0xffffff);
  }

  @Test
  public void fourSimultaneousHitsStayApartWhenTheReplayIsVerySmall() {
    size(200);
    raster.reset(0, 0, 0, 0, 0, 1);
    for (int slot = 0; slot < 4; slot++)
      assertTrue(ReplayDecoration.hit(raster, sprites, style, 354, 204, 0, 0, slot));
    raster.output.compose(raster, image, pixels, null, null, 0);
    for (int[] at : new int[][] {{100, 57}, {100, 42}, {89, 50}, {111, 50}}) {
      boolean glyph = false;
      for (int x = at[0] - 3; x <= at[0] + 3; x++)
        for (int y = at[1] - 3; y <= at[1] + 3; y++) glyph |= (pixels[y * 200 + x] & 255) > 128;
      assertTrue("missing number at " + Arrays.toString(at), glyph);
    }
  }

  @Test
  public void edgesClipAndResetClearsAllPriorHits() {
    size(537);
    for (int x : new int[] {0, 708}) for (int y : new int[] {0, 408}) render(x, y, 13);
    raster.reset(0, 0, 0, 0, 0, 1);
    assertTrue(raster.hits.empty());
    assertFalse(ReplayDecoration.hit(raster, sprites, style, 300, 170, 13, 1400, 0));
    raster.output.compose(raster, image, pixels, null, null, 0);
    assertTrue(Arrays.stream(pixels).allMatch(pixel -> (pixel & 0xffffff) == PAPER));
  }

  @Test
  public void fadeAppliesOnceToTheWholeSymbolAndDoesNotContaminateTheCachedImage() {
    style.fade = 20;
    size(708);
    int bright = 0;
    for (int elapsed : new int[] {0, 900, 0}) {
      raster.reset(0, 0, 0, 0, 0, 1);
      assertTrue(ReplayDecoration.hit(raster, sprites, style, 300, 170, 13, elapsed, 0));
      raster.output.compose(raster, image, pixels, null, null, 0);
      int white = pixels[166 * 708 + 297] & 0xffffff;
      if (elapsed == 0) assertEquals(0xffffff, bright = white);
      else assertTrue(white > PAPER && white < bright);
    }
  }
}
