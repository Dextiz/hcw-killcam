package se.sandr.killcam;

import static org.junit.Assert.assertEquals;

import java.nio.ByteBuffer;
import org.junit.Test;
import se.sandr.killcam.cache.definitions.loaders.MapLoader;
import se.sandr.killcam.cache.region.Region;

public class ReplayTerrainTest {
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
