package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

/** The attacker's client owns the whole timeline. A message confirms the kill, never a hitsplat. */
public class ReplayPkTimingTest {
  private static final int DEATH = ReplayFixture.DEATH;
  private static final int TARGET = 25;

  private static KillCamRuntime.Sample attacker(int time) {
    var s = ReplayFixture.pkSample(time,243);
    s.rich = true;
    s.name = "Clip Tester";
    s.state.shot = null;
    s.state.npc = null;
    s.state.hit = null;
    s.levels = Replay12Test.stats(42, time <= DEATH ? 98 : 90, 1920);
    if (time == DEATH-9500 || time == DEATH-400 || time == DEATH) {
      s.state.hit = new int[] {0, time == DEATH ? 37 : 8};
      s.state.hitPlayer = TARGET;
    }
    if (time == DEATH-600)
      s.crowdShot = new ReplayCrowd.Shot(0, 91, 0, 520, 3223,3218,3225,3220,"Mega Hard").tracking(TARGET);
    return s;
  }

  static ReplayClip pk(int lag, boolean actorDied) {
    ReplayRecorder main = new ReplayRecorder();
    for (int t = 0; t <= DEATH+lag; t+=100) {
      var s = attacker(t);
      if (t == DEATH && actorDied) s.fallenOpponent = "mega hard";
      assertFalse(main.sample(t,s));
      if (t == DEATH-400) {
        var block = attacker(t);
        block.state.hit = new int[]{0,0};
        main.sample(t,block);
        var incoming = attacker(t);
        incoming.state.hit = new int[]{0,13};
        incoming.state.hitPlayer = -1;
        main.sample(t,incoming);
      }
    }
    assertNull(main.finish(DEATH+lag));
    var announcement = attacker(DEATH+lag);
    announcement.pkVictimTotalLevel = 1676;
    announcement.state.hit = null;
    announcement.state.hitPlayer = -1;
    assertNull(main.forkForPk(DEATH+lag,announcement,"Bystander"));
    var pk = main.forkForPk(DEATH+lag,announcement,"Mega Hard");
    assertNotNull(pk);
    for (int t = DEATH+lag+100; t <= DEATH+4000; t += 100) pk.sample(t,attacker(t));
    assertNull(pk.finish(DEATH+3999));
    ReplayClip clip = pk.finish(DEATH+4000);
    assertNotNull(clip);
    assertEquals(1676,clip.archiveTotalLevel);
    assertNull(clip.bank);
    assertNull(pk.finish(DEATH+4001));
    return clip;
  }

  private static void verify(ReplayClip clip, int target) {
    assertEquals(10_000,clip.eventTime());
    assertEquals(14_000,clip.duration);
    assertEquals(0,clip.frames.get(0).time);
    assertEquals(14_000,clip.frames.get(clip.frames.size()-1).time);
    assertEquals(42,clip.frames.get(clip.frameAt(10_000)).state.hp);
    assertEquals(4,clip.frames.stream().filter(f->f.state.hitPlayer==target).count());
    assertEquals(1,clip.frames.stream().filter(f->f.state.hitPlayer==target && f.time==500).count());
    assertEquals(1,clip.frames.stream().filter(f->f.state.hitPlayer==target && f.time==10_000 && f.state.hit[1]==37).count());
    assertEquals(1,clip.frames.stream().filter(f->f.state.hitPlayer==-1 && f.state.hit!=null && f.state.hit[1]==13).count());
    assertEquals(1,clip.frames.stream().filter(f->f.state.hitPlayer==target && f.state.hit[1]==0).count());
    assertEquals(98,clip.levels.at(10_000).current(0));
    assertEquals(90,clip.levels.at(10_100).current(0));
    var shot = clip.crowd.shots.get(0);
    assertEquals(target, shot.target);
    assertEquals(600,new ReplayImpacts(clip).duration(shot,shot.time,shot.duration));
  }

  @Test public void delayedAnnouncementKeepsEarlyCombatAndCorrectHitRecipients() throws Exception {
    for (int delay : new int[]{0,1200,3000}) {
      var original = pk(delay,delay!=0);
      verify(ReplayCodec.decode(ReplayCodec.encodePrivate(original)),TARGET);
      for (int ceiling : new int[]{20480,80000}) {
        byte[] sent = BattleReplayTest.send(original,ceiling);
        var received = ReplayCodec.decode(sent);
        assertTrue(ReplayCodec.validRelayPayload(received));
        verify(received,0);
        byte[] legacy = ReplayCodec.previousTrack(sent);
        var old = ReplayCodec.decode(legacy);
        assertTrue(ReplayCodec.validRelayPayload(old));
        assertEquals(7_000,old.eventTime());
        assertEquals(11_000,old.frames.get(old.frames.size()-1).time);
        assertEquals(1,old.frames.stream().filter(f-> f.state.hit!=null).count());
        assertEquals(1,old.frames.stream().filter(f-> f.time==6600 && f.state.hit!=null && f.state.hit[1]==13).count());
        assertArrayEquals(legacy, ReplayCodec.previousTrack(legacy));
        assertArrayEquals(sent,BattleReplayTest.send(original,ceiling));
        System.out.printf("PK delay=%d actor=%d new=%d old=%d%n",delay,received.eventTime(),sent.length,legacy.length);
      }
    }
  }

  @Test public void fourSecondsOfPostRollAndTenOfLeadInForAllWorlds() throws Exception {
    for(int kind : new int[]{ReplayDetails.HCW, ReplayDetails.HCIM, ReplayDetails.HCGIM}) {
      var recorder = new ReplayRecorder();
      for(int time=0;time<=DEATH+4000;time+=100) {
        var sample=ReplayFixture.sample(time,243);
        sample.kind=kind;
        sample.hcw=kind==ReplayDetails.HCW;
        sample.rich=true;
        recorder.sample(time,sample);
      }
      recorder.confirm(DEATH+1000,DEATH);
      assertNull(recorder.finish(DEATH+3999));
      var capture=recorder.finish(DEATH+4000);
      assertNotNull(capture);
      byte[] data=BattleReplayTest.send(capture,80000);
      for(byte[] bytes : new byte[][]{data,ReplayCodec.encodePrivate(capture)}) {
        var c=ReplayCodec.decode(bytes);
        assertEquals(kind,c.kind);
        assertEquals(10_000,c.eventTime());
        assertEquals(0,c.frames.get(0).time);
        assertEquals(14_000,c.frames.get(c.frames.size()-1).time);
        assertTrue(c.frames.get(c.frameAt(9_999)).state.hp>0);
        assertEquals(0,c.frames.get(c.frameAt(10_000)).state.hp);
      }
    }
    for(var demo:ReplayDemo.values()) assertEquals(7000,demo.load(243).eventTime());
  }

  @Test public void noOtherPlayerDamageCanLeakOntoTheRecorderOrAnUnrelatedActor() throws Exception {
    var source = pk(1200,true);
    var filtered = ReplayCodec.decode(ReplayCodec.encodeForRelay(source,false,20480,true));
    assertEquals(1,filtered.frames.stream().filter(f->f.state.hit!=null).count());
    assertTrue(filtered.frames.stream().allMatch(f->f.state.hitPlayer<0));
    var f=source.frames.stream().filter(frame->frame.state.hitPlayer==TARGET).findFirst().orElseThrow();
    f.state.hitPlayer = 999;
    assertThrows(IOException.class,()->ReplayCodec.encodePrivate(source));
    f.state.hitPlayer = TARGET;
    f.state.hit = new int[]{1,17};
    assertThrows(IOException.class,()->ReplayCodec.encodePrivate(source));
  }

  @Test public void aNewOpponentCanTakeAHitBetweenRosterTicksAndOverflowCannotLoseTheDeath() throws Exception {
    var rec = new ReplayRecorder();
    for(int time=0;time<=DEATH+4000;time+=100) {
      var s=ReplayFixture.sample(time,243);
      s.name="Clip Tester";
      s.rich=true;
      s.crowd=new ReplayCrowd.Observation[]{
          new ReplayCrowd.Observation(10,-1,s.look,s.state.actor)};
      rec.sample(time,s);
      if (time==DEATH-500) {
        var splat=attacker(time+40);
        splat.state.hitPlayer=TARGET;
        splat.state.hit=new int[]{0,18};
        rec.sample(time+40,splat);
        var missing=attacker(time+60);
        missing.state.hitPlayer=65532;
        missing.state.hit=new int[]{0,42};
        rec.sample(time+60,missing);
      }
    }
    rec.confirm(DEATH,DEATH);
    var saved = ReplayCodec.decode(ReplayCodec.encodePrivate(rec.finish(DEATH+4000)));
    assertEquals(TARGET,saved.frames.get(saved.frameAt(9540)).state.hitPlayer);
    assertNull(saved.frames.get(saved.frameAt(9560)).state.hit);
    assertEquals(0,saved.frames.get(saved.frameAt(10000)).state.hp);
  }

  @Test public void drawsTheLethalSplatAtTheVictimAndExpiresOnSeek() throws Exception {
    var clip=ReplayCodec.decode(BattleReplayTest.send(pk(1200,true),80000));
    var scene=new ReplayScene(clip);
    var style=new ReplaySprites.Style();
    style.cycles=70;
    style.format="%1";
    style.sprites=new int[]{-1,-1,-1,-1};
    style.font=494;
    style.color=0x187ace;
    style.fade=-1;
    scene.hitsplats.put(ReplaySprites.DAMAGE_ME,style);
    for (char c : new char[]{'3','7'})
      scene.sprites.put(0x40000000 | style.font<<8 | c, new ReplayDecoration.Sprite(1,1,0,0,1,new int[]{1}));
    var raster=new ReplayRaster();
    var playback=new ReplayPlayback(clip,0);
    for(int time : new int[]{10000,12000,10000}) {
      scene.renderPixels(raster,1,time,playback);
      long pixels=Arrays.stream(raster.rgb).filter(p->p==style.color).count();
      if(time==12000) {
        assertEquals(0,pixels);
        continue;
      }
      var xy=raster.project((3225-clip.origin.x+ReplayGround.RADIUS+.5f)*128,
          (3220-clip.origin.y+ReplayGround.RADIUS+.5f)*128,145);
      int pos=((int)xy[1]-9)*ReplayRaster.WIDTH+(int)xy[0];
      assertEquals(style.color,raster.rgb[pos-1]);
      assertEquals(style.color,raster.rgb[pos]);
      assertEquals(3,pixels); // "37" on the opponent, "3" from the separate incoming "13" on us.
    }
  }
}
