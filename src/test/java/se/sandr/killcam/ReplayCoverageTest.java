package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Base64;
import java.util.List;
import java.util.UUID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayCoverageTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void excludingGroundOutsideTheCameraKeepsEveryVisiblePixel() {
    var random = new java.util.Random(7120001);
    int cells = ReplayGround.SIDE * ReplayGround.SIDE, vertices = ReplayGround.GRID * ReplayGround.GRID;
    var map = new ReplayLand.Terrain();
    map.floor = new int[cells];
    map.top = new int[cells];
    map.texture = new int[cells];
    map.shape = new int[cells];
    map.bridges = new boolean[cells];
    map.paintsBelow = new boolean[cells];
    map.heights = new int[vertices];
    map.bridgeHeights = new int[vertices];
    for (int i = 0; i < vertices; i++) {
      map.heights[i] = random.nextInt(135) - 70;
      map.bridgeHeights[i] = 160 + random.nextInt(275);
    }
    for (int i = 0; i < cells; i++) {
      map.floor[i] = random.nextInt(1 << 24);
      map.top[i] = i % 3 == 0 ? random.nextInt(1 << 24) : -1;
      map.texture[i] = -1;
      map.shape[i] = random.nextInt(48);
      map.bridges[i] = i % 9 == 0;
    }
    var ground = new ReplayGround(map, new ReplayClip.Location(0, 0, 3200, 3200, null));
    var reference = new ReplayRaster();
    var result = new ReplayRaster();
    for (int pass = 0; pass < 24; pass++) {
      map.background = pass % 2 == 0;
      float x = random.nextFloat() * ReplayGround.SIDE, y = random.nextFloat() * ReplayGround.SIDE;
      float heading = random.nextInt(2048), pitch = 110 + random.nextInt(385);
      float distance = pass % 4 == 0 ? 49 : random.nextInt(5400);
      for (ReplayRaster r : List.of(reference, result)) {
        r.reset(x, y, 170, heading, pitch, distance);
        r.povCenterX += (pass % 5 - 2) * 125;
        r.povCenterY += (pass % 3 - 1) * 90;
      }
      reference.groundFaces(ground, java.util.Map.of(), 0, ground.triangles.size());
      result.ground(ground, java.util.Map.of());
      assertArrayEquals("camera " + pass, reference.rgb, result.rgb);
    }
  }

  @Test public void overworldHasAtLeastTwiceTheAreaAndTheExtraHeightVertex() {
    var clip = ReplayFixture.clip(243);
    assertEquals(59, ReplayGround.SIDE);
    assertTrue(ReplayGround.SIDE * ReplayGround.SIDE >= 2 * 41 * 41);
    var map = new ReplayScene(clip).assets().maps[0];
    assertEquals(60 * 60, map.tiles.length);
    for (int x = -29; x <= 30; x++) for (int y = -29; y <= 30; y++) {
      int[] tile = map.tiles[(x + 29) * 60 + y + 29];
      assertArrayEquals(new int[] {clip.origin.x + x, clip.origin.y + y, clip.origin.plane, 0}, tile);
    }
  }

  @Test public void aMissingDistantRegionDoesNotKeepThePlayableCenterWaiting() throws Exception {
    var clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, 0, 3225, 3232, null);
    var map = new ReplayScene(clip).assets().maps[0];
    var west = ReplayLayerTest.paintedClient(1, false, false, (49 << 8) | 50);
    var land = new ReplayLand(new SceneModels(west), map, null, 0);
    for (int i = 0; i < 3; i++) assertEquals(ReplayLand.Progress.WAIT, land.prepare(Long.MAX_VALUE));
    assertEquals(ReplayLand.Progress.READY, land.prepare(Long.MAX_VALUE));
    assertTrue(land.floor[29][29] >= 0);
    assertEquals(-1, land.floor[0][29]);
    var center = ReplayLayerTest.paintedClient(1, false, false, (50 << 8) | 50);
    land = new ReplayLand(new SceneModels(center), map, null, 0);
    for (int i = 0; i < 6; i++) assertEquals(ReplayLand.Progress.WAIT, land.prepare(Long.MAX_VALUE));
  }

  @Test public void priorFourPlaneRecordingAddsOnlyTheOuterItems() {
    byte[] maps = Base64.getDecoder().decode(
        "A92n5rjt2rENgCAUBFB+bCBRwsiMQGlj52YuAiaOYPnuiutffXGlkr7ktRG3EiBAgAABAgQIECBA"
        + "gAABAgQIECBAgAABAgQIECBAgAABAgQIECBAgAABAgQI/CuwPppj78e5Pe9vs7YJ");
    var clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, 0, 3237, 3235, null);
    clip.loot.drops.add(new ReplayLoot.Drop(1740, 560, 12, 100, 9000));
    assertTrue(SavedInstances.restore(clip, new byte[]{3, 14, 15}, maps));
    assertEquals(420, clip.origin.instance.heights[3][0]);
    assertTrue(clip.origin.instance.bridges.get(67));
    assertEquals(2, clip.loot.drops.size());
    assertEquals(1740, clip.loot.drops.get(0).tile);
    assertEquals(3480, clip.loot.drops.get(1).tile);
  }

  @Test public void wideMapsFromFcd5f2fDoNotInventUpperFloors() {
    byte[] maps = Base64.getDecoder().decode("AlqyDg5jlGUAApZRTFEYiKUxMDAyTuBp4J3B/BgUoHwCAA==");
    var clip = ReplayFixture.clip(243);
    int[] legacy = new int[25];
    java.util.Arrays.fill(legacy, 1024);
    clip.origin = new ReplayClip.Location(0, 0, 3237, 3235, legacy);
    assertTrue(SavedInstances.restore(clip, new byte[]{2, 3, 5, 7}, maps));
    var map = clip.origin.instance;
    assertEquals(5734, map.chunks[0][80]);
    for (int z = 1; z < 4; z++) {
      for (int chunk : map.chunks[z]) assertEquals(-1, chunk);
      assertNull(map.heights[z]);
    }
    assertEquals(3480, clip.loot.drops.get(0).tile);
    assertEquals(3600, clip.loot.drops.get(0).amount);
  }

  @Test public void localMapFromVersionOneKeepsItsOwnOriginStrideAndBridge() {
    byte[] maps = Base64.getDecoder().decode(
        "ARM8azft0KERwkAURdEfFJSQ70BQAF2kAyQChQgRKATDMJiNSF9bFdwCcBFE3N157v0nThOv+PdbR7s5kQu5kQd5"
        + "kjHa7kx6MpA7eZMp2kK/0C/0C/1Cv9Cv9Cv9Sr/Sr/TrFMl+sp/sJ/vJfrKf7Cf7yX6yn+xnNzWxjd6vgAIKKKCAA"
        + "goooIACCiiggAIKKKDAYgWunxmvOYzHGec/T5vYrfZ+BRRQQAEFFFBAAQUUUEABBRRQQAEFlioQwxc=");
    byte[] data = {2, 3, 5, 7};
    var clip = ReplayFixture.clip(243);
    int[] legacy = new int[25];
    for (int i = 0; i < 25; i++) {
      int x = i / 5, y = 1 + i % 5;
      legacy[i] = (100 + x) << 14 | (300 + y) << 3 | ((x * 6 + y) & 3) << 1;
    }
    clip.origin = new ReplayClip.Location(0, 0, 3237, 3235, legacy);
    assertTrue(SavedInstances.restore(clip, data, maps));
    var map = clip.origin.instance;
    assertEquals(33, map.height(0, 3216, 3208, -1));
    assertEquals(112, map.height(1, 3264, 3256, -1));
    assertEquals(-1, map.height(0, 3265, 3256, -1));
    assertEquals(-1, map.chunkAt(3264, 3255));
    assertTrue(map.bridge(3237, 3235));
    assertFalse(map.bridge(3237, 3236));
    assertEquals(550, map.height(1, 3237, 3235, -1));
    assertArrayEquals(legacy, map.legacy);
    var terrain = new ReplayScene(clip).assets().maps[0];
    int center = ReplayGround.RADIUS * (ReplayGround.GRID + 1);
    assertArrayEquals(new int[] {202 * 8 + 5, 331 * 8 + 3, 1, 0}, terrain.bridgeTiles[center]);
  }

  @Test public void newOuterGroundItemsReopenLocallyWithoutMovingTheSharedCentre() throws Exception {
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    int x = clip.origin.x, y = clip.origin.y;
    var center = new ReplayLoot.Stack(x, y, 995, 10);
    var extra = new ReplayLoot.Stack(x - 29, y + 29, 4151, 1);
    var last = new ReplayLoot.Stack(x + 29, y - 29, 560, 11);
    var outside = new ReplayLoot.Stack(x + 30, y, 561, 1);
    var recorder = new ReplayLoot.Recorder();
    recorder.observe(clip, 0, List.of(center, extra, outside, last));
    recorder.observe(clip, 5400, List.of(center, last));
    clip.loot.finish();
    assertEquals(3, clip.loot.drops.size());
    var data = ReplayCodec.encodePrivate(clip);
    var core = ReplayCodec.decode(data);
    assertEquals(1, core.loot.drops.size());
    assertEquals(29 * 59 + 29, core.loot.drops.get(0).tile);
    assertArrayEquals(data, ReplayCodec.encodePrivate(core));
    var unchanged = ReplayFixture.clip(243);
    unchanged.rich = unchanged.localMotion = true;
    new ReplayLoot.Recorder().observe(unchanged, 0, List.of(center));
    unchanged.loot.finish();
    assertArrayEquals(ReplayCodec.encodePrivate(unchanged), data);
    assertArrayEquals(ReplayCodec.encodeForRelay(unchanged, false, ReplayCodec.LIMIT, true, new ReplayDetails(unchanged)),
        ReplayCodec.encodeForRelay(clip, false, ReplayCodec.LIMIT, true, new ReplayDetails(clip)));

    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var death = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 123, 12345, true, true);
    var entry = new FavoriteReplays(() -> root).save(death);
    var saved = new FavoriteReplays(() -> root);
    var copy = saved.open(entry);
    assertEquals(3, copy.loot.drops.size());
    assertEquals(58, copy.loot.drops.get(1).tile);
    assertEquals(58 * 59, copy.loot.drops.get(2).tile);
    assertTrue(copy.loot.drops.get(1).visible(5399));
    assertFalse(copy.loot.drops.get(1).visible(5400));
    assertEquals(1, saved.openForSharing(entry, true).loot.drops.size());
    var damaged = death.localPlanes.clone();
    damaged[damaged.length - 1] ^= 1;
    assertFalse(SavedInstances.restore(core, data, damaged));
    assertEquals(1, core.loot.drops.size());
    core.fromRelay = true;
    assertFalse(SavedInstances.restore(core, data, death.localPlanes));
  }
}
