package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.runelite.api.WorldView;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import se.sandr.killcam.KillCamRuntime.Sample;

public class ReplayInstanceTest {
  private static final int C = ReplayGround.RADIUS;
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private final int[][][] templates = new int[4][13][13];
  private final int[][][] heights = new int[4][105][105];
  private final byte[][][] flags = new byte[4][104][104];
  private boolean instanced = true;
  private final WorldView view = (WorldView) Proxy.newProxyInstance(WorldView.class.getClassLoader(),
      new Class<?>[] {WorldView.class}, (proxy, method, args) -> {
        switch (method.getName()) {
          case "getInstanceTemplateChunks": return templates;
          case "getTileHeights": return heights;
          case "getTileSettings": return flags;
          case "getBaseX": case "getBaseY": return 3184;
          case "isInstance": return instanced;
          default: throw new AssertionError(method.getName());
        }
      });

  public ReplayInstanceTest() {
    for (int z = 0; z < 4; z++) {
      for (int[] row : templates[z]) Arrays.fill(row, -1);
      for (int x = 0; x < 105; x++) for (int y = 0; y < 105; y++)
        heights[z][x][y] = -(240 * z + 2 * x + y);
    }
    templates[2][6][6] = chunk(204, 716, 0, 3);
    templates[0][6][6] = chunk(212, 724, 0, 1);
    templates[0][7][6] = templates[0][6][6];
    templates[1][6][6] = chunk(256, 736, 3, 2);
  }

  private static int chunk(int x, int y, int z, int rotation) {
    return z << 24 | x << 14 | y << 3 | rotation << 1;
  }

  private Sample sample(int x, int y, ReplayInstance previous) {
    var sample = ReplayFixture.sample(ReplayFixture.DEATH, 243);
    sample.state.actor.x = x;
    sample.state.actor.y = y;
    sample.plane = 2;
    sample.captureInstance(view, previous);
    return sample;
  }

  private ReplayClip clip() {
    var clip = ReplayFixture.clip(243);
    clip.origin = sample(3232, 3232, null).location(0);
    return clip;
  }

  @Test public void brokenPostRollCenterDoesNotDiscardThePlayableFight() throws Exception {
    for (int i = 0; i < 13; i++) for (int j = 0; j < 13; j++)
      templates[2][i][j] = chunk(204,716,0,(i+j)&3);
    ReplayClip c = clip();
    for (var frame : c.frames) frame.state.actor.x = frame.state.actor.y = 3232;
    templates[2][6][6] = chunk(240,720,0,0);
    c.sceneChanges.add(sample(3232,3232,null).location(ReplayClip.BEFORE+600));
    var death = new RecentDeaths.Death(UUID.randomUUID(),c,ReplayCodec.encodePrivate(c),123,Long.MAX_VALUE,true);
    var viewer = new ReplayLayerTest.Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      engine.setClientRevision(243);
      engine.playHistoryDeath(death,243);
      var assets = viewer.loading.get(3,TimeUnit.SECONDS);
      var request = viewer.requested.get(3,TimeUnit.SECONDS);
      assertEquals(2,request.maps.length);
      assertNotNull(request.maps[0].instance);
      ReplayFixture.loadPlayer(assets);
      request.poses = new CacheRequest.Pose[0];
      request.looks = new CacheRequest.Look[0];
      request.effects = new CacheRequest.Effect[0];
      request.hitsplats = new int[0];
      request.overhead_sprites = new int[0][];
      var client = ReplayLayerTest.paintedClient(15,false,false,(30<<8)|90);
      ReplayAssetFallbackTest.load(new AssetJob(client,assets,request));
      assertTrue(viewer.rendered.get(3,TimeUnit.SECONDS));
    }
  }

  @Test public void separateBridgeRegionCanArriveAfterTheBaseFloor() throws Exception {
    templates[3][6][6] = chunk(240,720,2,2);
    flags[1][48][48] = 2;
    var map = new ReplayScene(clip()).assets().maps[0];
    var land = new ReplayLand(new SceneModels(mapClient(false)),map,null,0);
    for (int i = 0; i < 5; i++) land.prepare(Long.MAX_VALUE);
    assertTrue(land.terrain().bridges[C * ReplayGround.SIDE + C]);
    assertEquals(864,land.terrain().bridgeHeights[C * ReplayGround.GRID + C]);
  }

  @Test public void unreadableBridgeCacheDoesNotRemoveTheWorkingFloor() throws Exception {
    templates[3][6][6] = chunk(240,720,2,2);
    flags[1][48][48] = 2;
    var map = new ReplayScene(clip()).assets().maps[0];
    var land = new ReplayLand(new SceneModels(mapClient(true)),map,null,0);
    assertEquals(ReplayLand.Progress.READY,land.prepare(Long.MAX_VALUE));
    assertFalse(land.terrain().bridges[C * ReplayGround.SIDE + C]);
    assertTrue(land.floor[C][C] >= 0);
    assertEquals(624,land.heights[C][C]);
  }

  private static net.runelite.api.Client mapClient(boolean malformed) throws Exception {
    var source = ReplayLayerTest.paintedClient(15,false,false,-1);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var maps = net.runelite.api.IndexDataBase.class;
    var index = maps.cast(Proxy.newProxyInstance(maps.getClassLoader(), new Class<?>[]{maps},
        (proxy,method,args) -> {
          if (method.getName().equals("loadData") && (int)args[0] == ((30<<8)|90)) {
            if (malformed) return new byte[1];
            if (calls.incrementAndGet() == 1) return null;
          }
          return method.invoke(source.getIndex(5),args);
        }));
    var api = net.runelite.api.Client.class;
    return api.cast(Proxy.newProxyInstance(api.getClassLoader(),new Class<?>[]{api},
        (proxy,method,args) -> method.getName().equals("getIndex") ? index : method.invoke(source,args)));
  }

  @Test public void missingRecordedDeckHeightsUseTheRotatedDeckForAllFourCorners() throws Exception {
    templates[3][6][6] = chunk(240,720,2,2);
    flags[1][48][48] = 2;
    heights[3] = null;
    var map = new ReplayScene(clip()).assets().maps[0];
    var land = new ReplayLand(new SceneModels(ReplayLayerTest.paintedClient(15,false,false,-1)),map,null,0);
    assertEquals(ReplayLand.Progress.READY,land.prepare(Long.MAX_VALUE));
    var terrain = land.terrain();
    for (int i = C; i <= C + 1; i++) for (int j = C; j <= C + 1; j++)
      assertEquals(384,terrain.bridgeHeights[i * ReplayGround.GRID + j]);
    assertTrue(terrain.bridges[C * ReplayGround.SIDE + C]);
    assertFalse(terrain.bridges[C * ReplayGround.SIDE + C + 1]);
  }

  @Test public void sameTileCanBecomeANewRoomAfterTheMarkerWithoutLoading() {
    var recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    var first = sample(3232,3232,null);
    recorder.sample(death,first);
    templates[2][6][6] ^= 2;
    var next = sample(3232,3232,null);
    next.state.hp = 42;
    next.death = false;
    recorder.sample(death+600,next);
    assertTrue(recorder.confirm(death+1600,death));
    var c = recorder.finish(death+ReplayClip.AFTER);
    assertEquals(0,c.sceneAt(ReplayClip.BEFORE+599));
    assertEquals(1,c.sceneAt(ReplayClip.BEFORE+600));
    assertEquals(next.chunks[12],c.location(1).chunks[12]);
  }

  @Test public void recordedBridgeOverAVoidCanProveAStableMapAcrossLoading() {
    templates[3][6][6] = chunk(240,720,2,2);
    flags[1][48][48] = 2;
    templates[2][6][6] = -1;
    var old = sample(3232,3232,null);
    var same = sample(3232,3232,null);
    assertTrue(old.sameMap(same));
    templates[3][6][6] ^= 2;
    assertFalse(old.sameMap(sample(3232,3232,null)));
    flags[1][48][48] = 0;
    var unknown = sample(3232,3232,null);
    assertFalse(unknown.sameMap(sample(3232,3232,null)));
  }

  @Test public void newlyLoadedColumnPreservesHistoryButAnObservedEmptySlotStillMatters() {
    for (int[][] layer : templates) for (int[] row : layer) Arrays.fill(row, chunk(204, 716, 0, 3));
    for (int[][] layer : heights) for (int[] row : layer) Arrays.fill(row, -240);
    var first = sample(3208, 3232, null);
    WorldView moved = (WorldView) Proxy.newProxyInstance(WorldView.class.getClassLoader(),
        new Class<?>[] {WorldView.class}, (proxy, method, args) ->
            method.getName().equals("getBaseX") ? 3176 : method.invoke(view, args));
    var second = sample(3208, 3232, null);
    second.captureInstance(moved, first.instance);
    assertTrue(first.sameMap(second));
    assertTrue(second.sameMap(first));
    templates[0][0][6] = -1;
    var third = sample(3208, 3232, null);
    third.captureInstance(moved, second.instance);
    assertFalse(second.sameMap(third));
    assertFalse(third.sameMap(second));
  }

  @Test public void changedRecordedHeightsInvalidateOnlyTheIncompatibleRoom() {
    var first = sample(3232,3232,null);
    assertTrue(first.sameMap(sample(3233,3233,null)));
    for (int[] row : heights[2]) Arrays.fill(row, -960);
    assertFalse(first.sameMap(sample(3232,3232,null)));
  }

  @Test public void comparingRoomHeightsUsesWorldOffsetsAndOnlyMarkedDeckCorners() {
    templates[3][6][6] = chunk(240,720,2,2);
    flags[1][48][48] = 2;
    templates[2][7][6] = chunk(205,716,0,3);
    var first = sample(3232,3232,null);
    heights[3][53][53] = -1;
    heights[2][48][49] = Integer.MIN_VALUE;
    assertTrue(first.sameMap(sample(3240,3232,null)));
    heights[3][49][49] = -11;
    assertFalse(first.sameMap(sample(3240,3232,null)));
  }

  @Test public void pairingUsesExactLocalLayersIfBothAreAvailable() {
    var first = clip();
    assertTrue(ReplayPair.sameScene(first,clip()));
    templates[0][6][6] ^= 2;
    assertFalse(ReplayPair.sameScene(first,clip()));
  }

  @Test public void overworldKeepsMeasuredTerrainOnAllPlanesAndTheOriginalWorldCoordinates() throws Exception {
    instanced = false;
    flags[1][48][48] = 2;
    var clip = clip();
    clip.rich = clip.localMotion = true;
    assertNull(clip.origin.chunks);
    var map = clip.origin.instance;
    assertNotNull(map);
    assertEquals(9, map.width);
    assertSame(map, sample(3233, 3232, map).instance);
    assertTrue(map.bridge(3232, 3232));
    var local = ReplayCodec.encodePrivate(clip);
    var restored = ReplayCodec.decode(local);
    assertTrue(SavedInstances.restore(restored, local, SavedInstances.encode(clip, local)));
    var packet = RealViewPacket.forUpload(ReplaySceneTransferTest.upload(clip, false, true), true, true);
    var remote = packet.publicClip();
    assertNull(remote.origin.chunks);
    for (var copy : List.of(restored, remote)) {
      var terrain = new ReplayScene(copy).assets().maps[0];
      assertEquals(2, terrain.lowerPlanes);
      assertArrayEquals(map.heights, terrain.instance.heights);
      assertArrayEquals(new int[]{3203, 3203, 2, 0}, terrain.tiles[0]);
      assertArrayEquals(new int[]{3261, 3261, 2, 0}, terrain.tiles[58 * ReplayGround.GRID + 58]);
      assertArrayEquals(new int[]{3232, 3232, 3, 0}, terrain.bridgeTiles[C * ReplayGround.GRID + C]);
      assertNull(terrain.bridgeTiles[C * ReplayGround.GRID + C + 1]);
      for (int z = 0; z < 4; z++) assertEquals(240 * z + 144, terrain.instance.height(z, 3232, 3232, -1));
    }
    assertNull(ReplayCodec.decode(packet.compatibleBase()).origin.instance);
    assertNull(ReplayCodec.decode(packet.compatibleBase()).origin.chunks);
    heights[0][48][48]--;
    var next = sample(3232, 3232, map).instance;
    assertNotSame(map, next);
    assertEquals(144, map.height(0, 3232, 3232, -1));
    assertEquals(145, next.height(0, 3232, 3232, -1));
    assertTrue(map.sameLayout(next));
  }

  @Test public void allFourPlanesSurviveOnTheGroundFloorWithoutPaintingTheUpperRooms() throws Exception {
    templates[3][2][2] = chunk(240, 720, 1, 2);
    var clip = clip();
    var map = ReplayInstance.capture(view, 0, 3232, 3232, null);
    clip.origin = new ReplayClip.Location(0, 0, 3232, 3232, map.legacy, map);
    clip.rich = clip.localMotion = true;
    byte[] data = ReplayCodec.encodePrivate(clip), planes = SavedInstances.encode(clip, data);
    var loaded = ReplayCodec.decode(data);
    assertTrue(SavedInstances.restore(loaded, data, planes));
    var restored = loaded.origin.instance;
    assertEquals(4, restored.chunks.length);
    assertEquals(9, restored.width);
    assertEquals(chunk(240, 720, 1, 2), restored.chunks[3][restored.chunkAt(3203, 3203)]);
    assertEquals(777, restored.height(3, 3203, 3203, -1));
    var terrain = new ReplayScene(loaded).assets().maps[0];
    assertNull(terrain.bridgeTiles);
    assertEquals(0, terrain.lowerPlanes);
    assertArrayEquals(new int[]{1703, 5792, 0, 1}, terrain.tiles[C * ReplayGround.GRID + C]);
  }

  @Test public void capturesActualLayersWithoutKeepingMutableClientArrays() {
    Sample start = sample(3232, 3232, null);
    Sample next = sample(3235, 3234, start.instance);
    assertSame(start.instance, next.instance);
    assertSame(start.chunks, next.chunks);
    Sample moved = sample(3237, 3234, start.instance);
    assertNotSame(start.instance, moved.instance);
    assertTrue(start.sameMap(moved));
    assertFalse(start.sameMap(sample(3240, 3232, start.instance)));
    templates[2][7][6] = chunk(205, 716, 0, 3);
    Sample before = sample(3232, 3232, null);
    assertTrue(before.sameMap(sample(3240, 3232, before.instance)));
    int saved = templates[0][6][6];
    templates[0][6][6] ^= 2;
    heights[0][48][48] = -999;
    Sample changed = sample(3232, 3232, before.instance);
    assertFalse(before.sameMap(changed));
    assertNotSame(changed.instance, before.instance);
    assertEquals(saved, before.instance.chunks[0][before.instance.chunkAt(3232, 3232)]);
    assertEquals(144, before.instance.height(0, 3232, 3232, -1));
  }

  @Test public void recorderKeepsTheLayoutAtDeathWhenTheRoomChangesDuringPostRoll() throws Exception {
    var recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH, end = death + ReplayClip.AFTER;
    ReplayInstance prior = null;
    for (int time = 0; time <= end; time += 100) {
      Sample sample = ReplayFixture.sample(time, 243);
      sample.plane = 2;
      sample.state.actor.x = sample.state.actor.y = 3232;
      templates[0][6][6] = chunk(212, 724, 0, time < death ? 0 : time == death ? 1 : 2);
      sample.captureInstance(view, prior);
      prior = sample.instance;
      recorder.sample(time, sample);
    }
    assertNull(recorder.finish(end));
    recorder.confirm(end + 500, death);
    var clip = recorder.finish(end + 500);
    byte[] data = ReplayCodec.encodePrivate(clip);
    var restored = ReplayCodec.decode(data);
    assertTrue(SavedInstances.restore(restored, data, SavedInstances.encode(clip, data)));
    var map = restored.origin.instance;
    assertEquals(chunk(212, 724, 0, 1), map.chunks[0][map.chunkAt(3232, 3232)]);
  }

  @Test public void preMarkerRemapWithoutLoadingKeepsOnlyTheMatchingRoom() throws Exception {
    for (int kind = 0; kind < 4; kind++) {
      var rec = new ReplayRecorder();
      int death = ReplayFixture.DEATH;
      var tape = new PovTrack.Buffer();
      int[] old = PovFixedTest.eye().clone(), current = old.clone();
      old[3] = 1000;
      current[3] = 9000;
      tape.put(PovTrack.CAM, death - 2000, old);
      tape.put(PovTrack.CAM, death - 600, current);
      ReplayInstance previous = null;
      for (int time : new int[]{death - 2000, death - 600, death - 200, death}) {
        boolean first = time == death - 2000;
        templates[0][6][6] = chunk(212, 724, 0, first && kind == 0 ? 0 : 1);
        heights[0][48][48] = first && kind == 1 ? -384 : -960;
        var s = ReplayFixture.sample(time, 243);
        s.plane = 2;
        s.state.actor.x = s.state.actor.y = 3232;
        s.rich = true;
        s.pov = tape;
        if (kind != 2 || !first) s.captureInstance(view, previous);
        previous = s.instance;
        rec.sample(time, s);
      }
      int end = death + ReplayClip.AFTER;
      rec.confirm(end, death);
      var clip = rec.finish(end);
      assertNotNull(clip);
      byte[] bytes = ReplayCodec.encodePrivate(clip);
      var copy = ReplayCodec.decode(bytes);
      assertTrue(SavedInstances.restore(copy, bytes, SavedInstances.encode(clip, bytes)));
      int from = copy.eventTime() - (kind == 3 ? 2000 : 600);
      assertEquals("map case " + kind, from, copy.availableFrom);
      assertEquals(from, copy.frames.get(0).time);
      assertEquals(kind == 3 ? 1000 : 9000, clip.pov.at(PovTrack.CAM, from)[3]);
      assertEquals(960, copy.origin.instance.height(0, 3232, 3232, -1));
      assertEquals(0, copy.sceneChanges.size());
    }
  }

  @Test public void incompleteRowsAndUnloadedMapEdgesLeaveOnlyKnownCells() {
    templates[0] = null;
    templates[2][5] = new int[0];
    templates[2][7][6] = 1 << 26;
    heights[0] = null;
    heights[2][48] = null;
    heights[2][49][48] = Integer.MIN_VALUE;
    flags[1][48] = null;
    var start = sample(3232, 3232, null);
    assertSame(start.instance, sample(3232, 3232, start.instance).instance);
    var map = start.instance;
    assertEquals(42, map.height(0, 3232, 3232, 42));
    assertEquals(42, map.height(2, 3232, 3232, 42));
    assertEquals(42, map.height(2, 3233, 3232, 42));
    assertEquals(628, map.height(2, 3234, 3232, 42));
    assertEquals(-1, start.chunks[7]);
    assertEquals(-1, start.chunks[17]);
    assertTrue(Arrays.stream(map.chunks[0]).allMatch(c -> c == -1));
    assertEquals(-1, sample(3184, 3184, null).chunks[0]);
    assertEquals(-1, sample(3287, 3287, null).chunks[24]);
  }

  @Test public void repeatedRoomsUseTheirOwnSourcePlaneRotationAndPhysicalElevation() throws Exception {
    var map = new ReplayScene(clip()).assets().maps[0];
    assertEquals(2, map.lowerPlanes);
    var upper = new ReplayLand(new SceneModels(ReplayLayerTest.client(0, true, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertEquals(624, upper.heights[C][C]);
    assertEquals(3, upper.shape[C][C] & 3);
    assertFalse(upper.terrain().bridges[C * ReplayGround.SIDE + C]);
    var base = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, base.prepare(Long.MAX_VALUE));
    assertEquals(144, base.heights[C][C]);
    assertEquals(160, base.heights[C + 8][C]);
    assertEquals(1, base.shape[C][C] & 3);
    assertTrue(base.floor[C][C] >= 0);
    assertTrue(base.floor[C + 8][C] >= 0);
    assertEquals(-1, base.floor[C - 1][C]);
    assertEquals(2, base.scenery.size());
    assertEquals(C, base.scenery.get(0).x);
    assertEquals(C + 7, base.scenery.get(0).y);
    assertEquals(C + 8, base.scenery.get(1).x);
    assertEquals(1, base.scenery.get(1).templateRotation);
    assertTrue(base.scenery.get(1).below);
    assertFalse(base.scenery.get(1).bridge);
    var mid = upper.lower(1);
    assertEquals(ReplayLand.Progress.READY, mid.prepare(Long.MAX_VALUE));
    assertEquals(384, mid.heights[C][C]);
    assertEquals(2, mid.shape[C][C] & 3);
    assertEquals(-1, mid.floor[C][C]);
  }

  @Test public void anExplicitlyEmptyLowerPlaneWinsOverTheOldMapGuess() throws Exception {
    for (int x = 4; x < 9; x++) for (int y = 4; y < 9; y++)
      templates[2][x][y] = chunk(198 + x, 710 + y, 2, 0);
    for (int[] row : templates[0]) Arrays.fill(row, -1);
    var map = new ReplayScene(clip()).assets().maps[0];
    assertTrue(map.landmarks.isEmpty());
    var upper = new ReplayLand(new SceneModels(ReplayLayerTest.client(0, false, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    var base = upper.lower(0);
    assertEquals(ReplayLand.Progress.READY, base.prepare(Long.MAX_VALUE));
    assertTrue(Arrays.stream(base.terrain().floor).allMatch(f -> f == -1));
    assertTrue(base.scenery.isEmpty());
  }

  @Test public void aBridgeUsesItsOwnRotatedTemplateOnlyOnMarkedTiles() throws Exception {
    templates[3][6][6] = chunk(240, 720, 1, 2);
    flags[1][48][48] = 2;
    var map = new ReplayScene(clip()).assets().maps[0];
    var upper = new ReplayLand(new SceneModels(ReplayLayerTest.client(1, false, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertTrue(upper.terrain().bridges[C * ReplayGround.SIDE + C]);
    assertTrue(upper.floor[C][C] >= 0);
    assertEquals(2, upper.shape[C][C] & 3);
    assertEquals(-1, upper.floor[C][C + 1]);
    assertEquals(864, upper.terrain().bridgeHeights[C * ReplayGround.GRID + C]);
  }

  @Test public void anUnavailableBridgeRegionFallsBackToTheActiveFloor() throws Exception {
    templates[3][6][6] = chunk(240, 720, 1, 2);
    flags[1][48][48] = 2;
    var map = new ReplayScene(clip()).assets().maps[0];
    var client = ReplayLayerTest.paintedClient(1, false, false, (30 << 8) | 90);
    var upper = new ReplayLand(new SceneModels(client), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertFalse(upper.terrain().bridges[C * ReplayGround.SIDE + C]);
    assertTrue(upper.floor[C][C] >= 0);
    assertEquals(624, upper.heights[C][C]);
  }

  @Test public void aLateLowerRegionDoesNotEraseAvailableNeighbours() throws Exception {
    templates[0][7][6] = chunk(240, 720, 0, 2);
    var map = new ReplayScene(clip()).assets().maps[0];
    var client = ReplayLayerTest.paintedClient(1, false, false, (30 << 8) | 90);
    var upper = new ReplayLand(new SceneModels(client), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    var lower = upper.lower(0);
    assertEquals(ReplayLand.Progress.WAIT, lower.prepareTiles(Long.MAX_VALUE, true));
    assertEquals(ReplayLand.Progress.READY, lower.prepareTiles(Long.MAX_VALUE, false));
    assertEquals(ReplayLand.Progress.READY, lower.prepareScenery(Long.MAX_VALUE, false));
    assertTrue(lower.floor[C][C] >= 0);
    assertEquals(-1, lower.floor[C + 8][C]);
  }

  @Test public void aMissingOuterRegionGetsRetriesWithoutBlockingThePlayersRegion() throws Exception {
    templates[2][3][6] = chunk(240, 720, 0, 0);
    var map = new ReplayScene(clip()).assets().maps[0];
    var client = ReplayLayerTest.paintedClient(1, false, false, (30 << 8) | 90);
    var upper = new ReplayLand(new SceneModels(client), map, null, 0);
    assertEquals(ReplayLand.Progress.WAIT, upper.prepare(Long.MAX_VALUE));
    ReplayLand.Progress progress = ReplayLand.Progress.WAIT;
    for (int i = 0; i < 5 && progress == ReplayLand.Progress.WAIT; i++)
      progress = upper.prepare(Long.MAX_VALUE);
    assertEquals(ReplayLand.Progress.READY, progress);
    assertEquals(-1, upper.floor[C - 20][C]);
    assertTrue(upper.floor[C][C] >= 0);

    client = ReplayLayerTest.paintedClient(1, false, false, (25 << 8) | 89);
    upper = new ReplayLand(new SceneModels(client), map, null, 0);
    for (int i = 0; i < 6; i++) assertEquals(ReplayLand.Progress.WAIT, upper.prepare(Long.MAX_VALUE));
  }

  @Test public void favoritesKeepTheActualMapAfterRestartWithoutChangingSharedBytes() throws Exception {
    templates[3][6][6] = chunk(240, 720, 1, 2);
    flags[1][48][48] = 2;
    var clip = clip();
    clip.rich = clip.localMotion = true;
    templates[0][6][6] = -1;
    clip.sceneChanges.add(sample(3232, 3232, null).location(11000));
    byte[] data = ReplayCodec.encodePrivate(clip);
    byte[] wire = ReplayCodec.encodeForRelay(clip, false, ReplayCodec.LIMIT, true);
    var plain = ReplayCodec.decode(data);
    assertNull(plain.origin.instance);
    assertArrayEquals(data, ReplayCodec.encodePrivate(plain));
    assertArrayEquals(wire, ReplayCodec.encodeForRelay(plain, false, ReplayCodec.LIMIT, true));

    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var death = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 123, 12345, true, true);
    var saved = new FavoriteReplays(() -> root).save(death);
    var reopened = new FavoriteReplays(() -> root);
    var local = reopened.open(saved);
    assertNotNull("Lost local instance after restart", local.origin.instance);
    int index = local.origin.instance.chunkAt(3232, 3232);
    assertEquals(chunk(212, 724, 0, 1), local.origin.instance.chunks[0][index]);
    assertEquals(-1, local.location(1).instance.chunks[0][index]);
    assertTrue(local.origin.instance.bridge(3232, 3232));
    assertEquals(864, local.origin.instance.height(3, 3232, 3232, -1));
    assertNull(reopened.openForSharing(saved, true).origin.instance);
    Filepath planes = root.join("saved-replays", death.basename() + ".planes");
    assertTrue(planes.isFile());
    planes.write(new byte[] {1, 2, 3});
    assertNull(reopened.open(saved).origin.instance);
    reopened.remove(saved);
    assertFalse(planes.exists());
  }

  @Test public void allFourRotationsAddressTheRightTileOnBothSidesOfEverySeam() {
    for (int i = 0; i < 5; i++) for (int j = 0; j < 5; j++) {
      templates[2][4 + i][4 + j] = chunk(200 + j, 720 - i, (i + j) & 3, (i * 3 + j) & 3);
    }
    var clip = clip();
    clip.origin = sample(3236, 3236, null).location(0);
    var map = new ReplayScene(clip).assets().maps[0];
    for (int i = 0; i < 40; i++) for (int j = 0; j < 40; j++) {
      int rx = i / 8, ry = j / 8, turn = (rx * 3 + ry) & 3;
      int a = i & 7, b = j & 7;
      int dx = new int[] {a, 7 - b, 7 - a, b}[turn];
      int dy = new int[] {b, a, 7 - b, 7 - a}[turn];
      assertArrayEquals(new int[] {(200 + ry) * 8 + dx, (720 - rx) * 8 + dy, (rx + ry) & 3, turn},
          map.tiles[(C - 20 + i) * ReplayGround.GRID + C - 20 + j]);
    }
    assertNull(map.tiles[(C + 20) * ReplayGround.GRID + C - 20]);
  }

  @Test public void rotatedMultiTileObjectsMatchTheRecordedRemovalAtTheirMinimumTile() throws Exception {
    var client = ReplayLayerTest.paintedClient(1, true, false, -1, new byte[] {14, 2, 15, 3, 0});
    for (int turn = 0; turn < 4; turn++) {
      templates[2][6][6] = chunk(204, 716, 0, turn);
      var clip = clip();
      var upper = new ReplayLand(new SceneModels(client), new ReplayScene(clip).assets().maps[0], null, 0);
      assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
      assertEquals(1, upper.scenery.size());
      upper.scenery.get(0).mesh = 100001;
      var prop = upper.terrain().props.get(0);
      int x = 3232 + new int[] {0, 0, 6, 5}[turn];
      int y = 3232 + new int[] {0, 6, 5, 0}[turn];
      assertEquals(x + (turn % 2 == 0 ? 1 : 1.5), prop.x, 0);
      assertEquals(y + (turn % 2 == 0 ? 1.5 : 1), prop.y, 0);
      var key = new ReplayArena.PropKey(x, y, prop.key.id, prop.key.type);
      var removed = ReplayArena.Prop.absent(key);
      var snapshot = new ReplayArena.Snapshot(List.of(), List.of(), List.of(), List.of(removed));
      var frame = new ReplayArena.Frame(0, snapshot);
      clip.arena.frames.add(frame);
      assertTrue("Static model still visible after turn " + turn,
          new ReplayArenaPlayback(clip).replaces(frame, prop, Map.of()));
    }
  }

  @Test public void capturesEveryTileAtAllSixtyFourPlayerOffsets() {
    for (int i = 0; i < 13; i++) for (int j = 0; j < 13; j++) {
      templates[2][i][j] = chunk(200 + i, 720 + j, 2, 0);
    }
    var clip = clip();
    for (int a = 0; a < 8; a++) for (int b = 0; b < 8; b++) {
      Sample start = sample(3232 + a, 3232 + b, null);
      clip.origin = start.location(0);
      assertEquals(25, start.chunks.length);
      for (int i = 0; i < 25; i++)
        assertEquals(templates[2][4 + i / 5][4 + i % 5], start.chunks[i]);
      var map = new ReplayScene(clip).assets().maps[0];
      for (int i = 0; i < ReplayGround.SIDE; i++) for (int j = 0; j < ReplayGround.SIDE; j++) {
        int u = 48 - C + i + a, v = 48 - C + j + b;
        assertArrayEquals(new int[] {1600 + u, 5760 + v, 2, 0}, map.tiles[i * ReplayGround.GRID + j]);
      }
      int cornerX = start.state.actor.x + ReplayGround.RADIUS + 1;
      int cornerY = start.state.actor.y + ReplayGround.RADIUS + 1;
      assertEquals(480 + (49 + C + a) * 2 + 49 + C + b, map.instance.height(2, cornerX, cornerY, -1));
    }
  }

  @Test public void changingOnlyTheBridgeOrElevationInvalidatesTheSavedWindow() {
    Sample first = sample(3232, 3232, null);
    templates[3][6][6] = chunk(240, 720, 1, 2);
    flags[1][48][48] = 2;
    Sample bridge = sample(3232, 3232, first.instance);
    assertTrue(bridge.instance.bridge(3232, 3232));
    assertFalse(first.sameMap(bridge));
    heights[3][48][48] = -999;
    Sample changed = sample(3232, 3232, bridge.instance);
    assertEquals(999, changed.instance.height(3, 3232, 3232, -1));
    assertEquals(864, bridge.instance.height(3, 3232, 3232, -1));
    flags[1][48][48] = 0;
    assertFalse(sample(3232, 3232, changed.instance).instance.bridge(3232, 3232));
  }

  @Test public void topFloorCannotSelectARoofFromAnUnrelatedTemplate() throws Exception {
    templates[3][6][6] = chunk(204, 716, 0, 0);
    var sample = sample(3232, 3232, null);
    sample.plane = 3;
    sample.captureInstance(view, null);
    var clip = clip();
    clip.origin = sample.location(0);
    var map = new ReplayScene(clip).assets().maps[0];
    var upper = new ReplayLand(new SceneModels(ReplayLayerTest.client(1, true, false)), map, null, 0);
    assertEquals(ReplayLand.Progress.READY, upper.prepare(Long.MAX_VALUE));
    assertFalse(upper.terrain().bridges[C * ReplayGround.SIDE + C]);
    assertEquals(-1, upper.floor[C][C]);
  }

  @Test public void recentReplayOpensWithTheCapturedLayoutWithoutReadingDisk() throws Exception {
    var clip = clip();
    var entry = new RecentDeaths.Death(UUID.randomUUID(), clip, ReplayCodec.encodePrivate(clip), 123,
        Long.MAX_VALUE, true);
    var viewer = new ReplayLayerTest.Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      engine.setClientRevision(243);
      engine.playHistoryDeath(entry, 243);
      var map = viewer.requested.get(5, TimeUnit.SECONDS).maps[0];
      assertNotNull(map.instance);
      assertArrayEquals(clip.origin.instance.chunks[1], map.instance.chunks[1]);
      assertEquals(144, map.instance.height(0, 3232, 3232, -1));
    }
  }

  @Test public void corruptTruncatedMismatchedAndSharedMapsNeverAttach() throws Exception {
    var clip = clip();
    byte[] data = ReplayCodec.encodePrivate(clip);
    byte[] maps = SavedInstances.encode(clip, data);
    var plain = ReplayCodec.decode(data);
    assertNull(SavedInstances.encode(plain, data));
    assertFalse(SavedInstances.restore(plain, new byte[2], maps));
    for (int size : new int[]{0, 5, maps.length - 1, maps.length + 1, SavedInstances.LIMIT + 1})
      assertFalse(SavedInstances.restore(plain, data, Arrays.copyOf(maps, size)));
    byte[] corrupt = maps.clone();
    corrupt[corrupt.length / 2] ^= 1;
    assertFalse(SavedInstances.restore(plain, data, corrupt));
    assertNull(plain.origin.instance);
    clip.origin.instance.chunks[2][clip.origin.instance.chunkAt(3232, 3232)] ^= 2;
    assertFalse(SavedInstances.restore(plain, data, SavedInstances.encode(clip, data)));
    assertNull(plain.origin.instance);
    plain.fromRelay = true;
    assertFalse(SavedInstances.restore(plain, data, maps));
    clip.publicTrack = true;
    assertNull(SavedInstances.encode(clip, data));
    assertFalse(SavedInstances.restore(clip, data, maps));
  }

  @Test public void maximumSceneCountAndNoisyHeightsStayBoundedThroughExpiry() throws Exception {
    var clip = clip();
    var random = new Random(907);
    for (int i = 0; i <= ReplayClip.MAX_SCENE_CHANGES; i++) {
      for (int x = 0; x < 104; x++) for (int y = 0; y < 104; y++) {
        flags[1][x][y] = 2;
        for (int[][] h : heights) h[x][y] = random.nextInt(65535) - 32767;
      }
      for (int[][] floor : templates) for (int[] row : floor)
        for (int j = 0; j < row.length; j++) row[j] = random.nextInt(1 << 25) * 2;
      Sample next = sample(3232, 3232, null);
      if (i == 0) clip.origin = next.location(0);
      else clip.sceneChanges.add(next.location(10000 + i * 100));
    }
    byte[] data = ReplayCodec.encodePrivate(clip);
    var entry = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 500, Long.MAX_VALUE, true);
    assertTrue(entry.localPlanes.length <= SavedInstances.LIMIT);
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var saved = store.save(entry);
    var local = store.open(saved);
    for (int i = 0; i <= ReplayClip.MAX_SCENE_CHANGES; i++) {
      var expected = clip.location(i).instance;
      var actual = local.location(i).instance;
      assertArrayEquals(expected.heights, actual.heights);
      assertArrayEquals(expected.chunks, actual.chunks);
      assertEquals(expected.bridges, actual.bridges);
    }
    store.setStarred(saved, false, 500);
    assertTrue(store.prune(501 + ReplayNames.WEEK_MS));
    assertFalse(root.join("saved-replays", entry.basename() + ".planes").exists());
  }
}
