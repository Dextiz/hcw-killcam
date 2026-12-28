package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFixture.DEATH;

import java.util.Arrays;
import net.runelite.api.gameval.SpotanimID;
import org.junit.Test;

public class ReplayCombatDetailTest {
  private static final int START = DEATH - ReplayClip.BEFORE;

  private static KillCamRuntime.Sample sample(int time) {
    var s = ReplayFixture.sample(START + time,243);
    s.rich = true;
    s.state.npc = null;
    s.state.hit = null;
    s.state.shot = null;
    s.crowd = new ReplayCrowd.Observation[0];
    return s;
  }

  private static ReplayCrowd.Observation opponent(int t, int hp) {
    var a = ReplayFixture.pkSample(START + t,243).crowd[0];
    a.actor.playerBar = hp;
    return a;
  }

  private static ReplayClip finish(ReplayRecorder r) {
    assertTrue(r.confirm(DEATH + 4000, DEATH));
    var clip = r.finish(DEATH + 4000);
    assertNotNull(clip);
    return clip;
  }

  @Test public void loadingClearsTheOldRosterAndBarsBeforeRespawn() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 10000; t += 100) {
      var s = sample(t);
      s.crowd = new ReplayCrowd.Observation[]{opponent(t,12)};
      r.sample(START + t,s);
    }
    r.loading(DEATH + 50);
    for (int t = 11200; t <= 14000; t += 100) {
      var s = sample(t);
      s.state.hp = 50;
      s.state.actor.x = 3090;
      s.state.actor.y = 3246;
      r.sample(START + t,s);
    }
    var clip = finish(r);
    clip.killer = "mega hard";
    for (var bytes : new byte[][]{ReplayCodec.encodePrivate(clip),BattleReplayTest.send(clip,80000)}) {
      var c = ReplayCodec.decode(bytes);
      var raster = new ReplayRaster();
      var scene = new ReplayScene(c);
      scene.assets();
      var playback = new ReplayPlayback(c,0);
      for (int t : new int[]{10000,10800,11200,10800}) {
        scene.renderPixels(raster,1,t,playback);
        assertEquals(t != 10800, raster.targets.hasActors());
        int bars = (int)Arrays.stream(raster.rgb).filter(p -> p == 0xff00 || p == 0xff0000).count();
        assertEquals(t == 10000 ? 150 : 0, bars);
      }
    }
  }

  @Test public void staleFinishingDamageCannotUndoTheDeathMarker() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 14000; t += 100) {
      var s = sample(t);
      if (t == 10000) s.state.hp = 18;
      s.levels = Replay12Test.stats(s.state.hp,80,1920);
      r.sample(START+t,s);
      if (t == 10000) {
        var stale = sample(t+1);
        stale.death = false;
        stale.state.hp = 18;
        stale.state.hit = new int[]{0,18};
        stale.levels = s.levels;
        r.sample(START+t+1,stale);
      }
    }
    var original = finish(r);
    for (var bytes : new byte[][]{ReplayCodec.encodePrivate(original),BattleReplayTest.send(original,80000)}) {
      var c = ReplayCodec.decode(bytes);
      var frame = c.frames.get(c.frameAt(10001));
      assertEquals(0, frame.state.hp);
      assertEquals(18, frame.state.hit[1]);
      assertEquals(0, c.levels.at(10001).current(1));
    }
  }

  @Test public void equipmentChangeKeepsMovementButDoesNotBlendDifferentModels() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 14000; t += 100) {
      var s = sample(t);
      if (t == 3000 || t == 3100) {
        var m = opponent(t,12);
        m.actor.x = 3223;
        m.actor.y = 3219;
        m.actor.yaw = t == 3000 ? 0 : 128;
        m.actor.motion = new KillCamRuntime.MotionData(t == 3000 ? 48 : 88,64,-1,0,false);
        if (t == 3100) m.look.slots[3] = 2048+861;
        s.crowd = new ReplayCrowd.Observation[]{m};
      }
      r.sample(START + t,s);
    }
    var c = ReplayCodec.decode(ReplayCodec.encodePrivate(finish(r)));
    int i = c.crowd.frameAt(3000);
    var motion = new ReplayCrowdMotion(c);
    var a = motion.frames[i][0];
    var b = motion.frames[i+1][0];
    assertEquals(-1,b.previousIndex);
    assertEquals(.4f,(b.x(3100)-a.x(3099))*128,.1f);
    assertEquals(64,a.yaw(3050),.01f);
  }

  @Test public void shortLivedImpactKeepsTheObservedWeaponAnimationAndSpellAtTheRightTime() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 14000; t += 100) {
      var s = sample(t);
      if (t == 9500) s.crowd = new ReplayCrowd.Observation[]{opponent(t,16)};
      r.sample(START + t,s);
      if (t == 9500) {
        var hit = sample(9540);
        var m = opponent(9540,0);
        m.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SpotanimID.ICE_BARRAGE_IMPACT,0,0)};
        m.actor.seq = 836;
        m.look.slots[3] = 2048 + 861;
        hit.state.hitPlayer = 25;
        hit.state.hit = new int[]{0,18};
        hit.crowd = new ReplayCrowd.Observation[]{m};
        r.sample(START + 9540,hit);
      }
    }
    var clip = finish(r);
    clip.killer = "mega hard";
    for (var bytes : new byte[][]{ReplayCodec.encodePrivate(clip),BattleReplayTest.send(clip,80000)}) {
      var c = ReplayCodec.decode(bytes);
      var prior = c.crowd.frames.get(c.crowd.frameAt(9539)).members[0];
      var now = c.crowd.frames.get(c.crowd.frameAt(9540)).members[0];
      assertEquals(4151,c.looks.get(~prior.model).slots[3]-2048);
      assertEquals(861,c.looks.get(~now.model).slots[3]-2048);
      assertEquals(836,now.actor.seq);
      assertTrue(Arrays.stream(new ReplayScene(c).assets().effects).anyMatch(e -> e.spot == SpotanimID.ICE_BARRAGE_IMPACT));
    }
  }

  @Test public void denseEffectBudgetKeepsTheKnockoutInBothProjections() throws Exception {
    var clip = ReplayPrecisionTest.measured(10);
    int index = 0;
    for (var f : clip.crowd.frames) for (var m : f.members) {
      m.actor.spots = null;
      if (index < 256)
        m.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(1200+index/8,index%8,0)};
      if (f.time == 10000 && m.key == 25)
        m.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SpotanimID.ICE_BARRAGE_IMPACT,0,0)};
      index++;
    }
    for (var bytes : new byte[][]{ReplayCodec.encodePrivate(clip),BattleReplayTest.send(clip,80000)}) {
      var c = ReplayCodec.decode(bytes);
      assertTrue(Arrays.stream(new ReplayScene(c).assets().effects).anyMatch(e -> e.spot == SpotanimID.ICE_BARRAGE_IMPACT));
    }
  }

  @Test public void manyBystanderLooksCannotInvalidateThePlayersEquipment() throws Exception {
    var r = new ReplayRecorder();
    for (int t = 0; t <= 14000; t += 100) {
      var s = sample(t);
      int sequence = Math.max(0, Math.min(65, (t-500)/100));
      s.look.slots[3] = 2048 + 2000 + sequence;
      if (t <= 300) {
        s.crowd = new ReplayCrowd.Observation[50];
        for (int i = 0; i < 50; i++) {
          var gear = sample(0).look;
          gear.slots[3] = 2048 + 3000 + t + i;
          s.crowd[i] = new ReplayCrowd.Observation(i,-1,gear,s.state.actor);
        }
      }
      r.sample(START + t,s);
    }
    var c = ReplayCodec.decode(ReplayCodec.encodePrivate(finish(r)));
    assertTrue(c.looks.size() <= ReplayClip.MAX_LOOKS);
    for (var f : c.frames) {
      int sequence = Math.max(0, Math.min(65, (f.time-500)/100));
      assertEquals(2048+2000+sequence, c.looks.get(f.look).slots[3]);
    }
  }
}
