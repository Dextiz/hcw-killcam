package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;
import org.junit.Test;
import se.sandr.killcam.ReplayArena.Impact;

public class ReplayTridentTest {
  private static final int X = 3223, Y = 3218;
  private static final int CAST = SpotanimID.TOXIC_TOTS_CASTING;
  private static final int ORB = SpotanimID.TOXIC_TOTS_PROJECTILE;
  private static final int HIT = SpotanimID.TOXIC_TOTS_IMPACT;
  private static final int SPLASH = SpotanimID.FAILEDSPELL_IMPACT;

  private static ReplayClip moving(int weapon) {
    var clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    for (var look : clip.looks) look.slots[3] = 2048 + weapon;
    for (var f : clip.frames) {
      var s = f.state;
      s.actor.x = X;
      s.actor.y = Y + (f.time < 1000 ? 8 : f.time < 1900 ? 9 : 4);
      s.actor.yaw = f.time < 1000 ? 1024 : f.time < 1900 ? 134 : 256;
      s.actor.seq = f.time < 1000 ? 1210 : AnimationID.HUMAN_CASTWAVE_STAFF_WALKMERGE;
      s.actor.motion = new KillCamRuntime.MotionData(64,64,1210,3,true);
      s.npc.id = NpcID.OLM_HAND_RIGHT;
      s.npc.index = 123;
      s.npc.crowdKey = f.time < 2000 ? -1 : 10;
      s.npc.actor.x = X - 4;
      s.npc.actor.y = Y;
      s.npc.actor.motion = new KillCamRuntime.MotionData(64,64,-1,0,false);
      s.shot = null;
      s.hit = null;
    }
    return clip;
  }

  private static void effect(ReplayClip clip, int time, int spot, int frame, boolean target) {
    var s = clip.frames.get(clip.frameAt(time)).state;
    var a = target ? s.npc.actor : s.actor;
    var effect = new Impact(spot,a.x*128+64,a.y*128+64,spot == SPLASH ? 124 : 92,frame);
    clip.arena.observe(time,new ReplayArena.Snapshot(List.of(),List.of(),List.of(effect)));
  }

  @Test public void movingCasterHasOneToxicOrbInFlightAtStartupAndTwoLaterSplashes() throws Exception {
    var clip = moving(ItemID.TOXIC_TOTS_CHARGED);
    effect(clip,0,CAST,12,false);
    effect(clip,522,HIT,0,true);
    effect(clip,1040,CAST,0,false);
    effect(clip,1579,CAST,3,false);
    effect(clip,1699,CAST,5,false);
    effect(clip,3359,SPLASH,2,true);
    effect(clip,3479,CAST,0,false);
    effect(clip,3900,CAST,3,false);
    effect(clip,4030,CAST,4,false);
    effect(clip,4760,SPLASH,2,true);
    byte[] original = ReplayCodec.encode(clip);
    var paths = FlightFixture.recover(clip);
    assertEquals(3,paths.size());
    var scene = new ReplayScene(clip);
    var assets = scene.assets();
    scene.prepareFlights();
    assertArrayEquals(new int[]{0,1,2,3,4,5,6,7},
        Arrays.stream(assets.effects).filter(e -> e.spot == ORB).mapToInt(e -> e.frame).sorted().toArray());
    assertFalse(Arrays.stream(assets.effects).anyMatch(e -> e.spot == CAST+1));
    int[] end = {522,3359,4760};
    for (int i = 0; i < paths.size(); i++) {
      var path = paths.get(i);
      var flight = new ReplayMotion.Flight(clip,path,null,new ReplayMotion(clip,false),
          new ReplayMotion(clip,true),new ReplayCrowdMotion(clip));
      assertEquals(ORB,flight.spot);
      assertEquals(end[i],flight.start + flight.duration);
      if (i == 0) {
        assertTrue(flight.start < 0);
        assertTrue(flight.at(-flight.start)[0] < flight.at(0)[0] - 1);
      }
      var target = flight.at(flight.duration);
      assertEquals(i == 0 ? 236 : 124,target[2],.01);
      assertEquals(X - 3.5f - clip.origin.x + ReplayGround.RADIUS,target[0],.001);
      assertEquals(Y + .5f - clip.origin.y + ReplayGround.RADIUS,target[1],.001);
    }
    assertArrayEquals(original,ReplayCodec.encode(clip));
    assertTrue(clip.frames.stream().allMatch(f -> f.state.shot == null && f.state.hit == null));
  }

  @Test public void seasAndSwampUseTheirOwnProjectileAndImpactIds() {
    for (int[] spell : new int[][] {
        {ItemID.TOTS_CHARGED,SpotanimID.SLAYER_TOTS_CASTING,SpotanimID.SLAYER_TOTS_PROJECTILE,SpotanimID.SLAYER_TOTS_IMPACT},
        {ItemID.TOXIC_TOTS_I_CHARGED,CAST,ORB,HIT},
        {ItemID.TOTS_CHARGED_ORN,SpotanimID.SLAYER_TOTS_CASTING_ORN_LEAGUES6,
            SpotanimID.SLAYER_TOTS_PROJECTILE_ORN_LEAGUES6,SpotanimID.SLAYER_TOTS_IMPACT_ORN_LEAGUES6},
        {ItemID.TOXIC_TOTS_I_CHARGED_ORN,SpotanimID.TOXIC_TOTS_CASTING_ORN_LEAGUES6,
            SpotanimID.TOXIC_TOTS_PROJECTILE_ORN_LEAGUES6,SpotanimID.TOXIC_TOTS_IMPACT_ORN_LEAGUES6}}) {
      var clip = moving(spell[0]);
      effect(clip,3900,spell[1],3,false);
      effect(clip,4800,spell[3],1,true);
      var paths = FlightFixture.recover(clip);
      assertEquals(1,paths.size());
      assertEquals(spell[2],paths.get(0).effect);
      assertEquals(4800,paths.get(0).end);
      var s = clip.frames.get(clip.frameAt(3900)).state;
      s.shot = new KillCamRuntime.ShotData();
      s.shot.outgoing = true;
      s.shot.id = spell[2];
      s.shot.duration = 900;
      assertTrue(FlightFixture.recover(clip).isEmpty());
    }
  }

  @Test public void clippedFlightNeedsTheSameNearbyNpcAndNeverDuplicatesRecordedTravel() {
    var clip = moving(ItemID.TOXIC_TOTS_CHARGED);
    effect(clip,0,CAST,16,false);
    effect(clip,522,HIT,0,true);
    assertEquals(1,FlightFixture.recover(clip).size());
    var s = clip.frames.get(0).state;
    s.shot = new KillCamRuntime.ShotData();
    s.shot.outgoing = true;
    s.shot.id = ORB;
    s.shot.duration = 522;
    assertTrue(FlightFixture.recover(clip).isEmpty());
    s.shot.delay = -1300;
    s.shot.duration = 1822;
    assertTrue(FlightFixture.recover(clip).isEmpty());
    s.shot = null;
    clip.availableFrom = 100;
    assertTrue(FlightFixture.recover(clip).isEmpty());
    clip.availableFrom = 0;
    s.npc.actor.x -= 24;
    assertTrue(FlightFixture.recover(clip).isEmpty());
    s.npc.actor.x += 24;
    clip.frames.get(clip.frameAt(522)).state.npc.index++;
    assertTrue(FlightFixture.recover(clip).isEmpty());
  }

  @Test public void recordedOrbUsesTheTargetEffectWithoutMovingItsArrivalTime() {
    var clip = moving(ItemID.TOXIC_TOTS_CHARGED);
    effect(clip,3900,CAST,3,false);
    effect(clip,4800,SPLASH,1,true);
    var frame = clip.frames.get(clip.frameAt(3900));
    var s = frame.state;
    s.shot = new KillCamRuntime.ShotData();
    s.shot.outgoing = true;
    s.shot.dx = -4;
    s.shot.dy = -4;
    s.shot.id = ORB;
    s.shot.duration = 880;
    var flight = FlightFixture.flight(clip,frame,new ReplayMotion(clip,false),new ReplayMotion(clip,true),null);
    assertEquals(3900,flight.start);
    assertEquals(880,flight.duration);
    assertEquals(319,flight.at(0)[2],.01);
    assertEquals(124,flight.at(880)[2],.01);
    assertTrue(FlightFixture.recover(clip).isEmpty());
  }

  @Test public void followsOnlyTheRecordedPlayerAndKeepsIncomingShotsAboveGround() {
    var clip = moving(ItemID.TOXIC_TOTS_CHARGED);
    for (var frame : clip.frames) frame.state.npc = null;
    effect(clip,3900,CAST,3,false);
    for (int time = 3900; time <= 4800; time += 100) {
      var other = new KillCamRuntime.ActorData();
      other.x = X - 4;
      other.y = Y;
      other.motion = new KillCamRuntime.MotionData(64 + (time - 3900) / 20,64,-1,0,false);
      if (time == 4800) other.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SPLASH,1,128)};
      clip.crowd.frames.add(new ReplayCrowd.Frame(time,
          new ReplayCrowd.Member[]{new ReplayCrowd.Member(25,~0,other)}));
    }
    var paths = FlightFixture.recover(clip);
    assertEquals(1,paths.size());
    assertEquals(25,paths.get(0).member());
    var shot = new ReplayCrowd.Shot(3900,ORB,0,900,X,Y+4,X-4,Y).tracking(25);
    clip.crowd.shots.add(shot);
    assertTrue(FlightFixture.recover(clip).isEmpty());
    var flight = FlightFixture.flight(clip,shot,null);
    assertEquals(X - 4 + 109/128f - clip.origin.x + ReplayGround.RADIUS,flight.at(900)[0],.01);
    assertEquals(128,flight.at(900)[2],.01);
    var incoming = new ReplayCrowd.Shot(3900,ORB,0,900,X-4,Y,X,Y+4).tracking(ReplayCrowd.Shot.LOCAL);
    var reverse = FlightFixture.flight(clip,incoming,null);
    assertEquals(280,reverse.at(0)[2],.01);
    assertEquals(236,reverse.at(900)[2],.01);
  }

  @Test public void neverInfersFromUnrelatedEffectsOrGenericSplashAlreadyInProgress() {
    var clip = moving(ItemID.TOXIC_TOTS_CHARGED);
    effect(clip,0,CAST,12,false);
    effect(clip,522,SPLASH,0,true);
    effect(clip,1579,CAST,3,false);
    effect(clip,3360,SpotanimID.SLAYER_TOTS_IMPACT,1,true);
    assertTrue(FlightFixture.recover(clip).isEmpty());
    var other = moving(ItemID.TOTS_CHARGED);
    effect(other,0,CAST,12,false);
    effect(other,522,HIT,0,true);
    assertTrue(FlightFixture.recover(other).isEmpty());
  }
}
