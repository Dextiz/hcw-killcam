package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.ModelData;
import net.runelite.api.NPCComposition;
import org.junit.Test;

public class ReplayAssetFallbackTest implements ReplayEngine.Listener {
  private final CompletableFuture<ReplayEngine.Assets> assets = new CompletableFuture<>();
  private final CompletableFuture<String> result = new CompletableFuture<>();
  private int attempts;

  private static <T> T stub(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  public void loadAssets(ReplayEngine.Assets a, CacheRequest r, ReplayClip c) { assets.complete(a); }
  public void open(int id, ReplayClip c, boolean cached) {}
  public void frame(ReplayRaster r) { result.complete("rendered"); }
  public void notice(String notice) { result.complete(notice); }
  public void end() {}
  public void death() {}

  Client client(int misses) {
    Model model = stub(Model.class,(p,m,a) -> {
      switch (m.getName()) {
        case "getVerticesCount": return 3;
        case "getFaceCount": return 1;
        case "getVerticesX": return new float[]{0,60,0};
        case "getVerticesY": return new float[]{0,0,-60};
        case "getVerticesZ": return new float[3];
        case "getFaceIndices1": return new int[]{0};
        case "getFaceIndices2": return new int[]{1};
        case "getFaceIndices3": return new int[]{2};
        case "getFaceColors1": case "getFaceColors2": case "getFaceColors3": return new int[]{100};
        default: return null;
      }
    });
    ModelData data = stub(ModelData.class,(p,m,a) -> {
      switch (m.getName()) {
        case "shallowCopy": case "cloneVertices": case "cloneColors": case "scale": return p;
        case "light": return model;
        default: return null;
      }
    });
    return stub(Client.class,(p,m,a) -> {
      switch (m.getName()) {
        case "getRevision": return 243;
        case "getNpcDefinition":
          int id = (int)a[0];
          return stub(NPCComposition.class,(q,n,b) -> {
            switch(n.getName()) {
              case "getModels": return new int[]{id};
              case "getWidthScale": case "getHeightScale": return 128;
              case "getCombatLevel": return 1;
              default: return null;
            }
          });
        case "loadModelData":
          if ((int)a[0] != 2) return data;
          attempts++;
          if (misses < 0) throw new IllegalArgumentException("Invalid optional model");
          return attempts <= misses ? null : data;
        case "getTextureProvider": case "getIndexConfig": return null;
        default: throw new AssertionError(m.getName());
      }
    });
  }

  static void load(AssetJob job) throws Exception {
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
    while (!job.getAsBoolean()) {
      assertTrue("An optional asset is blocking the fight", System.nanoTime() < limit);
      Thread.sleep(5);
    }
  }

  private void run(int misses, boolean playerChange) throws Exception {
    try (var engine = new ReplayEngine(this)) {
      engine.playHistoryDeath(entry(recording(true),3000),243);
      var target = assets.get(5,TimeUnit.SECONDS);
      var r = new CacheRequest();
      r.revision = 243;
      r.maps = new CacheRequest.TerrainMap[0];
      var player = new CacheRequest.Look();
      player.morph = 1;
      r.looks = new CacheRequest.Look[]{player};
      var main = new CacheRequest.Pose();
      main.id = 0;
      main.look = 0;
      main.npc = main.seq = -1;
      main.observed = true;
      var crowd = new CacheRequest.Pose();
      crowd.id = ReplayScene.CROWD_MESH_START;
      crowd.look = crowd.seq = -1;
      crowd.npc = 2;
      crowd.observed = true;
      if (playerChange) {
        var changed = new CacheRequest.Look();
        changed.morph = 2;
        r.looks = new CacheRequest.Look[]{player,changed};
        crowd.id = 1;
        crowd.look = 1;
        crowd.npc = -1;
      }
      r.poses = new CacheRequest.Pose[]{main,crowd};
      r.effects = new CacheRequest.Effect[0];
      r.hitsplats = new int[0];
      r.overhead_sprites = new int[0][];
      load(new AssetJob(client(misses), target, r));
      assertEquals("rendered", result.get(3, TimeUnit.SECONDS));
    }
  }

  @Test public void unavailableSpectatorCannotBlockTheMainCharacter() throws Exception {
    run(Integer.MAX_VALUE, false);
    assertTrue(attempts > 1 && attempts < 20);
  }

  @Test public void spectatorStillLoadsAfterTwoCacheMisses() throws Exception {
    run(2, false);
    assertEquals(3, attempts);
  }

  @Test public void brokenSpectatorDoesNotAbortPlayerLoading() throws Exception {
    run(-1, false);
    assertEquals(1, attempts);
  }

  @Test public void oneMissingOutfitCannotBlockAllTheWorkingOnes() throws Exception {
    run(Integer.MAX_VALUE, true);
    assertTrue(attempts > 1);
  }
}
