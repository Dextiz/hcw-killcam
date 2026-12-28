package se.sandr.killcam;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.api.ItemLayer;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileItem;
import net.runelite.api.WorldView;
import org.junit.Test;
import se.sandr.killcam.cache.definitions.ItemDefinition;
import static org.junit.Assert.*;

public class ReplayLootTest {
  private static final int CENTER = ReplayLoot.RADIUS * (ReplayLoot.SIDE + 1);

  private static <T> T stub(Class<T> type, Map<String, Object> values) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> values.get(method.getName())));
  }

  private static TileItem coins(int n) { return stub(TileItem.class,Map.of("getId",995,"getQuantity",n)); }

  @Test public void lootOutsideTheRecordingCannotDisplaceItemsInsideTheSquare() throws Exception {
    var capture = new ReplayLootCapture();
    var layer = stub(ItemLayer.class, Map.of());
    var tile = stub(Tile.class, Map.of("getItemLayer", layer, "getGroundItems", List.of(coins(2))));
    var tiles = new Tile[1][104][104];
    for (var row : tiles[0]) java.util.Arrays.fill(row, tile);
    var scene = stub(Scene.class, Map.of("getTiles", tiles));
    var view = stub(WorldView.class, Map.of("getScene", scene, "getBaseX", 3168, "getBaseY", 3168));
    var sample = capture.sample(view, 0, 3232, 3232);
    assertEquals(ReplayLoot.MAX, sample.size());
    assertSame(sample, capture.sample(view, 0, 3232, 3232));
    var clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, 0, 3232, 3232, null);
    clip.rich = clip.localMotion = true;
    new ReplayLoot.Recorder().observe(clip, 100, sample);
    clip.loot.finish();
    assertEquals(59 * 59, clip.loot.drops.size());
    var wire = ReplaySceneTransferTest.upload(clip, true, true);
    var remote = RealViewPacket.forUpload(wire, true, true).publicClip();
    assertEquals(59 * 59, remote.loot.drops.size());
    var seen = new java.util.BitSet();
    for (var drop : remote.loot.drops) {
      assertEquals(2, drop.amount);
      seen.set(drop.tile);
    }
    assertEquals(3481, seen.nextClearBit(0));
    var moved = capture.sample(view, 0, 3200, 3200);
    assertTrue(moved.stream().anyMatch(p -> p.x == 3171 && p.y == 3171));
    assertFalse(moved.stream().anyMatch(p -> p.x == 3261 && p.y == 3261));
  }

  @Test public void initialPileChangesAndRemovalOnlyReadDirtyTile() {
    var capture = new ReplayLootCapture();
    var items = new ArrayList<TileItem>();
    items.add(coins(Integer.MAX_VALUE));
    items.add(coins(8));
    for (int id = 100; id < 106; id++) items.add(stub(TileItem.class,Map.of("getId",id,"getQuantity",1)));
    Tile[][][] tiles = new Tile[2][4][4];
    AtomicInteger reads = new AtomicInteger();
    ItemLayer layer = stub(ItemLayer.class, Map.of());
    Tile tile = (Tile)Proxy.newProxyInstance(Tile.class.getClassLoader(), new Class<?>[]{Tile.class},
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getItemLayer": return layer;
            case "getGroundItems": reads.incrementAndGet(); return items;
            case "getSceneLocation": return new net.runelite.api.Point(1,2);
            default: return null;
          }
        });
    tiles[0][1][2] = tile;
    Scene scene = stub(Scene.class,Map.of("getTiles",tiles));
    WorldView view = stub(WorldView.class,Map.of("getScene",scene,"getBaseX",3222,"getBaseY",3216));
    var first = capture.sample(view,0);
    assertEquals(7, first.size());
    assertEquals(3223, first.get(0).x);
    assertEquals(3218, first.get(0).y);
    assertEquals(2147483655L, first.get(0).amount);
    for (int i = 0; i < 700; i++) assertSame(first, capture.sample(view,0));
    assertEquals(1,reads.get());
    items.clear();
    items.add(coins(12));
    capture.changed(tile);
    capture.changed(tile);
    assertTrue(capture.dirty());
    assertEquals(12,capture.sample(view,0).get(0).amount);
    assertEquals(2,reads.get());
    assertFalse(capture.dirty());
    assertEquals(2147483655L,first.get(0).amount);
    tiles[0][1][2] = null;
    capture.changed(tile);
    assertTrue(capture.sample(view,0).isEmpty());
    tiles[0][1][2] = tile;
    capture.changed(tile);
    assertEquals(1,capture.sample(view,0).size());
    assertTrue(capture.sample(view,1).isEmpty());
    capture.reset();
    assertEquals(1,capture.sample(view,0).size());
  }

  private static ReplayClip recording(boolean loot) {
    var recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    var start = List.of(new ReplayLoot.Stack(3223,3218,995,4), new ReplayLoot.Stack(3244,3218,1,1));
    var more = List.of(new ReplayLoot.Stack(3223,3218,995,27985),new ReplayLoot.Stack(3223,3218,4151,1),
        new ReplayLoot.Stack(3203,3238,560,8));
    for (int t = 0; t <= death + ReplayClip.AFTER; t += 100) {
      var s = ReplayFixture.sample(t,243);
      s.rich = true;
      if (loot) s.loot = t < death ? start : t < death + 2000 ? more : List.of();
      recorder.sample(t,s);
    }
    recorder.confirm(death+ReplayClip.AFTER+100,death);
    return recorder.finish(death+ReplayClip.AFTER+100);
  }

  @Test public void seekBackAndForthAndRoundTripWithoutChangingOldPayloads() throws Exception {
    ReplayClip empty = recording(false);
    byte[] before = ReplayCodec.encodePrivate(empty);
    assertArrayEquals(ReplayCodec.encode(empty),before);
    ReplayClip clip = recording(true);
    byte[] bytes = ReplayCodec.encodePrivate(clip);
    System.out.println("Ground items: base=" + before.length + " four intervals=" + bytes.length);
    assertArrayEquals(before,ReplayDetails.inner(bytes));
    var drops = ReplayCodec.decode(bytes).loot.drops;
    assertEquals(4,drops.size());
    assertEquals(4,drops.get(0).amount);
    assertEquals(CENTER,drops.get(0).tile);
    assertTrue(drops.get(0).visible(0));
    assertFalse(drops.get(0).visible(10_000));
    assertEquals(27985,drops.get(1).amount);
    assertTrue(drops.get(1).visible(10_000));
    assertEquals(4151,drops.get(2).id);
    assertEquals(40,drops.get(3).wireTile());
    assertFalse(drops.get(3).visible(12_000));
    assertTrue(drops.get(3).visible(11_999));
    assertTrue(drops.get(0).visible(9_999));
    assertTrue(clip.loot.encode(10).length == 0);
    assertArrayEquals(before,new ReplayDetails(clip).wrap(before,false,before.length));
    bytes[4] = 127;
    assertThrows(IOException.class, () -> ReplayCodec.decode(bytes));
  }

  @Test public void noGhostsWhenTwoScenesUseSameTileOrEventsShareATimestamp() throws Exception {
    var clip = ReplayFixture.clip(243);
    clip.sceneChanges.add(new ReplayClip.Location(8100,1,3223,3218,null));
    ReplayLoot.Recorder r = new ReplayLoot.Recorder();
    var bag = List.of(new ReplayLoot.Stack(3223,3218,995,5));
    r.observe(clip,0,bag);
    r.observe(clip,8100,List.of());
    r.observe(clip,8100,List.of(new ReplayLoot.Stack(3223,3218,995,99)));
    r.observe(clip,8100,bag);
    clip.loot.finish();
    assertEquals(2,clip.loot.drops.size());
    assertEquals(8100,clip.loot.drops.get(0).end);
    assertEquals(8100,clip.loot.drops.get(1).start);
    assertTrue(clip.loot.drops.get(1).visible(14000));
    byte[] bytes = clip.loot.encode(999);
    new ReplayLoot().read(ByteBuffer.wrap(bytes),clip);
    clip.loot.drops.get(0).end++;
    assertThrows(IOException.class, () -> new ReplayLoot().read(ByteBuffer.wrap(clip.loot.encode(999)),clip));
  }

  @Test public void fullSceneCompressesAndKeepsWholePilesInSmallBudget() throws Exception {
    var clip = ReplayFixture.clip(243);
    for (int i=0; i<41*41; i++) {
      clip.loot.drops.add(new ReplayLoot.Drop(ReplayLoot.sceneTile(i),995,2147483655L,0,8001));
      clip.loot.drops.add(new ReplayLoot.Drop(ReplayLoot.sceneTile(i),1,3,2000,14001));
    }
    clip.loot.finish();
    int full = 41*41*2;
    for (int limit : new int[]{65535,20480,500}) {
      byte[] data = clip.loot.encode(limit);
      assertTrue(data.length <= limit);
      var copy = new ReplayLoot();
      copy.read(ByteBuffer.wrap(data),clip);
      assertEquals(0, copy.drops.size() % 2);
      assertEquals(CENTER,copy.drops.get(0).tile);
      assertEquals(2147483655L,copy.drops.get(0).amount);
      if (limit == 65535) assertEquals(full,copy.drops.size());
      if (limit == 500) assertTrue(copy.drops.size()<full);
      System.out.println("Ground track limit="+limit+" bytes="+data.length+" included="+copy.drops.size()+"/"+full);
    }
  }

  @Test public void rightClickAtTheOuterEdgeDoesNotWrapIntoTheNextRow() {
    var targets = new ReplayTargets();
    int tile = ReplayLoot.SIDE * 12;
    var drop = new ReplayLoot.Drop(tile, 995, 1, 0, 1000);
    targets.loot.add(new ReplayLootView.Item(drop, "Coins", 995), tile, 30, 30);
    targets.actor(-1, "Bird", 12.5f, .5f);
    targets.pixels[100 * targets.width + 100] = targets.current;
    targets.actor(-1, "Owl", 11.5f, ReplayLoot.SIDE + .5f);
    targets.pixels[100 * targets.width + 200] = targets.current;
    var on = targets.menu(100, 100, targets.width, targets.height, null, 0, null);
    var off = targets.menu(200, 100, targets.width, targets.height, null, 0, null);
    assertTrue(on.rows.stream().anyMatch(row -> row.target.contains("Coins")));
    assertFalse(off.rows.stream().anyMatch(row -> row.target.contains("Coins")));
  }

  @Test public void busyFrameKeepsExamineForItemsThatDoNotFitAsLabels() {
    var targets = new ReplayTargets();
    var d = new ReplayLoot.Drop(CENTER,995,27985,0,14001);
    var item = new ReplayLootView.Item(d,"Coins",995);
    int stacks = 0;
    for (int tile=0;tile<1681;tile++) {
      for (int i=0;i<2;i++) {
        targets.loot.add(item,tile,14+17*(tile/41),4+10*(tile%41));
        stacks++;
      }
    }
    BufferedImage canvas = new BufferedImage(712,412,BufferedImage.TYPE_INT_ARGB);
    var g = canvas.createGraphics();
    try {
      long[] times = new long[100];
      for (int n=0;n<times.length;n++) {
        long start = System.nanoTime();
        targets.loot.paint(g,708,408);
        times[n] = System.nanoTime()-start;
      }
      java.util.Arrays.sort(times);
      System.out.println("Ground labels stress: stacks="+stacks+" p50-us="+times[49]/1000+" p95-us="+times[94]/1000);
      assertEquals(2,targets.menu(694,404,708,408,null,0,null).rows.size());
      targets.clear();
      assertNull(targets.menu(694,404,708,408,null,0,null));
    } finally {
      g.dispose();
    }
  }

  @Test public void cacheUsesQuantityVariantAndLabelsFollowPaintedFrame() throws Exception {
    ItemDefinition coins = new ItemDefinition();
    coins.countCo = new int[] {2,3,4,5,25,100,250,1000,10000,0};
    coins.countObj = new int[] {996,997,998,999,1000,1001,1002,1003,1004,0};
    assertEquals(995,SceneModels.pileVariant(995,1,coins));
    assertEquals(998,SceneModels.pileVariant(995,4,coins));
    assertEquals(1004,SceneModels.pileVariant(995,27985,coins));
    var clip = recording(true);
    var scene = new ReplayScene(clip);
    var request = scene.assets();
    scene.loot = request.loot.stream().map(d -> new ReplayLootView.Item(d, d.id == 995 ? "Coins" : "Whip",d.id))
        .toArray(ReplayLootView.Item[]::new);
    var raster = new ReplayRaster();
    var playback = new ReplayPlayback(clip,0);
    for (int t : new int[]{10010,12100,10010}) {
      scene.renderPixels(raster,1,t,playback);
      BufferedImage canvas = new BufferedImage(600,340,BufferedImage.TYPE_INT_ARGB);
      var g = canvas.createGraphics();
      raster.targets.loot.paint(g,596,336);
      g.dispose();
      var p = raster.project((ReplayGround.RADIUS + .5f)*128,(ReplayGround.RADIUS + .5f)*128,2);
      int x = Math.round(p[0]*596/708), y = Math.round(p[1]*336/408);
      ReplayMenu menu = raster.targets.menu(x,y-10,596,336,null,0,null);
      if (t==12100) {
        assertTrue(menu == null || menu.rows.stream().noneMatch(r -> r.target.contains("Coins")));
      } else {
        assertNotNull(menu);
        assertTrue(menu.rows.stream().anyMatch(r -> r.target.equals(" Coins (27,985)")));
        assertTrue(menu.rows.stream().anyMatch(r -> r.target.equals(" Whip")));
        int pixels = 0;
        for (int i=x-25;i<x+25;i++) for(int j=y-30;j<y;j++) if(canvas.getRGB(i,j)!=0) pixels++;
        assertTrue(pixels>15);
      }
    }
  }
}
