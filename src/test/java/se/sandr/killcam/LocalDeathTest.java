package se.sandr.killcam;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class LocalDeathTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final int DEATH = ReplayFixture.DEATH;

  private static KillCamRuntime.Sample cave(int t) {
    var s = ReplayFixture.sample(t,243);
    s.name = "Dextiz";
    s.devCapture = s.rich = true;
    s.hcw = s.death = false;
    s.state.actor.x = 3246;
    s.state.actor.y = 10165;
    s.state.hp = 10;
    s.state.npc = null;
    s.levels = Replay12Test.stats(10,80,1920);
    var slots = new ReplayItems.Stack[ReplayItems.CAPACITY];
    slots[2] = new ReplayItems.Stack(995,452);
    s.items = new ReplayItems(slots,null);
    s.loot = List.of(new ReplayLoot.Stack(3245,10165,995,10));
    return s;
  }

  private static KillCamRuntime.Sample respawn(int t) {
    var s = cave(t);
    s.state.actor.x = 3221;
    s.state.actor.y = 3218;
    s.state.hp = 80;
    s.levels = Replay12Test.stats(80,80,1920);
    s.loot = List.of();
    s.items = null;
    return s;
  }

  private static ReplayRecorder rolling() {
    var r = new ReplayRecorder();
    for (int t=0;t<=DEATH;t+=100) r.sample(t,cave(t));
    return r;
  }

  private static KillCamRuntime.Sample observed(int t,int hp,boolean death) {
    var s=cave(t);
    s.state.hp=hp;
    s.death=death;
    return s;
  }
  private static ReplayRecorder savedAtZero(){
    var r=rolling();
    assertTrue(r.sample(DEATH,observed(DEATH,0,true)));
    r.sample(DEATH+3999,observed(DEATH+3999,0,false));
    var complete=r.finish(DEATH+4000);
    assertNotNull(complete);
    assertEquals(0,complete.availableFrom);
    return r;
  }

  @Test public void delayedActorChatAndLoadingAfterThePostRollAreOneLife() {
    for (int delay:new int[]{4224,5200,7200,11900}) {
      for (boolean duringLoad:new boolean[]{false,true}) {
        var r=savedAtZero();
        int now=DEATH+delay;
        r.sample(now-159,observed(now-159,0,false));
        if (duringLoad) {
          r.loading(now-12);
          assertFalse(r.localDeath(now,300,null));
        } else {
          assertFalse(r.sample(now,observed(now,0,true)));
          r.loading(now+100);
        }
        r.sample(now+348,respawn(now+348));
        var late=respawn(now+395);late.death=true;
        assertFalse(r.sample(now+395,late));
        assertFalse(r.localDeath(now+416,300,"Dextiz"));
        assertFalse(r.recordingEvent());
        assertNull(r.finish(now+5000));
      }
    }
  }

  @Test public void aRealHpRecoveryFollowedByAnotherFatalHitStillRecords() {
    var r=savedAtZero();
    int now=DEATH+4100;
    r.sample(now,observed(now,80,false));
    r.sample(now+600,observed(now+600,5,false));
    assertTrue(r.sample(now+1200,observed(now+1200,0,true)));
    var second=r.finish(now+5200);
    assertNotNull(second);
    assertEquals(8800,second.availableFrom);
    assertNull(r.finish(now+9000));
  }

  @Test public void genuineActorDeathWithoutZeroAndManualCommandRemainPossible() {
    var r=savedAtZero();
    int now=DEATH+5100;
    r.sample(now,observed(now,80,false));
    var command=observed(now+50,80,false);command.test=true;
    assertTrue(r.sample(now+50,command));
    assertNotNull(r.finish(now+4050));
    r.sample(now+6000,observed(now+6000,12,false));
    assertTrue(r.sample(now+6750,observed(now+6750,12,true)));
    assertNotNull(r.finish(now+10750));
    r.reset();
    assertTrue(r.sample(now+11000,observed(now+11000,0,true)));
  }

  @Test public void aMapLoadOnlySignalIsDeduplicatedAcrossItsOwnSave() {
    var r=rolling();
    r.loading(DEATH+1);assertTrue(r.localDeath(DEATH+5,300,"Dextiz"));
    r.sample(DEATH+400,respawn(DEATH+400));
    assertNotNull(r.finish(DEATH+4000));
    r.sample(DEATH+4050,respawn(DEATH+4050));
    assertFalse(r.localDeath(DEATH+4224,300,"Dextiz"));
    assertNull(r.finish(DEATH+9000));
  }

  @Test public void aLateChatWithPositiveHpCanNeverReplaceTheFightButAnotherFallCan() {
    var r=savedAtZero();
    r.sample(DEATH+4200,observed(DEATH+4200,99,false));
    var oldChat=observed(DEATH+7900,99,true);
    oldChat.devChatDeath=true;
    assertFalse(r.sample(DEATH+7900,oldChat));
    assertFalse(r.recordingEvent());
    assertTrue(r.sample(DEATH+8020,observed(DEATH+8020,0,true)));
    assertNotNull(r.finish(DEATH+12020));
  }

  @Test public void previousDeathCannotBlockDifferentWorldOrPlayer() {
    for (boolean changeWorld:new boolean[]{false,true}){
      var r=savedAtZero();
      var other=observed(DEATH+4224,0,true);
      if(changeWorld)other.world++;else other.name="Other";
      assertTrue(r.sample(DEATH+4224,other));
      assertNotNull(r.finish(DEATH+8224));
    }
  }

  private static void verify(ReplayClip clip) throws Exception {
    assertTrue(clip.devDeath);
    var copy = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertTrue(copy.normalWorld && copy.test);
    assertFalse(ReplayCodec.eligibleForRelay(copy));
    assertThrows(java.io.IOException.class,()->ReplayCodec.encodeForRelay(copy,true,20480,true));
    assertEquals(10165,copy.origin.y);
    assertEquals(0,copy.availableFrom);
    assertEquals(0,copy.frames.get(copy.frameAt(10_000)).state.hp);
    assertEquals(0,copy.levels.at(10_000).current(1));
    assertEquals(452,copy.items.inventory[2].quantity);
    assertEquals(1,copy.loot.drops.size());
    assertTrue(copy.loot.drops.get(0).visible(6800));
    assertFalse(copy.loot.drops.get(0).visible(13500));
    assertEquals(1,copy.sceneChanges.size());
    assertEquals(3218,copy.sceneChanges.get(0).y);
    assertEquals(80,copy.frames.get(copy.frameAt(14000)).state.hp);
  }

  @Test public void delayedMessageDuringLoadingOrAfterRespawnUsesCave() throws Exception {
    for (boolean after : new boolean[]{true,false}) {
      var r = rolling();
      r.loading(DEATH+2);
      if (after) {
        r.sample(DEATH+800,respawn(DEATH+800));
        var s = respawn(DEATH+900);
        s.death = true;
        assertTrue(r.sample(DEATH+900,s));
      } else {
        assertTrue(r.localDeath(DEATH+400,300,null));
      }
      assertFalse(r.localDeath(DEATH+910,300,"Dextiz"));
      r.sample(DEATH+1500,respawn(DEATH+1500));
      assertNull(r.finish(DEATH+3999));
      verify(r.finish(DEATH+4000));
      assertNull(r.finish(DEATH+9000));
    }
  }

  @Test public void realDeathTakesPriorityAndStatActorChatCreateOnlyOneDeath() throws Exception {
    ReplayRecorder r = new ReplayRecorder();
    for (int t=0;t<DEATH;t+=100) {
      var s = cave(t);
      s.test = t == DEATH-1600;
      r.sample(t,s);
    }
    for (int i=0;i<3;i++) {
      var s = cave(DEATH+i);
      s.death = true;
      s.state.hp = 0;
      assertEquals(i==0,r.sample(DEATH+i,s));
    }
    r.loading(DEATH+1200);
    r.sample(DEATH+2450,respawn(DEATH+2450));
    verify(r.finish(DEATH+4000));
    assertNull(r.finish(DEATH+15000));
  }

  @Test public void noFalseMarkerOnTeleportLogoutHopOtherAccountOrProduction() {
    var r = rolling();
    r.loading(DEATH+10);
    assertFalse(r.localDeath(DEATH+30,301,null));
    assertFalse(r.localDeath(DEATH+30,300,"Other"));
    assertFalse(r.localDeath(DEATH+3500,300,"Dextiz"));
    r.sample(DEATH+3800,respawn(DEATH+3800));
    assertNull(r.finish(DEATH+14000));
    for (int i=0;i<2;i++) {
      r = rolling();
      r.loading(DEATH+10);
      if (i==0) r.reset(); else r.leave(DEATH+20);
      assertFalse(r.localDeath(DEATH+100,300,null));
    }
    r = new ReplayRecorder();
    var live = cave(DEATH);
    live.devCapture = false;
    live.death = true;
    assertFalse(r.sample(DEATH,live));
    assertFalse(r.localDeath(DEATH+10,300,"Dextiz"));
    assertNull(r.finish(DEATH+4000));
  }

  @Test public void automaticLocalStarSurvivesFreshStoreEvenWithNotificationsOff() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
    var favorites = new FavoriteReplays(()->root);
    var saved = new LinkedBlockingQueue<FavoriteReplays.Entry>();
    try (var engine = new ReplayEngine(new PackedFrames.Listener() {
      public void loadAssets(ReplayEngine.Assets assets,CacheRequest r,ReplayClip c) {}
      public void open(int id,ReplayClip clip,boolean cached) {}
      public void end() {}
      public void frame(byte[] frame) {}
      public void notice(String notice) {}
      public void death() {}
      public void ownDeathSaved(FavoriteReplays.Entry entry) { saved.add(entry); }
    },true)) {
      engine.setRelayMode(null,null,false,favorites);
      engine.filters(0,3000);
      engine.setClientRevision(243);
      long start = KillCamRuntime.now();
      for (int t=0;t<=DEATH;t+=100) assertTrue(engine.observe(start+t,cave(t),null));
      engine.leave(start+DEATH+10,true);
      engine.localDeath(start+DEATH+100,300,null);
      engine.localDeath(start+DEATH+200,300,"Dextiz");
      engine.observe(start+DEATH+1800,respawn(DEATH+1800),null);
      engine.pulse(start+DEATH+7001);
      var entry = saved.poll(5,TimeUnit.SECONDS);
      assertNotNull(entry);
      assertFalse(engine.canShare(entry));
      assertFalse(engine.automaticSharing());
    }
    var reopened = new FavoriteReplays(()->root);
    var rows = reopened.load();
    assertEquals(1,rows.size());
    assertTrue(rows.get(0).starred);
    assertFalse(rows.get(0).shareable());
    var clip = reopened.open(rows.get(0));
    assertTrue(clip.test);
    assertEquals(10165,clip.origin.y);
    assertEquals(3218,clip.sceneChanges.get(0).y);
    assertFalse(ReplayCodec.eligibleForRelay(clip));
  }
}
