package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import org.junit.Test;
import se.sandr.killcam.cache.region.Region;

public class ReplayLayerTest {
  private static final int C = ReplayGround.RADIUS;
  @Test public void showsTheSeaTwoLevelsBelowAnInstancedDeck() throws Exception {
    assertTrue("Water should be visible under the deck", coversView(2, chunks(2), 0));
  }

  @Test public void showsTheMiddleLevelWhenTheBaseIsEmpty() throws Exception {
    assertTrue("The middle level must also be loaded", coversView(2, chunks(2), 1));
  }

  @Test public void sceneryCannotSpendTheMainFloorBudgetBeforeTheFirstFrame() throws Exception {
    var upper = new ReplayLand(new SceneModels(client(0, false, false)), scene(0, null).assets().maps[0], null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertEquals(59 * 59, upper.cells);
    Viewer viewer = new Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      ReplayEngine.Assets assets = viewer.start(engine);
      assets.preparingTerrain(new ReplayLand[] {upper});
      int[] pixels = new int[512 * 512];
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      for (int i = 0; i < 25; i++) {
        while (!assets.sprite(50000 + i, 512, 512, 0, 0, 0, pixels)) yieldUntil(end);
      }
      while (assets.hasPendingAssets()) yieldUntil(end);
      assertTrue(assets.land(upper.terrain()));
      assets.terrainReady();
      assertTrue(assets.ready());
      assertTrue(viewer.rendered.get(5, TimeUnit.SECONDS));
    }
  }

  @Test public void aTextureCannotSpendTheLastSpaceNeededForTheSea() throws Exception {
    var upper = new ReplayLand(new SceneModels(client(0, false, false)),
        scene(1, chunks(1)).assets().maps[0], null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    var lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, lower.prepare(Long.MAX_VALUE));
    assertEquals(40 * 40, lower.cells);
    Viewer viewer = new Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      ReplayEngine.Assets assets = viewer.start(engine);
      assertTrue(assets.land(upper.terrain()));
      int[] pixels = new int[512 * 512];
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      for (int i = 0; i < 30; i++) {
        while (!assets.sprite(50000 + i, 512, 512, 0, 0, 0, pixels)) yieldUntil(end);
      }
      while (assets.hasPendingAssets()) yieldUntil(end);
      assertTrue(assets.reserveBackground(lower.cells, 0));
      assertTrue(assets.texture(1, 128, new int[128 * 128]));
      assertTrue(assets.reserveBackground(lower.cells, 0));
      assertTrue(assets.land(lower.terrain()));
      assertTrue(assets.ready());
      assertTrue(viewer.rendered.get(5, TimeUnit.SECONDS));
    }
  }

  @Test public void supportsAllThreeLowerFloorsOutsideInstances() throws Exception {
    assertTrue(coversView(3, null, 0));
  }

  @Test public void doesNotBorrowAnUnrelatedTemplateOrRoof() throws Exception {
    assertFalse(coversView(0, chunks(0), 1));
    assertEquals(0, scene(3, chunks(1)).assets().maps[0].lowerPlanes);
    int[] empty = new int[25];
    Arrays.fill(empty, -1);
    assertEquals(0, scene(1, empty).assets().maps[0].lowerPlanes);
  }

  @Test public void aRotatedOrStitchedChunkNoLongerHidesTheEntireFloor() throws Exception {
    int[] map = chunks(1);
    map[12] |= 2;
    assertTrue("Water under rotated chunk", coversView(1, map, 0));
    map[12] = chunks(1)[12] + (16 << 14);
    assertTrue("Water under stitched chunk", coversView(1, map, 0));
  }

  @Test public void oldMapsOnlyReconstructMatchingChunksAndLeaveHolesEmpty() throws Exception {
    int[] mixed = chunks(1);
    mixed[6] = -1;
    mixed[7] = chunks(2)[7];
    mixed[12] |= 6;
    mixed[17] = mixed[12];
    var map = scene(1, mixed).assets().maps[0];
    var upper = new ReplayLand(new SceneModels(client(0, false, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertEquals(1, map.lowerPlanes);
    var lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, lower.prepare(Long.MAX_VALUE));
    for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
      assertEquals(-1, lower.floor[C - 8 + x][C - 8 + y]);
      assertEquals(-1, lower.floor[C - 8 + x][C + y]);
      assertTrue(lower.floor[C + x][C + y] >= 0);
      assertTrue(lower.floor[C + 8 + x][C + y] >= 0);
    }
  }

  @Test public void aFullyPaintedOldRoomDoesNotImportAnotherRoomsFloorDecorations() throws Exception {
    int[] mixed = chunks(1);
    mixed[6] = -1;
    var map = scene(1, mixed).assets().maps[0];
    var upper = new ReplayLand(new SceneModels(paintedClient(3, true, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    var lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, lower.prepare(Long.MAX_VALUE));
    assertEquals(-1, lower.floor[C][C]);
    assertTrue(lower.scenery.isEmpty());
  }

  @Test public void staticRoomBelowTheFightKeepsItsOwnHeightObjectsAndShadows() throws Exception {
    ReplayScene scene = scene(1, chunks(1));
    CacheRequest.TerrainMap map = scene.assets().maps[0];
    map.minimap = true;
    var upper = new ReplayLand(new SceneModels(client(0, true, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    scene.addTerrain(upper.terrain());
    ReplayGround top = scene.ground[0];
    assertNotNull(top.map.minimap);
    var lower = upper.lower(0);
    int steps = 0;
    while (lower.prepare(Long.MIN_VALUE) == ReplayLand.Progress.YIELD)
      assertTrue("Lower plane made no progress", ++steps < 100);
    assertEquals(ReplayLand.Progress.READY, lower.prepare(Long.MAX_VALUE));
    assertEquals(1, lower.scenery.size());
    ReplayLand.Scenery wall = lower.scenery.get(0);
    wall.mesh = 100001;
    wall.shadow = 2;
    scene.addTerrain(lower.terrain());
    assertSame(top, scene.ground[0]);
    assertTrue(top.triangles.isEmpty());
    assertTrue(top.map.props.isEmpty());
    assertNull(top.below.map.minimap);
    assertFalse(top.below.triangles.isEmpty());
    assertEquals(384, top.height(C + .5f, C + .5f), 0);
    assertEquals(128, top.below.height(C + .5f, C + .5f), 0);
    ReplayLand.TerrainProp prop = top.below.map.props.get(0);
    assertTrue(prop.below);
    assertFalse(prop.bridge);
    assertEquals(2, prop.shadow, 0);
  }

  @Test public void missingOptionalDefinitionsLeaveThePlayableMapIntact() throws Exception {
    ReplayScene scene = scene(1, chunks(1));
    var request = scene.assets().maps[0];
    var upper = new ReplayLand(new SceneModels(client(0, false, true)), request, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    ReplayLand lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.WAIT, lower.prepare(Long.MAX_VALUE));
    assertEquals(ReplayLand.Progress.READY, lower.prepareTiles(Long.MAX_VALUE, false));
    assertEquals(ReplayLand.Progress.READY, lower.prepareScenery(Long.MAX_VALUE, false));
    scene.addTerrain(lower.terrain());
    assertNull("A background cannot replace a missing main map", scene.ground[0]);
    scene.addTerrain(upper.terrain());
    scene.addTerrain(lower.terrain());
    assertEquals(256, scene.ground[0].height(C + .5f, C + .5f), 0);
    assertTrue(scene.ground[0].below.triangles.isEmpty());
  }

  @Test public void aHoleInTheDeckRevealsTheSamePixelsAfterTurningAndZooming() throws Exception {
    ReplayScene scene = scene(1, chunks(1));
    var upper = new ReplayLand(new SceneModels(client(0, false, false)), scene.assets().maps[0], null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    ReplayLand lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, lower.prepare(Long.MAX_VALUE));
    ReplayLand.Terrain deck = upper.terrain();
    Arrays.fill(deck.floor, 0x996633);
    deck.floor[ReplayGround.RADIUS * ReplayGround.SIDE + ReplayGround.RADIUS] = -1;
    scene.addTerrain(deck);
    scene.addTerrain(lower.terrain());
    ReplayGround top = scene.ground[0];
    ReplayRaster raster = new ReplayRaster();
    for (int[] camera : new int[][] {{0, 330, 1900}, {635, 211, 790}, {1024, 385, 1450}}) {
      raster.reset(C + .5f, C + .5f, 330, camera[0], camera[1], camera[2]);
      raster.ground(top, Map.of());
      int[] deckOnly = raster.rgb.clone();
      raster.ground(top.below, Map.of());
      int[] actual = raster.rgb.clone();
      assertFalse(Arrays.equals(deckOnly, actual));
      raster.reset(C + .5f, C + .5f, 330, camera[0], camera[1], camera[2]);
      raster.ground(top, Map.of());
      top.below.map.background = false;
      raster.ground(top.below, Map.of());
      top.below.map.background = true;
      assertArrayEquals(raster.rgb, actual);
    }
  }

  private static int[] chunks(int plane) {
    int[] chunks = new int[25];
    for (int i = 0; i < chunks.length; i++)
      chunks[i] = plane << 24 | (202 + i / 5) << 14 | (714 + i % 5) << 3;
    return chunks;
  }

  private static ReplayScene scene(int plane, int[] chunks) {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, plane, 3232, 3232, chunks);
    return new ReplayScene(clip);
  }

  private static boolean coversView(int plane, int[] chunks, int painted) throws Exception {
    CacheRequest r = scene(plane, chunks).assets();
    r.poses = new CacheRequest.Pose[0];
    r.looks = new CacheRequest.Look[0];
    r.effects = new CacheRequest.Effect[0];
    r.hitsplats = new int[0];
    r.overhead_sprites = new int[0][];
    Client client = client(painted, false, false);
    Viewer viewer = new Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      AssetJob job = new AssetJob(client, viewer.start(engine), r);
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!job.getAsBoolean()) yieldUntil(end);
      return viewer.rendered.get(5, TimeUnit.SECONDS);
    }
  }

  private static void yieldUntil(long end) throws InterruptedException {
    assertTrue("Loading stalled", System.nanoTime() < end);
    Thread.sleep(2);
  }

  static final class Viewer implements ReplayEngine.Listener {
    final CompletableFuture<ReplayEngine.Assets> loading = new CompletableFuture<>();
    final CompletableFuture<CacheRequest> requested = new CompletableFuture<>();
    final CompletableFuture<Boolean> rendered = new CompletableFuture<>();

    ReplayEngine.Assets start(ReplayEngine engine) throws Exception {
      engine.setClientRevision(243);
      engine.playDemo(ReplayDemo.GAUNTLET, 243);
      ReplayEngine.Assets assets = loading.get(5, TimeUnit.SECONDS);
      ReplayFixture.loadPlayer(assets);
      return assets;
    }

    public KillCamConfig.ReplayStyle replayStyle() { return KillCamConfig.ReplayStyle.REPLAY_3D_ONLY; }
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip demo) {
      requested.complete(request);
      loading.complete(assets);
    }
    public void open(int id, ReplayClip demo, boolean cached) {}
    public void frame(ReplayRaster raster) {
      int count = 0;
      for (int i = 0; i < raster.width * raster.height; i++) if (raster.rgb[i] != 0x242b2a) count++;
      rendered.complete(count > raster.width * raster.height / 2);
    }
    public void end() {}
    public void death() { fail(); }
    public void notice(String message) { rendered.completeExceptionally(new AssertionError(message)); }
  }

  static Client client(int painted, boolean bridge, boolean missing) throws IOException {
    return paintedClient(1 << painted, bridge, missing);
  }

  private static Client paintedClient(int planes, boolean bridge, boolean missing) throws IOException {
    return paintedClient(planes, bridge, missing, -1);
  }

  static Client paintedClient(int planes, boolean bridge, boolean missing, int unavailable) throws IOException {
    return paintedClient(planes, bridge, missing, unavailable, new byte[] {0});
  }

  static Client paintedClient(int planes, boolean bridge, boolean missing, int unavailable, byte[] object)
      throws IOException {
    var archive = new ByteArrayOutputStream();
    var bytes = new DataOutputStream(archive);
    for (int z = 0; z < Region.Z; z++) {
      for (int tile = 0; tile < Region.X * Region.Y; tile++) {
        if ((planes & (1 << z)) != 0) bytes.writeShort(82);
        if (z == 1 && bridge) bytes.writeShort(51);
        bytes.writeShort(1);
        bytes.writeByte(16);
      }
    }
    byte[] data = archive.toByteArray();
    byte[] locations = ByteBuffer.allocate(6).put((byte) 1)
        .putShort((short) (32768 + (32 << 6) + 32 + 1)).put((byte) (10 << 2)).putShort((short) 0).array();
    IndexDataBase maps = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) -> {
          if ("getFileIds".equals(method.getName())) return bridge ? new int[] {0, 1} : new int[] {0};
          if ((int) args[0] == unavailable) return null;
          return (int) args[1] == 0 ? data : locations;
        });
    IndexDataBase configs = (IndexDataBase) Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),
        new Class<?>[] {IndexDataBase.class}, (proxy, method, args) -> {
          if ((int) args[0] == 6) return object;
          return missing ? null : new byte[] {1, 38, 82, 107, 0};
        });
    return (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[] {Client.class},
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getIndex": return maps;
            case "getIndexConfig": return configs;
            case "getRevision": return 243;
            case "getTextureProvider": return null;
            default: throw new AssertionError(method.getName());
          }
        });
  }
}
