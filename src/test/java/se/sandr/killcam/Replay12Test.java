package se.sandr.killcam;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.runelite.api.vars.AccountType;
import org.junit.Test;
import static org.junit.Assert.*;

public class Replay12Test {
  static ReplayLevels.State stats(int hp, int attack, int total) {
    byte[] data = new byte[48];
    Arrays.fill(data,(byte)80);
    data[1] = (byte)attack;
    data[3] = (byte)hp;
    data[25] = 9;
    return new ReplayLevels.State(data,total);
  }

  @Test public void capturesRolledSeedAndDeterministicSeeking() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int marker = ReplayFixture.DEATH;
    for (int time=0;time<=marker+ReplayClip.AFTER;time+=200) {
      var sample = ReplayFixture.sample(time,243);
      sample.hcw = false;
      sample.kind = ReplayDetails.HCIM;
      sample.rich = true;
      sample.levels = stats(time==marker ? 0 : time<marker ? 19 : 80,
          time<400 ? 72 : time<marker ? 115 : 80,time>marker?1921:1920);
      recorder.sample(time,sample);
    }
    assertNull(recorder.finish(marker+ReplayClip.AFTER));
    recorder.confirm(marker+ReplayClip.AFTER+10,marker);
    var clip = recorder.finish(marker+ReplayClip.AFTER+10);
    assertTrue(clip.isOwnDeath());
    byte[] encoded = ReplayCodec.encodePrivate(clip);
    var again = ReplayCodec.decode(encoded);
    assertTrue(again.normalWorld);
    assertEquals(ReplayDetails.HCIM,again.kind);
    assertEquals(115,again.levels.at(0).current(0));
    assertEquals(0,again.levels.at(10_000).current(1));
    assertEquals(80,again.levels.at(10_200).current(1));
    assertEquals(1921,again.levels.at(14000).total);
    assertEquals(19,again.levels.at(9_999).current(1));
    assertEquals(9,again.levels.at(9_999).current(12));
    assertEquals(80,again.levels.at(0).base(0));
    assertTrue(again.levels.encode().length<90);
    encoded[1]=7;
    assertThrows(java.io.IOException.class,()->ReplayCodec.decode(encoded));
    assertTrue(ReplayCodec.decode(ReplayCodec.encode(ReplayFixture.clip(243))).levels.empty());
  }

  @Test public void uncertainGroupDeathNeverBecomesShareable() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int t=0;t<=ReplayFixture.DEATH+ReplayClip.AFTER;t+=200) {
      var sample=ReplayFixture.sample(t,243);
      sample.hcw=false;
      sample.kind=ReplayDetails.HCGIM;
      sample.rich=true;
      recorder.sample(t,sample);
    }
    assertNull(recorder.finish(ReplayFixture.DEATH+ReplayClip.AFTER));
    var local=recorder.finish(ReplayFixture.DEATH+ReplayRecorder.CONFIRM_WINDOW+1);
    assertTrue(local.unconfirmed);
    var again=ReplayCodec.decode(ReplayCodec.encodePrivate(local));
    assertFalse(ReplayCodec.eligibleForRelay(again));
    assertThrows(java.io.IOException.class,()->ReplayUpload.prepare(again,1,1,null));
  }

  @Test public void groupTestMarkerCannotUpload() throws Exception {
    var clip=ReplayFixture.clip(243);
    clip.kind=ReplayDetails.HCGIM;
    clip.rich=clip.localMotion=clip.normalWorld=clip.test=true;
    clip.levels.observe(0,stats(50,101,1920));
    var decoded=ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(4,decoded.kind);
    assertTrue(decoded.test);
    assertFalse(ReplayCodec.eligibleForRelay(decoded));
    assertThrows(java.io.IOException.class,()->ReplayUpload.prepare(decoded,1,1,null));
  }

  @Test public void accountLossMustBelongToRecorder() {
    IronLoss iron = new IronLoss();
    iron.update("Local",301,AccountType.HARDCORE_IRONMAN,0,100);
    iron.update("Local",301,AccountType.IRONMAN,0,500);
    assertEquals(ReplayDetails.HCIM,iron.source("Local",301,510));
    assertEquals(-1,iron.ready(510));
    iron.marked(520);
    assertEquals(520,iron.ready(530));
    iron.reset();
    iron.update("Local",301,AccountType.HARDCORE_GROUP_IRONMAN,0,1000);
    iron.marked(2000);
    iron.update("Local",301,AccountType.HARDCORE_GROUP_IRONMAN,1,2100);
    iron.message("Another has lost a group life",2150);
    assertEquals(-1,iron.ready(2200));
    iron.message("You have lost a life for your group.",2250);
    assertEquals(2000,iron.ready(2300));
    iron.confirmed();
    iron.update("Local",301,AccountType.HARDCORE_GROUP_IRONMAN,1,2400);
    iron.marked(2500);
    iron.message("Your death cost the group its last life.",2550);
    iron.update("Local",301,AccountType.GROUP_IRONMAN,0,2600);
    assertEquals(2500,iron.ready(2700));
    iron.update("Other",301,AccountType.GROUP_IRONMAN,0,2800);
    assertEquals(-1,iron.ready(2850));
    assertEquals(0,iron.source("Local",301,2900));
  }

  static RecentDeaths.Death entry(int kind,int i) {
    var clip = new ReplayClip();
    clip.name = "Demo "+i;
    clip.kind = kind;
    clip.archiveTotalLevel = 1500;
    return new RecentDeaths.Death(new UUID(0,i),clip,new byte[]{(byte)i},10,5000,true);
  }

  @Test public void allEightFiltersAndCounter() {
    for(int mask=0; mask<8; mask++) {
      var inbox = new ReplayInbox();
      inbox.configure(mask,1500);
      for (int kind:new int[]{1,2,4}) {
        assertEquals((mask & kind)!=0,inbox.offer(entry(kind,kind)));
        assertFalse(inbox.offer(entry(kind,kind)));
      }
      assertEquals(Integer.bitCount(mask),inbox.count());
      inbox.configure(7,1501);
      assertEquals(0,inbox.count());
    }
  }

  @Test public void devTestToCameraToFirstFrame() throws Exception {
    var received = new java.util.concurrent.LinkedBlockingQueue<RecentDeaths.Death>();
    var frame = new java.util.concurrent.CountDownLatch(1);
    var opened = new AtomicReference<ReplayClip>();
    var listener = new ReplayEngine.Listener() {
      public void newDeath(RecentDeaths.Death entry) { received.offer(entry); }
      public void open(int id,ReplayClip clip,boolean cached) { opened.set(clip); }
      public void loadAssets(ReplayEngine.Assets assets,CacheRequest request,ReplayClip clip) {
        ReplayFixture.loadPlayer(assets);
        assets.ready();
      }
      public void frame(ReplayRaster data) { frame.countDown(); }
      public void end() {}
      public void notice(String notice) {}
      public void death() {}
    };
    try (var engine=new ReplayEngine(listener,true)) {
      engine.filters(7,0);
      engine.setClientRevision(243);
      long start=KillCamRuntime.now()-ReplayFixture.DEATH-ReplayClip.AFTER;
      for(int t=0;t<=ReplayFixture.DEATH+ReplayClip.AFTER;t+=200) {
        var sample=ReplayFixture.sample(t,243);
        sample.hcw=sample.death=false;
        sample.test=t==ReplayFixture.DEATH;
        sample.kind=sample.test?ReplayDetails.HCGIM:ReplayDetails.HCW;
        sample.devCapture=sample.rich=true;
        sample.levels=stats(63,107,1920);
        assertTrue(engine.observe(start+t,sample));
      }
      var death=received.poll(6,java.util.concurrent.TimeUnit.SECONDS);
      assertNotNull(death);
      assertNull(opened.get());
      assertEquals(1,engine.inbox.count());
      assertEquals(4,death.kind);
      assertFalse(ReplayCodec.eligibleForRelay(ReplayCodec.decode(death.data)));
      engine.playRecentDeath(engine.inbox.first());
      assertTrue(frame.await(6,java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(107,opened.get().levels.at(10_000).current(0));
      long deadline=System.nanoTime()+1000000000L;
      while(engine.inbox.count()>0 && System.nanoTime()<deadline) Thread.sleep(5);
      assertEquals(0,engine.inbox.count());
    }
  }

  @Test public void cameraMatchesItemTabFrameAndClickTarget() {
    var inbox = new ReplayInbox();
    var camera = new ReplayCamera(inbox,id -> {},null,p -> {});
    inbox.offer(entry(1,1));
    camera.enabled(true);
    int size = ReplayItemPanel.TAB_SIZE;
    var surface = new BufferedImage(600,80,BufferedImage.TYPE_INT_ARGB);
    var g = surface.createGraphics();
    try {
      int x = 600-276, y = 12;
      for (boolean hovered : new boolean[]{false,true}) {
        camera.paint(g,surface.getRaster().getBounds(),null,hovered ? new Point(x+10,y+10) : null);
        ReplayItemPanel.tab(g,new java.awt.Rectangle(0,0,size,size),null,false,hovered,"");
        for (int i=0;i<size;i++) for (int j=0;j<size;j++)
          if (Math.min(Math.min(i,j),Math.min(size-i-1,size-j-1)) < 4)
            assertEquals(surface.getRGB(i,j),surface.getRGB(x+i,y+j));
      }
      assertTrue(camera.contains(new Point(x,y)));
      assertTrue(camera.contains(new Point(x+size-1,y+size-1)));
      assertFalse(camera.contains(new Point(x+size,y)));
      assertFalse(camera.contains(new Point(x,y+size)));
      inbox.offer(entry(1,2));
      camera.paint(g,surface.getRaster().getBounds(),null,null);
      boolean yellow = false;
      for (int i=x+size/2;i<x+size;i++) for (int j=y;j<y+14;j++)
        if (surface.getRGB(i,j)==java.awt.Color.YELLOW.getRGB()) yellow = true;
      assertTrue(yellow);
    } finally { g.dispose(); }
  }

  @Test public void cameraConsumesOnlyVisibleClicksAndAcknowledgesOnSuccess() {
    var queue=new ReplayInbox();
    AtomicReference<UUID> requested=new AtomicReference<>();
    var camera=new ReplayCamera(queue,requested::set,null,q -> {});
    var surface=new BufferedImage(600,380,BufferedImage.TYPE_INT_ARGB);
    var g=surface.createGraphics();
    Point p=new Point(334,20);
    camera.enabled(true);
    camera.paint(g,surface.getRaster().getBounds(),null,null);
    assertFalse(camera.contains(p));
    var first = entry(1,1);
    queue.offer(first);
    queue.offer(entry(1,2));
    camera.paint(g,surface.getRaster().getBounds(),null,null);
    assertTrue(camera.contains(p));
    camera.press(p,false);
    camera.release(p,false);
    assertEquals(first.id,requested.get());
    assertEquals(2,queue.count());
    queue.played(first.id,new ReplayClip());
    assertEquals(1,queue.count());
    camera.press(p,false);
    camera.release(p,true);
    assertFalse(camera.contains(p));
    queue.offer(entry(1,3));
    queue.expire(5000);
    assertFalse(camera.visible());
    queue.offer(entry(1,4));
    queue.clear();
    assertFalse(camera.visible());
    g.dispose();
  }
}
