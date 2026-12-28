package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import org.junit.Test;
import se.sandr.killcam.cache.definitions.loaders.ItemLoader;
import se.sandr.killcam.cache.definitions.loaders.NpcLoader;
import se.sandr.killcam.cache.definitions.loaders.ObjectLoader;

public class CacheAlignmentTest {
  private static byte[] record(int firstOp, int... fields) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int op = firstOp;
    for (int length : new int[] {2, 13, 15}) {
      out.write(op++);
      out.writeBytes(new byte[length]);
      out.write('x');
      out.write(0);
    }
    out.write(249);
    out.write(3);
    out.writeBytes(new byte[] {1, 0, 0, 1, 'a', 0});
    out.writeBytes(new byte[] {2, 0, 0, 2, 0, 1, 2, 3, 4, 5, 6, 7});
    out.writeBytes(new byte[] {0, 0, 0, 3, 0, 1, 2, 3});
    for (int value : fields) out.write(value);
    out.write(0);
    return out.toByteArray();
  }

  @Test public void npcSparseIconsAndTransformsPreserveMovementAndLighting() {
    var npc = new NpcLoader().load(1, record(251,
        102, 5, 0, 1, 4, 128, 0, 0, 3, 128, 2,
        106, 0, 1, 0, 2, 0, 0, 3,
        118, 0, 1, 0, 2, 0, 3, 1, 0, 4, 0, 5,
        17, 1, 2, 0, 0, 0, 0, 0, 0,
        115, 2, 3, 0, 0, 0, 0, 0, 0,
        100, 254));
    assertEquals(258, npc.getWalkingAnimation());
    assertEquals(515, npc.getRunAnimation());
    assertEquals(-2, npc.ambient);

    NpcLoader old = new NpcLoader();
    old.configureForRevision(0);
    assertEquals(42, old.load(1, record(251, 102, 0, 1, 13, 0, 42)).getStandingAnimation());
  }

  @Test public void itemSubmenusAndListsPreserveWideModelsAndStackVariants() {
    var item = new ItemLoader().load(record(200,
        43, 1, 1, 'a', 0, 2, 'b', 0, 0,
        161, 0, 2, 0, 7, 0, 8,
        45, 0, 1, 0, 1, 255,
        109, 0, 23, 1, 0));
    assertEquals(65537, item.maleModel0);
    assertEquals(255, item.maleOffset);
    assertEquals(23, item.countObj[9]);
    assertEquals(256, item.countCo[9]);
  }

  @Test public void objectTransformsAndSoundListsPreserveGeometry() {
    var obj = new ObjectLoader().load(1, record(100,
        77, 0, 1, 0, 2, 0, 0, 3,
        92, 0, 1, 0, 2, 0, 3, 0, 0, 4,
        97, 0, 1, 0, 2, 0, 0, 0, 3,
        98, 0, 1, 0, 2, 0, 0, 3, 1, 0, 0, 4, 0, 0, 5,
        78, 0, 1, 2, 3,
        79, 0, 1, 0, 2, 3, 4, 2, 0, 5, 0, 6,
        6, 1, 0, 1, 0, 2, 10,
        68, 0, 9, 40, 2, 128, 0, 127, 255, 255, 255, 0, 1, 82, 0, 12, 41, 1, 0, 2, 255, 254,
        70, 255, 254));
    assertArrayEquals(new int[] {65538}, obj.getObjectModels());
    assertArrayEquals(new int[] {10}, obj.getObjectTypes());
    assertEquals(-2, obj.getOffsetX());
    assertEquals(9, obj.getMapSceneId());
    assertEquals(12, obj.getMapIconId());
    assertArrayEquals(new short[] {Short.MIN_VALUE, -1}, obj.getRecolorToFind());
    assertArrayEquals(new short[] {Short.MAX_VALUE, 1}, obj.getRecolorToReplace());
    assertArrayEquals(new short[] {2}, obj.getRetextureToFind());
    assertArrayEquals(new short[] {-2}, obj.getTextureToReplace());
  }
}
