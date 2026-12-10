package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.util.Map;
import org.junit.Test;

public class ReplayRasterTest {
  @Test public void removesSceneryThatCoversThePlayerButKeepsWallsBehindThem() {
    ReplayRaster raster = new ReplayRaster();
    raster.reset(10, 10, 100, 0, 0, 1000);
    float[][] subject = {
        raster.project(1280, 1280, 60), raster.project(1280, 1280, 100), raster.project(1280, 1280, 140)
    };
    ReplayMesh wall = wall(-1, -200);
    int background = center(raster);
    raster.scenery(wall, Map.of(), 10, 8, 0, 0, subject);
    assertEquals(background, center(raster));

    raster.scenery(wall, Map.of(), 10, 12, 0, 0, subject);
    assertNotEquals(background, center(raster));
  }

  @Test public void usesViewerBrightnessForFlatColorsWithoutGradingNativeTexturesTwice() {
    ReplayRaster raster = new ReplayRaster();
    ReplayMesh flat = wall(-1, -200);
    ReplayMesh textured = wall(0, -200);
    var textures = Map.of(0, new ReplayMesh.Texture(1, new int[] {0x336699}));
    int dark = draw(raster, flat, Map.of(), .9);
    int bright = draw(raster, flat, Map.of(), .6);
    assertTrue((bright >> 16 & 255) > (dark >> 16 & 255));
    assertEquals(draw(raster, textured, textures, .9), draw(raster, textured, textures, .6));
  }

  @Test public void keepsLowFloorSceneryAndHidesWallsCoveringThePlayersLowerBody() {
    ReplayRaster raster = new ReplayRaster();
    raster.reset(10, 10, 100, 0, 0, 1000);
    float[][] subject = {
        raster.project(1280, 1280, 20), raster.project(1280, 1280, 45),
        raster.project(1280, 1280, 75), raster.project(1280, 1280, 105),
        raster.project(1280, 1280, 135)
    };
    int[] original = raster.rgb.clone();
    raster.scenery(wall(-1, -60), Map.of(), 10, 8, 0, 0, subject);
    org.junit.Assert.assertArrayEquals(original, raster.rgb);

    raster.scenery(wall(-1, -15), Map.of(), 10, 8, 0, 0, subject);
    assertTrue(java.util.stream.IntStream.range(0, original.length).anyMatch(i -> original[i] != raster.rgb[i]));
  }

  private static int draw(ReplayRaster raster, ReplayMesh mesh, Map<Integer, ReplayMesh.Texture> textures,
      double brightness) {
    raster.setBrightness(brightness);
    raster.reset(10, 10, 100, 0, 0, 1000);
    raster.scenery(mesh, textures, 10, 10, 0, 0, null);
    return center(raster);
  }

  private static int center(ReplayRaster raster) {
    return raster.rgb[ReplayRaster.HEIGHT / 2 * ReplayRaster.WIDTH + ReplayRaster.WIDTH / 2];
  }

  private static ReplayMesh wall(int material, int top) {
    boolean textured = material >= 0;
    ByteBuffer data = ByteBuffer.allocate(8 + 4 * 12 + 2 * (textured ? 40 : 28));
    data.putInt(4).putInt(2);
    for (int[] vertex : new int[][] {{-100, 0, 0}, {100, 0, 0}, {100, top, 0}, {-100, top, 0}})
      for (int coordinate : vertex) data.putFloat(coordinate);
    for (int[] face : new int[][] {{0, 1, 2}, {0, 2, 3}}) {
      for (int index : face) data.putInt(index);
      data.putInt(textured ? 64 : 0x6844).putInt(0).putInt(-1).putInt((material + 1) << 8);
      if (textured) for (int index : face) data.putInt(index);
    }
    return new ReplayMesh(data.flip());
  }
}
