package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import org.junit.Test;
import se.sandr.killcam.cache.definitions.MapDefinition;
import se.sandr.killcam.cache.definitions.loaders.MapLoader;
import se.sandr.killcam.cache.region.Region;

public class ReplayTerrainTest {
  @Test public void usesRecordedInstanceTilesBeyondTheOldTerrainRadius() {
    ReplayClip clip = ReplayFixture.clip(243);
    int x = (clip.origin.x & ~7) | 6;
    int y = clip.origin.y;
    int[] chunks = new int[25];
    Arrays.fill(chunks, -1);
    chunks[4 * 5 + 2] = (400 << 14) | (400 << 3);
    clip.origin = new ReplayClip.Location(0, 0, x, y, chunks);

    CacheRequest.TerrainMap map = new ReplayScene(clip).assets().maps[0];
    int[] outerTile = {3207, 3200 + (y & 7), 0, 0};
    assertTrue("The recorded tile 17 squares east should be rendered",
        Arrays.stream(map.tiles).anyMatch(tile -> Arrays.equals(outerTile, tile)));
    assertEquals(20, ReplayGround.RADIUS);
  }

  @Test public void pausesBetweenRegionsAndRowsWithoutRepeatingScenery() throws IOException {
    ReplayLand reference = bridgeLand(true, false, true, true);
    ReplayLand sliced = new ReplayLand(new SceneModels(reference.bank.client), reference.request, null, 0);
    int slices = 0;
    while (sliced.prepare(Long.MIN_VALUE) == ReplayLand.Progress.YIELD) {
      assertTrue("A slice must make progress", ++slices < 100);
    }
    assertTrue("The entire map must not be built in a single call", slices >= ReplayGround.GRID);
    assertTrue(Arrays.deepEquals(reference.heights, sliced.heights));
    assertTrue(Arrays.deepEquals(reference.floor, sliced.floor));
    assertEquals(reference.scenery.size(), sliced.scenery.size());
    assertEquals(ReplayLand.Progress.READY, sliced.prepare(Long.MAX_VALUE));
  }

  @Test public void rendersTheFloorBelowAnUnpaintedBridgeLayer() throws Exception {
    ReplayGround ground = bridgeFloor(true, false);
    ReplayRaster raster = new ReplayRaster();
    float center = ReplayGround.RADIUS + .5f;
    raster.reset(center, center, 175, 250, 300, 1800);
    int background = raster.rgb[0];
    raster.ground(ground, Map.of());
    assertTrue("The floor below the transparent bridge should be visible in the replay",
        Arrays.stream(raster.rgb).anyMatch(pixel -> pixel != background));
    assertEquals(64, ground.triangles.get(0).points[0][2], 0);
    assertEquals(120, ground.height(center, center), 0);
    assertEquals(64, ground.surfaceHeight(center, center, false), 0);
  }

  @Test public void rendersTheAvailableFloorWhenAnAdjacentMapGroupIsAbsent() throws Exception {
    ReplayLand land = bridgeLand(true, false, false, true);
    ReplayGround ground = new ReplayGround(land.terrain(),
        new ReplayClip.Location(0, 0, land.request.x, land.request.y, null));
    assertTrue("The available map group should still render", !ground.triangles.isEmpty());
    int center = ReplayGround.RADIUS * ReplayGround.SIDE + ReplayGround.RADIUS;
    assertTrue(ground.map.floor[center] >= 0);
    assertEquals(-1, ground.map.floor[ReplayGround.RADIUS]);
  }

  @Test public void leavesATransparentBridgeWithNoFloorBelowEmpty() throws Exception {
    assertTrue(bridgeFloor(false, false).triangles.isEmpty());
  }

  @Test public void keepsAVisibleUpperFloorOnABridge() throws Exception {
    ReplayGround ground = bridgeFloor(true, true);
    int center = ReplayGround.RADIUS * ReplayGround.SIDE + ReplayGround.RADIUS;
    assertEquals(0x224466, ground.map.top[center]);
    assertEquals(-1, ground.map.floor[center]);
  }

  @Test public void collectsFloorModelsOnTheLowerPlaneUnderTransparentBridges() throws Exception {
    ReplayLand transparent = bridgeLand(true, false, true);
    assertEquals(1, transparent.scenery.size());
    ReplayLand.Scenery floor = transparent.scenery.get(0);
    assertTrue(floor.below);
    floor.mesh = 100000;
    assertTrue(transparent.terrain().props.get(0).below);
    assertTrue(bridgeLand(true, true, true).scenery.isEmpty());
  }

  private static ReplayGround bridgeFloor(boolean lowerFloor, boolean opaqueUpper) throws IOException {
    ReplayLand land = bridgeLand(lowerFloor, opaqueUpper, false);
    return new ReplayGround(land.terrain(), new ReplayClip.Location(0, 0, land.request.x, land.request.y, null));
  }

  private static ReplayLand bridgeLand(boolean lowerFloor, boolean opaqueUpper, boolean floorModel) throws IOException {
    return bridgeLand(lowerFloor, opaqueUpper, floorModel, false);
  }

  private static ReplayLand bridgeLand(boolean lowerFloor, boolean opaqueUpper, boolean floorModel,
      boolean missingWest) throws IOException {
    ByteArrayOutputStream archive = new ByteArrayOutputStream();
    DataOutputStream bytes = new DataOutputStream(archive);
    for (int plane = 0; plane < MapDefinition.Z; plane++) {
      for (int tile = 0; tile < MapDefinition.X * MapDefinition.Y; tile++) {
        if (plane == 0 && lowerFloor) bytes.writeShort(82);
        if (plane == 1) {
          bytes.writeShort(2);
          bytes.writeShort(1);
          bytes.writeShort(55);
        }
        bytes.writeShort(1);
        bytes.writeByte(plane == 0 ? 8 : plane == 1 ? 7 : 0);
      }
    }
    byte[] map = archive.toByteArray();
    byte[] overlay = opaqueUpper
        ? new byte[] {1, 0x22, 0x44, 0x66, 0}
        : new byte[] {5, 1, (byte) 255, 0, (byte) 255, 7, 0x60, 0x60, 0x58, 0};
    byte[] locations = floorModel ? ByteBuffer.allocate(6).put((byte) 1)
        .putShort((short) (32768 + (32 << 6) + 32 + 1)).put((byte) (10 << 2)).putShort((short) 0).array()
        : new byte[] {0};
    IndexDataBase maps = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) -> {
          boolean missing = missingWest && ((int) args[0] >> 8) == 49;
          if (method.getName().equals("getFileIds")) {
            if (missing) return null;
            return missingWest ? new int[] {0} : new int[] {0, 1};
          }
          if (missing || (missingWest && (int) args[1] == 1)) return null;
          return (int) args[1] == 0 ? map : locations;
        });
    IndexDataBase configs = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) -> {
          switch ((int) args[0]) {
            case 1: return new byte[] {1, 0x76, 0x76, 0x76, 0};
            case 4: return overlay;
            case 6: return new byte[] {0};
            default: throw new AssertionError("Unexpected floor definition group: " + args[0]);
          }
        });
    Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[] {Client.class},
        (proxy, method, args) -> "getIndex".equals(method.getName()) ? maps : configs);
    ReplayClip.Location center = new ReplayClip.Location(0, 0, missingWest ? 3202 : 3232, 3232, null);
    CacheRequest.TerrainMap request = new CacheRequest.TerrainMap();
    request.x = center.x;
    request.y = center.y;
    request.tiles = new int[ReplayGround.GRID * ReplayGround.GRID][];
    for (int x = 0; x < ReplayGround.GRID; x++) {
      for (int y = 0; y < ReplayGround.GRID; y++) {
        request.tiles[x * ReplayGround.GRID + y] = new int[] {center.x - ReplayGround.RADIUS + x,
            center.y - ReplayGround.RADIUS + y, center.plane, 0};
      }
    }
    ReplayLand land = new ReplayLand(new SceneModels(client), request, null, 0);
    assertEquals(ReplayLand.Progress.READY, land.prepare(Long.MAX_VALUE));
    return land;
  }

  private static ReplayLand.Terrain surface() {
    ReplayLand.Terrain terrain = new ReplayLand.Terrain();
    int count = ReplayGround.SIDE * ReplayGround.SIDE;
    terrain.heights = new int[ReplayGround.GRID * ReplayGround.GRID];
    terrain.bridgeHeights = terrain.heights;
    terrain.bridges = new boolean[count];
    terrain.paintsBelow = new boolean[count];
    terrain.floor = new int[count];
    terrain.top = new int[count];
    terrain.shape = new int[count];
    terrain.texture = new int[count];
    Arrays.fill(terrain.floor, -1);
    Arrays.fill(terrain.top, -1);
    Arrays.fill(terrain.texture, -1);
    return terrain;
  }

  @Test public void pathEndNarrowsToTwoQuarterPointsFacingTheRoad() {
    ReplayLand.Terrain terrain = surface();
    terrain.floor[0] = 0x35720a;
    terrain.top[0] = 0x826016;
    terrain.texture[0] = 12;
    terrain.shape[0] = 46; // Taper at the south end of a path.
    ReplayGround ground = new ReplayGround(terrain, new ReplayClip.Location(0, 0, 50, 50, null));
    int vertices = 0;
    for (ReplayGround.Triangle face : ground.triangles) {
      if (face.texture < 0) continue;
      for (float[] p : face.points) {
        if (p[0] == 0 && p[1] == 128) vertices |= 1;
        if (p[0] == 128 && p[1] == 128) vertices |= 2;
        if (p[0] == 32 && p[1] == 96) vertices |= 4;
        if (p[0] == 96 && p[1] == 96) vertices |= 8;
      }
    }
    assertEquals(15, vertices);
  }

  @Test public void pathsAndGrassFillEveryRotationOfEachTile() {
    ReplayLand.Terrain terrain = surface();
    for (int shape = 0; shape < 48; shape++) {
      terrain.floor[shape] = 0x35720a;
      terrain.top[shape] = 0x826016;
      terrain.texture[shape] = 12;
      terrain.shape[shape] = shape;
    }
    ReplayGround ground = new ReplayGround(terrain, new ReplayClip.Location(0, 0, 50, 50, null));
    float[] painted = new float[48], area = new float[48];
    for (ReplayGround.Triangle face : ground.triangles) {
      float[] a = face.points[0], b = face.points[1], c = face.points[2];
      int x = (int) ((a[0] + b[0] + c[0]) / 384);
      int y = (int) ((a[1] + b[1] + c[1]) / 384);
      int tile = x * ReplayGround.SIDE + y;
      float cross = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1]);
      assertTrue(cross > 0);
      area[tile] += cross / 32768;
      if (face.texture >= 0) painted[tile] += cross / 32768;
    }
    int[] coverage = {32, 16, 8, 8, 24, 24, 16, 4, 28, 11, 21, 6};
    for (int shape = 0; shape < 48; shape++) {
      assertEquals("tile " + shape, 1, area[shape], 0);
      assertEquals("shape " + shape, coverage[shape / 4] / 32f, painted[shape], 0);
    }
  }

  @Test public void flatGroundUsesTheSameSevenBitLightAsTheGamePalette() {
    ReplayLand.Terrain terrain = surface();
    terrain.floor[0] = 0x808080;
    terrain.top[1] = 0x808080;
    ReplayGround ground = new ReplayGround(terrain, new ReplayClip.Location(0, 0, 50, 50, null));
    assertEquals(4, ground.triangles.size());
    for (ReplayGround.Triangle face : ground.triangles) {
      // Flat light 84 reduces neutral L=64 to 42 before the viewer brightness pass.
      for (int color : face.color) assertEquals(0x584e4e, color);
    }
  }

  @Test public void adjoiningGroundUsesTheSameColourAndHeightOnTheSharedEdge() {
    ReplayLand.Terrain terrain = surface();
    // A distant colour enters the averaging window between these two otherwise identical tiles.
    terrain.floor[0] = terrain.floor[ReplayGround.SIDE] = 0x35720a;
    terrain.floor[6 * ReplayGround.SIDE] = 0x825342;
    terrain.heights[0] = terrain.heights[ReplayGround.GRID + 1] = 64;
    ReplayGround ground = new ReplayGround(terrain, new ReplayClip.Location(0, 0, 50, 50, null));
    assertEquals(ground.triangles.get(0).color[1], ground.triangles.get(2).color[0]);
    assertEquals(ground.triangles.get(1).color[1], ground.triangles.get(2).color[2]);
    assertEquals(0, ground.height(.5f, .5f), .001f);
  }

  @Test public void decodesTerrainWithOnlyTheStandardPluginClasspath() {
    ByteBuffer archive = ByteBuffer.allocate(2 * MapDefinition.Z * MapDefinition.X * MapDefinition.Y + 9);
    archive.putShort((short) 7).putShort((short) 19); // Overlay ID, path and rotation.
    archive.putShort((short) 84); // Underlay ID 3.
    archive.putShort((short) 52); // Tile settings 3.
    archive.putShort((short) 1).put((byte) 9); // Explicit height.

    Region terrain = new Region(50, 50);
    terrain.loadTerrain(new MapLoader().load(archive.array()));

    assertEquals(-72, terrain.getTileHeight(0, 0, 0));
    assertEquals(19, terrain.getOverlayId(0, 0, 0));
    assertEquals(1, terrain.getOverlayPath(0, 0, 0));
    assertEquals(1, terrain.getOverlayRotation(0, 0, 0));
    assertEquals(3, terrain.getUnderlayId(0, 0, 0));
    assertEquals(3, terrain.getTileSetting(0, 0, 0));
  }
}
