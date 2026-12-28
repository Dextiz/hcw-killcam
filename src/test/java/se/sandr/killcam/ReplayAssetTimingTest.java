package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import org.junit.Test;

public class ReplayAssetTimingTest {
  private static final int C = 3232, BASE = (30 << 8) | 90, DECK = (25 << 8) | 89;
  private static final int CENTER = ReplayGround.RADIUS * (ReplayGround.SIDE + 1);
  private int now;

  private static ReplayClip recording(boolean deck) {
    var c = ReplayFixture.clip(243);
    BitSet marks = new BitSet();
    int center = C - ((C - ReplayGround.RADIUS) & ~7);
    if (deck) marks.set(center * ReplayInstance.SIDE + center);
    var map = new ReplayInstance(C,C,0,marks);
    for (int[] layer : map.chunks) Arrays.fill(layer,-1);
    int index = map.chunkAt(C,C);
    map.chunks[0][index] = (240 << 14) | (720 << 3);
    if (deck) map.chunks[1][index] = (1 << 24) | (207 << 14) | (719 << 3) | 4;
    map.copyLegacy();
    c.origin = new ReplayClip.Location(0,0,C,C,map.legacy,map);
    for (var f : c.frames) f.state.actor.x = f.state.actor.y = C;
    return c;
  }

  private static byte[] slope(int region) {
    ByteBuffer data = ByteBuffer.allocate(4 * 64 * 64 * 5);
    for (int z = 0; z < 4; z++) for (int x = 0; x < 64; x++) for (int y = 0; y < 64; y++) {
      int h = 10 + ((region >> 8) - 25) * 64 + x + 2 * (((region & 255) - 89) * 64 + y);
      data.putShort((short)82).putShort((short)1).put((byte)(z == 0 ? Math.min(h,243) : 8));
    }
    return data.array();
  }

  private Client delayed(int group, int terrainAt, int modelAt, boolean badObjects) throws Exception {
    Client body = new ReplayAssetFallbackTest().client(0);
    var config = ReplayLayerTest.paintedClient(15,false,false,-1).getIndexConfig();
    var maps = Proxy.newProxyInstance(IndexDataBase.class.getClassLoader(),new Class<?>[]{IndexDataBase.class},
        (p,m,args) -> {
          int id = (int)args[0];
          if (m.getName().equals("getFileIds")) return badObjects && id == group ? new int[]{0,1} : new int[]{0};
          if ((int)args[1] == 1) return new byte[]{1};
          return id == group && now < terrainAt ? null : slope(id);
        });
    return (Client)Proxy.newProxyInstance(Client.class.getClassLoader(),new Class<?>[]{Client.class},
        (p,m,args) -> {
          if (m.getName().equals("getIndex")) return maps;
          if (m.getName().equals("getIndexConfig")) return config;
          if (m.getName().equals("loadModelData") && now < modelAt) return null;
          return m.invoke(body,args);
        });
  }

  private ReplayScene render(ReplayClip c, Client client) throws Exception {
    var viewer = new ReplayLayerTest.Viewer();
    try (var engine = new ReplayEngine(viewer)) {
      engine.setClientRevision(243);
      engine.playHistoryDeath(new RecentDeaths.Death(UUID.randomUUID(),c,ReplayCodec.encodePrivate(c),123,
          Long.MAX_VALUE,true),243);
      var assets = viewer.loading.get(4,TimeUnit.SECONDS);
      var request = viewer.requested.get(4,TimeUnit.SECONDS);
      var look = new CacheRequest.Look();
      look.morph = 1;
      var pose = new CacheRequest.Pose();
      pose.npc = pose.seq = -1;
      pose.observed = true;
      request.poses = new CacheRequest.Pose[]{pose};
      request.looks = new CacheRequest.Look[]{look};
      request.effects = new CacheRequest.Effect[0];
      request.hitsplats = new int[0];
      request.overhead_sprites = new int[0][];
      var job = new AssetJob(client,assets,request,() -> TimeUnit.MILLISECONDS.toNanos(now));
      for (now = 0; !job.getAsBoolean(); now += 20) {
        assertTrue("The loader must have a hard stop", now < 19000);
        if (assets.hasPendingAssets()) Thread.sleep(1);
      }
      viewer.rendered.get(4,TimeUnit.SECONDS);
      var field = assets.getClass().getDeclaredField("target");
      field.setAccessible(true);
      var scene = (ReplayScene)field.get(assets);
      assertTrue(scene.hasPlayerModel());
      return scene;
    }
  }

  @Test public void delayedPlayerDoesNotFreezeAnEarlierEmptyMap() throws Exception {
    var scene = render(recording(false),delayed(BASE,4700,12900,false));
    assertTrue(scene.ground[0].map.floor[CENTER] >= 0);
    assertTrue(now >= 12900 && now < 18000);
  }

  @Test public void rotatedBridgeCanUseAllFourSourceRegionsAfterACacheDelay() throws Exception {
    var scene = render(recording(true),delayed(DECK,1200,0,false));
    var map = scene.ground[0].map;
    assertTrue(map.bridges[CENTER]);
    int i = ReplayGround.RADIUS * (ReplayGround.GRID + 1);
    assertEquals(1680,map.bridgeHeights[i]);
    assertEquals(1664,map.bridgeHeights[i+1]);
    assertEquals(1672,map.bridgeHeights[i+ReplayGround.GRID]);
    assertEquals(1656,map.bridgeHeights[i+ReplayGround.GRID+1]);
    float center = ReplayGround.RADIUS + .5f;
    assertEquals(1668,scene.ground[0].height(center,center),0);
    assertTrue(now < 4000);
  }

  @Test public void truncatedObjectDataStillAllowsTheRecordedFloor() throws Exception {
    var scene = render(recording(false),delayed(BASE,0,0,true));
    assertTrue(scene.ground[0].map.floor[CENTER] >= 0);
  }
}
