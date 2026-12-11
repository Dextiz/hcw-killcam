package se.sandr.killcam;

import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReplayMeshCacheTest {
  @Test public void sharesEqualFacesWithoutSharingAnimationOrColorChanges() {
    ReplayMesh.FaceCache cache = new ReplayMesh.FaceCache();
    ReplayMesh first = mesh(cache, 0, 40);
    ReplayMesh moved = mesh(cache, 7, 40);
    ReplayMesh recolored = mesh(cache, 7, 50);
    assertEquals(0, first.sharedFaceBytes());
    assertTrue(moved.sharedFaceBytes() > 0);
    assertEquals(7, moved.vertices[0], 0);
    assertEquals(0, first.vertices[0], 0);
    assertTrue(first.compatible(moved));
    assertEquals(0, recolored.sharedFaceBytes());
    assertTrue(first.compatible(recolored));
    int[] original = new int[3], changed = new int[3];
    first.colors(0, original);
    recolored.colors(0, changed);
    assertNotEquals(original[0], changed[0]);
  }

  @Test public void reusesTheFrameDuringPlaybackAndReleasesItWhenDone() {
    ReplayRaster raster = new ReplayRaster();
    ByteBuffer original = raster.frame();
    original.putInt(123);
    assertSame(original, raster.frame());
    assertEquals(0, original.position());
    raster.release();
    assertNotSame(original, raster.frame());
  }

  private static ReplayMesh mesh(ReplayMesh.FaceCache cache, int x, int color) {
    ByteBuffer buffer = ByteBuffer.allocate(8 + 3 * 12 + 28);
    buffer.putInt(3).putInt(1);
    buffer.putFloat(x).putFloat(0).putFloat(0);
    buffer.putFloat(100).putFloat(0).putFloat(0);
    buffer.putFloat(0).putFloat(100).putFloat(0);
    buffer.putInt(0).putInt(1).putInt(2).putInt(color).putInt(color).putInt(color).putInt(0);
    return new ReplayMesh(buffer.flip(), cache);
  }
}
