package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import static se.sandr.killcam.ReplayGround.GRID;
import static se.sandr.killcam.ReplayGround.RADIUS;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import org.junit.Test;
import se.sandr.killcam.cache.definitions.MapDefinition;

public class ReplayBridgeSurfaceTest {
  private static final float CENTER = RADIUS + .5f;

  @Test public void transparentBridgeKeepsRaisedWalkingHeightButPaintsTheLowerFloor() {
    ReplayGround ground = isolatedBridge(false);
    assertTile(ground, 0, 0, 64);
    assertEquals(64, ground.surfaceHeight(CENTER, CENTER, false), 0);
    assertEquals(120, ground.height(CENTER, CENTER), 0);
  }

  @Test public void transparentBridgeDoesNotPullUpSurroundingFloorVertices() {
    ReplayGround ground = isolatedBridge(false);
    assertNeighbors(ground);
  }

  @Test public void opaqueBridgeHasFourUpperCornersAndNoSlopedApron() {
    ReplayGround ground = isolatedBridge(true);
    assertTile(ground, 0, 0, 120);
    assertEquals(120, ground.height(CENTER, CENTER), 0);
    assertNeighbors(ground);
  }

  @Test public void wideSceneryKeepsItsOwnPlaneAcrossTheBridgeEdge() {
    ReplayGround ground = isolatedBridge(false);
    for (float x : new float[] {CENTER - .75f, CENTER, CENTER + .75f}) {
      assertEquals(64, ground.surfaceHeight(x, CENTER, false), 0);
      assertEquals(64, ground.contourHeight(x, CENTER, false), 0);
      assertEquals(120, ground.surfaceHeight(x, CENTER, true), 0);
      assertEquals(120, ground.contourHeight(x, CENTER, true), 0);
    }
  }

  private static void assertNeighbors(ReplayGround ground) {
    for (int x = -1; x <= 1; x++) {
      for (int y = -1; y <= 1; y++) {
        if (x == 0 && y == 0) continue;
        assertTile(ground, x, y, 64);
        assertEquals(64, ground.height(CENTER + x, CENTER + y), 0);
      }
    }
  }

  // Classify by centroid: the same boundary XY must have distinct heights on the two planes.
  private static void assertTile(ReplayGround ground, int x, int y, int height) {
    int count = 0;
    for (var triangle : ground.triangles) {
      float[][] p = triangle.points;
      if ((int) ((p[0][0] + p[1][0] + p[2][0]) / 384) != RADIUS + x
          || (int) ((p[0][1] + p[1][1] + p[2][1]) / 384) != RADIUS + y) continue;
      for (float[] point : p) assertEquals("tile " + x + "," + y, height, point[2], 0);
      count++;
    }
    assertEquals(2, count);
  }

  private static ReplayGround isolatedBridge(boolean opaque) {
    ByteBuffer archive = ByteBuffer.allocate(MapDefinition.Z * MapDefinition.X * MapDefinition.Y * 8);
    for (int plane = 0; plane < MapDefinition.Z; plane++) {
      for (int tile = 0; tile < MapDefinition.X * MapDefinition.Y; tile++) {
        if (plane == 0) archive.putShort((short) 82); // painted base across the region
        if (plane == 1 && tile == 32 * MapDefinition.Y + 32) {
          archive.putShort((short) 51); // bridge flag only on the central tile
          if (opaque) archive.putShort((short) 82);
        }
        archive.putShort((short) 1).put((byte) (plane == 0 ? 8 : plane == 1 ? 7 : 0));
      }
    }
    byte[] terrain = Arrays.copyOf(archive.array(), archive.position());
    IndexDataBase maps = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) ->
            method.getName().equals("getFileIds") ? new int[] {0} : terrain);
    IndexDataBase configs = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) -> new byte[] {1, 0x76, 0x76, 0x76, 0});
    Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[] {Client.class},
        (proxy, method, args) -> method.getName().equals("getIndex") ? maps : configs);
    var request = new CacheRequest.TerrainMap();
    request.x = request.y = 3232;
    request.tiles = new int[GRID * GRID][];
    for (int x = 0; x < GRID; x++) {
      for (int y = 0; y < GRID; y++)
        request.tiles[x * GRID + y] = new int[] {request.x - RADIUS + x, request.y - RADIUS + y, 0, 0};
    }
    ReplayLand land = new ReplayLand(new SceneModels(client), request, null, 0);
    assertEquals(ReplayLand.Progress.READY, land.prepare(Long.MAX_VALUE));
    return new ReplayGround(land.terrain(), new ReplayClip.Location(0, 0, request.x, request.y, null));
  }
}
