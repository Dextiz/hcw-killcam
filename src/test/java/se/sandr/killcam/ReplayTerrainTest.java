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
    assertEquals(64, ground.height(center, center, true), 0);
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
    for (int plane = 0; plane < Region.Z; plane++) {
      for (int tile = 0; tile < Region.X * Region.Y; tile++) {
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
    assertTrue(land.prepare());
    return land;
  }

  @Test public void decodesTerrainWithOnlyTheStandardPluginClasspath() {
    ByteBuffer archive = ByteBuffer.allocate(2 * Region.Z * Region.X * Region.Y + 9);
    archive.putShort((short) 7).putShort((short) 19); // Overlay ID, path and rotation.
    archive.putShort((short) 84); // Underlay ID 3.
    archive.putShort((short) 52); // Tile settings 3.
    archive.putShort((short) 1).put((byte) 9); // Explicit height.

    Region terrain = new Region(50, 50);
    terrain.loadTerrain(new MapLoader().load(50, 50, archive.array()));

    assertEquals(-72, terrain.getTileHeight(0, 0, 0));
    assertEquals(19, terrain.getOverlayId(0, 0, 0));
    assertEquals(1, terrain.getOverlayPath(0, 0, 0));
    assertEquals(1, terrain.getOverlayRotation(0, 0, 0));
    assertEquals(3, terrain.getUnderlayId(0, 0, 0));
    assertEquals(3, terrain.getTileSetting(0, 0, 0));
  }
}
