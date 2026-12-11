package se.sandr.killcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.runelite.api.gameval.ObjectID;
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

  @Test public void capturedWallCannotCoverThePlayer() {
    ReplayArena.Prop wall = capturedProp(3221, 3216, 200, 0, 0);
    assertArrayEquals("The player should remain visible through a captured foreground wall",
        renderScene(List.of()), renderScene(List.of(wall)));
  }

  @Test public void hidesCapturedWallDecorationTogetherWithItsForegroundWall() {
    ReplayArena.Prop wall = capturedProp(3221, 3216, 200, 0, 0);
    ReplayArena.Prop decoration = capturedProp(3221, 3216, 201, 4, 148);
    assertArrayEquals("The wall decoration should not float after its wall is hidden",
        renderScene(List.of()), renderScene(List.of(wall, decoration)));
  }

  @Test public void retainsCapturedSceneryBehindThePlayer() {
    ReplayArena.Prop wall = capturedProp(3221, 3220, 200, 0, 0);
    ReplayArena.Prop decoration = capturedProp(3221, 3220, 201, 4, 148);
    assertTrue("A wall with its decoration behind the actor should remain visible",
        !Arrays.equals(renderScene(List.of()), renderScene(List.of(wall, decoration))));
  }

  @Test public void hidesWallDecorationsAcrossRecordedAndMapScenery() {
    ReplayArena.Prop wall = capturedProp(3221, 3216, 200, 0, 0);
    ReplayArena.Prop decoration = capturedProp(3221, 3216, 201, 4, 148);
    int[] baseline = renderScene(List.of());
    assertArrayEquals(baseline, renderScene(List.of(wall), List.of(decoration)));
    assertArrayEquals(baseline, renderScene(List.of(decoration), List.of(wall)));
  }

  @Test public void hidesAGauntletSymbolStoredAsASeparateGameObject() {
    ReplayArena.Prop wall = capturedProp(3221, 3216, ObjectID.PRIF_GAUNTLET_WALL_01_HM, 0, 0);
    ReplayArena.Prop symbol = capturedProp(3221, 3216, ObjectID.PRIF_GAUNTLET_WALL_ARCH_RED_LIT_HM, 10, 148);
    int[] baseline = renderScene(List.of());
    assertArrayEquals(baseline, renderScene(List.of(wall, symbol)));
    assertArrayEquals(baseline, renderScene(List.of(symbol), List.of(wall)));
  }

  private static ReplayArena.Prop capturedProp(int x, int y, int id, int type, int offsetX) {
    var key = new ReplayArena.PropKey(x, y, id, type);
    return new ReplayArena.Prop(key, id, x * 128 + 64 + offsetX, y * 128 + 64, 0, 0, -1, 0);
  }

  private static int[] renderScene(List<ReplayArena.Prop> props) {
    return renderScene(props, List.of());
  }

  private static int[] renderScene(List<ReplayArena.Prop> props, List<ReplayArena.Prop> cached) {
    ReplayClip clip = new ReplayClip();
    var sample = ReplayFixture.sample(0, 243);
    sample.state.npc = null;
    sample.state.camera = new int[] {0, 0, 1000};
    clip.looks.add(sample.look);
    clip.origin = new ReplayClip.Location(0, 0, 3221, 3218, null);
    clip.frames.add(new ReplayClip.Frame(0, 0, sample.state));
    clip.arena.observe(0, new ReplayArena.Snapshot(List.of(), List.of(), List.of(), props));
    ReplayScene scene = new ReplayScene(clip);
    ReplayLand.Terrain map = new ReplayLand.Terrain();
    int tiles = ReplayGround.SIDE * ReplayGround.SIDE;
    map.heights = new int[ReplayGround.GRID * ReplayGround.GRID];
    map.lowerHeights = map.heights;
    map.paintsBelow = new boolean[tiles];
    map.floor = new int[tiles];
    Arrays.fill(map.floor, -1);
    map.top = map.texture = map.floor;
    map.shape = new int[tiles];
    int startX = clip.origin.x - ReplayGround.RADIUS, startY = clip.origin.y - ReplayGround.RADIUS;
    for (ReplayArena.Prop prop : cached) {
      ReplayLand.Scenery scenery = new ReplayLand.Scenery();
      scenery.id = prop.key.id;
      scenery.type = prop.key.type;
      scenery.x = prop.key.x - startX;
      scenery.y = prop.key.y - startY;
      scenery.centerX = prop.x / 128.0;
      scenery.centerY = prop.y / 128.0;
      scenery.mesh = 5000 + map.props.size();
      map.props.add(new ReplayLand.TerrainProp(scenery, startX, startY));
      scene.meshes.put(scenery.mesh, wall(-1, scenery.type == 4 ? -40 : -220));
    }
    scene.ground[0] = new ReplayGround(map, clip.origin);
    for (CacheRequest.Prop asset : scene.assets().props) {
      scene.meshes.put(asset.mesh, wall(-1, asset.type == 4 ? -40 : -220));
    }
    ReplayRaster raster = new ReplayRaster();
    scene.render(raster, 0, 0, new ReplayPlayback(clip, 0));
    return raster.rgb;
  }

  @Test public void blendsTranslucentCacheFacesAndKeepsOpaqueModelsInFront() {
    ReplayRaster raster = new ReplayRaster();
    ReplayMesh translucent = wall(0, -200, 128);
    ReplayMesh opaque = wall(1, -200);
    var textures = Map.of(0, new ReplayMesh.Texture(1, new int[] {0xff0000}),
        1, new ReplayMesh.Texture(1, new int[] {0x0080ff}));
    raster.reset(10, 10, 100, 0, 0, 1000);
    int background = center(raster);
    raster.mesh(translucent, null, 0, textures, 10, 10, 0, 0, 0);
    assertEquals(background, center(raster));
    raster.drawTranslucentFaces();
    assertEquals(0x911515, center(raster));

    raster.reset(10, 10, 100, 0, 0, 1000);
    raster.mesh(translucent, null, 0, textures, 10, 10, 0, 0, 0);
    raster.mesh(opaque, null, 0, textures, 10, 9, 0, 0, 0);
    int foreground = center(raster);
    assertNotEquals(background, foreground);
    raster.drawTranslucentFaces();
    assertEquals(foreground, center(raster));
  }

  @Test public void keepsTheVisiblePartOfAFaceThatCrossesTheNearPlane() {
    ByteBuffer data = ByteBuffer.allocate(8 + 3 * 12 + 28);
    data.putInt(3).putInt(1);
    for (int[] vertex : new int[][] {{-7, 0, -80}, {-12, -9, 0}, {12, 9, 0}})
      for (int coordinate : vertex) data.putFloat(coordinate);
    data.putInt(0).putInt(1).putInt(2).putInt(0x6844).putInt(0).putInt(-1).putInt(0);
    ReplayRaster raster = new ReplayRaster();
    raster.reset(10, 10, 0, 0, 0, 100);
    int background = center(raster);
    raster.mesh(new ReplayMesh(data.flip()), null, 0, Map.of(), 10, 10, 0, 0, 0);
    assertTrue(java.util.Arrays.stream(raster.rgb).anyMatch(pixel -> pixel != background));
  }

  @Test public void invisibleFacesDoNotHideALaterTranslucentEffect() {
    checkCrowdedEffect(false);
  }

  @Test public void visibleFaceOverflowKeepsLateEffectsAndRespectsOpaqueDepth() {
    checkCrowdedEffect(true);
  }

  private static void checkCrowdedEffect(boolean visible) {
    int faces = 16_385;
    ByteBuffer data = ByteBuffer.allocate(8 + 3 * 12 + faces * 28);
    data.putInt(3).putInt(faces);
    // A tiny triangle away from the effect makes the visible overflow case inexpensive to rasterize.
    for (int[] vertex : new int[][] {{-180, -100, 0}, {-175, -100, 0}, {-180, -105, 0}})
      for (int coordinate : vertex) data.putFloat(coordinate);
    for (int i = 0; i < faces; i++)
      data.putInt(0).putInt(visible ? 1 : 0).putInt(visible ? 2 : 0)
          .putInt(0x6844).putInt(0).putInt(-1).putInt(128);
    ReplayMesh particles = new ReplayMesh(data.flip());
    ReplayMesh effect = wall(0, -200, 128);
    ReplayMesh wall = wall(1, -200);
    var textures = Map.of(0, new ReplayMesh.Texture(1, new int[] {0xff0000}),
        1, new ReplayMesh.Texture(1, new int[] {0x0080ff}));
    ReplayRaster raster = new ReplayRaster();
    for (boolean blocked : new boolean[] {false, true}) {
      raster.reset(10, 10, 100, 0, 0, 1000);
      int passes = 0;
      do {
        assertTrue(++passes <= 2);
        raster.mesh(particles, null, 0, textures, 10, 10, 0, 0, 0);
        raster.mesh(effect, null, 0, textures, 10, 10, 0, 0, 0);
        if (blocked) raster.mesh(wall, null, 0, textures, 10, 9, 0, 0, 0);
      } while (raster.repeatForTransparency());
      raster.drawTranslucentFaces();
      assertEquals(visible ? 2 : 1, passes);
      assertEquals(blocked ? 0x0080ff : 0x911515, center(raster));
    }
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
    return wall(material, top, 0);
  }

  private static ReplayMesh wall(int material, int top, int transparency) {
    boolean textured = material >= 0;
    ByteBuffer data = ByteBuffer.allocate(8 + 4 * 12 + 2 * (textured ? 40 : 28));
    data.putInt(4).putInt(2);
    for (int[] vertex : new int[][] {{-100, 0, 0}, {100, 0, 0}, {100, top, 0}, {-100, top, 0}})
      for (int coordinate : vertex) data.putFloat(coordinate);
    for (int[] face : new int[][] {{0, 1, 2}, {0, 2, 3}}) {
      for (int index : face) data.putInt(index);
      data.putInt(textured ? 64 : 0x6844).putInt(0).putInt(-1)
          .putInt((material + 1) << 8 | transparency);
      if (textured) for (int index : face) data.putInt(index);
    }
    return new ReplayMesh(data.flip());
  }
}
