package se.sandr.killcam;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.BufferUnderflowException;
import org.junit.Test;
import static org.junit.Assert.*;
import se.sandr.killcam.cache.region.Region;
import se.sandr.killcam.cache.region.Location;
import se.sandr.killcam.cache.region.Position;

public class RegionDecodeTest {
  private static byte[] terrain() throws Exception {
    var bytes = new ByteArrayOutputStream();
    var out = new DataOutputStream(bytes);
    for (int z = 0; z < Region.Z; z++) {
      for (int x = 0; x < Region.X; x++) {
        for (int y = 0; y < Region.Y; y++) {
          if (x == 0 && y == 0 && z == 0) {
            out.writeShort(7); out.writeShort(19);
            out.writeShort(49); out.writeShort(0xffff);
            out.writeShort(50); out.writeShort(81);
            out.writeShort(82); out.writeShort(0xffff);
            out.writeShort(1); out.writeByte(9);
          } else if (x == 0 && y == 0 && z == 1) {
            out.writeShort(1); out.writeByte(1);
          } else out.writeShort(0);
        }
      }
    }
    return bytes.toByteArray();
  }

  private static void smart(DataOutputStream out, int value) throws Exception {
    if (value < 128) out.writeByte(value);
    else out.writeShort(value + 32768);
  }

  @Test public void decodesLastTileAttributeAndRelativeHeightAcrossPlanes() throws Exception {
    var region = Region.read(50 << 8 | 51, terrain(), null);
    assertEquals(-72, region.getTileHeight(0,0,0));
    assertEquals(0x7fff, region.getOverlayId(0,0,0));
    assertEquals(11, region.getOverlayPath(0,0,0));
    assertEquals(3, region.getOverlayRotation(0,0,0));
    assertEquals(32, region.getTileSetting(0,0,0));
    assertEquals((0xffff - 81) & 0x7fff, region.getUnderlayId(0,0,0));
    assertEquals(-72, region.getTileHeight(1,0,0)); // explicit 1 means zero-height delta
    assertEquals(-312, region.getTileHeight(2,0,0)); // implicit upper plane is 30 * 8 below
    assertEquals(0, region.getOverlayId(1,0,0));
    assertTrue(region.getLocations().isEmpty());
  }

  @Test public void decodesWideIdDeltasAndRepeatedCoordinatesInSourceOrder() throws Exception {
    var bytes = new ByteArrayOutputStream();
    var out = new DataOutputStream(bytes);
    smart(out,32767); smart(out,20); // extends the first ID delta
    smart(out,16384); out.writeByte(22 << 2 | 3);
    smart(out,1); out.writeByte(1 << 2);
    smart(out,0); // next object ID
    smart(out,1); smart(out,67); out.writeByte(10 << 2 | 2);
    smart(out,0); smart(out,0);
    var region = Region.read(50 << 8 | 51, terrain(), bytes.toByteArray());
    assertEquals(java.util.List.of(
        new Location(32786,22,3,new Position(3263,3327,3)),
        new Location(32786,1,0,new Position(3263,3327,3)),
        new Location(32787,10,2,new Position(3201,3266,0))), region.getLocations());
  }

  @Test public void malformedArchivesCannotPublishAPartiallyLoadedRegion() throws Exception {
    try {
      Region.read(0, new byte[]{0}, null);
      fail("truncated terrain must fail");
    } catch (BufferUnderflowException expected) { }
    try {
      Region.read(0, terrain(), new byte[]{1});
      fail("truncated locations must fail");
    } catch (IndexOutOfBoundsException expected) { }
  }
}
