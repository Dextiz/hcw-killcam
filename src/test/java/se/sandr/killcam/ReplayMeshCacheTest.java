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

  @Test public void reusesTheCanonicalFrameBuffersAcrossPlayback() {
    ReplayRaster raster = new ReplayRaster(null, true);
    ByteBuffer header = raster.header;
    int[] original = raster.rgb;
    raster.sizeFor(new int[0]);
    raster.reset(0,0,0,0,0,1000);
    raster.header.clear().putInt(123);
    raster.sizeFor(PovFixedTest.eye());
    raster.reset(0,0,0,0,0,1000);
    assertSame(original, raster.rgb);
    assertSame(header, raster.header);
    assertEquals(123, raster.header.getInt(0));
    raster.release();
  }

  @Test public void sharedActorPosesCountAsLoadedAndMissingModelsStillFail() throws Exception {
    ReplayScene scene = new ReplayScene(ReplayDemo.GAUNTLET.load(243));
    CacheRequest assets = scene.assets();
    for (int i = 0; i < scene.ground.length; i++) {
      ReplayLand.Terrain map = new ReplayLand.Terrain();
      int tiles = ReplayGround.SIDE * ReplayGround.SIDE;
      map.heights = map.bridgeHeights = new int[ReplayGround.GRID * ReplayGround.GRID];
      map.bridges = new boolean[tiles];
      map.paintsBelow = new boolean[tiles];
      map.floor = map.top = map.texture = new int[tiles];
      java.util.Arrays.fill(map.floor, -1);
      map.shape = new int[tiles];
      scene.ground[i] = new ReplayGround(map, scene.clip.location(i));
    }
    ReplayMesh model = mesh(new ReplayMesh.FaceCache(), 0, 40);
    for (CacheRequest.Pose pose : assets.poses) scene.meshes.put(pose.id, model);
    assertTrue(scene.cached());
    scene.meshes.remove(assets.poses[0].id);
    assertFalse(scene.cached());
  }

  @Test public void estimatedPosesDoNotRequestTheSameAnimationTickTwice() throws Exception {
    ReplayScene scene = new ReplayScene(ReplayDemo.OBOR.load(243));
    java.util.Set<java.util.List<Integer>> unique = new java.util.HashSet<>();
    for (CacheRequest.Pose p : scene.assets().poses) {
      if (p.observed || p.id >= ReplayScene.CROWD_MESH_START) continue;
      assertTrue("Duplicate tick for mesh " + p.id, unique.add(java.util.List.of(
          p.look, p.npc, p.seq, p.frame, p.elapsed / 20, p.confirmed, (p.elapsed - p.confirmed) / 20,
          p.gait, p.gait_elapsed / 20, p.hold ? 1 : 0)));
    }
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
