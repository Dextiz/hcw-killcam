package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.api.kit.KitType;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayMotion.Flight;

public class ReplayCastTest {
  private static final int CAST = SpotanimID.WINDBOLT_CASTING;
  private static final int TRAVEL = SpotanimID.WINDBOLT_TRAVEL;
  private static final int SPLASH = SpotanimID.FAILEDSPELL_IMPACT;
  private static final int X = 3223, Y = 3218;

  private static ReplayClip clip() {
    var clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    for (var frame : clip.frames) {
      var state = frame.state;
      state.actor.x = X;
      state.actor.y = Y;
      state.actor.yaw = 919;
      state.actor.seq = AnimationID.HUMAN_CASTSTRIKE_STAFF_WALKMERGE;
      state.npc.index = 35;
      state.npc.crowdKey = 10;
      state.npc.actor.x = X - 1;
      state.npc.actor.y = Y + 3;
      state.hit = null;
      state.shot = null;
    }
    return clip;
  }

  private static Impact cast(int frame) {
    return new Impact(CAST, X * 128 + 64, Y * 128 + 64, 92, frame);
  }

  private static Impact hit(int id, int frame) {
    return new Impact(id, (X - 1) * 128 + 64, (Y + 3) * 128 + 64, 124, frame);
  }

  private static void observe(ReplayClip clip, int time, Impact... effects) {
    clip.arena.observe(time, new ReplayArena.Snapshot(List.of(),List.of(),List.of(effects)));
  }

  private static Flight flight(ReplayClip clip, ReplayFlightIndex.Event path) {
    return FlightFixture.flight(clip, path, null);
  }

  @Test public void reconstructsThreeRecordedCastsAtSplashTimeWithoutAddingDamageOrBytes() throws Exception {
    var clip = clip();
    int[] release = {1440,4440,7465}, end = {1940,4965,7965};
    for (int i = 0; i < release.length; i++) {
      observe(clip, release[i] - 200,cast(8));
      observe(clip, release[i],cast(9));
      observe(clip, end[i],hit(SPLASH,1));
      observe(clip, end[i]+120,hit(SPLASH,3));
    }
    var original = ReplayCodec.encode(clip);
    var paths = ReplayCasts.recover(clip);
    assertEquals(3,paths.size());
    var scene = new ReplayScene(clip);
    scene.prepareFlights();
    assertTrue(Arrays.stream(scene.assets().effects).anyMatch(e -> e.spot == TRAVEL));
    for (int i = 0; i < paths.size(); i++) {
      var shot = flight(clip,paths.get(i));
      assertEquals(TRAVEL,shot.spot);
      assertEquals(release[i],shot.start);
      assertEquals(end[i],shot.start + shot.duration);
      float[] start = shot.at(0), mid = shot.at(shot.duration/2), finish = shot.at(shot.duration);
      float x = X + .5f - clip.origin.x + ReplayGround.RADIUS;
      float y = Y + .5f - clip.origin.y + ReplayGround.RADIUS;
      assertTrue(x > start[0] && start[0] > mid[0] && mid[0] > finish[0]);
      assertTrue(y < start[1] && start[1] < mid[1] && mid[1] < finish[1]);
      assertEquals(179,start[2],.01);
      assertEquals(124,finish[2],.01);
      assertEquals(x - 1,finish[0],.001);
      assertEquals(y + 3,finish[1],.001);
    }
    assertArrayEquals(original,ReplayCodec.encode(clip));
    assertTrue(clip.frames.stream().allMatch(f -> f.state.shot == null && f.state.hit == null));
  }

  @Test public void neverAddsAnotherFlightForARecordedShot() {
    var clip = clip();
    observe(clip,1400,cast(9));
    observe(clip,1900,hit(CAST+2,1));
    var state = clip.frames.get(clip.frameAt(1100)).state;
    state.shot = new KillCamRuntime.ShotData();
    state.shot.outgoing = true;
    state.shot.id = TRAVEL;
    state.shot.duration = 500;
    state.shot.delay = 300;
    state.shot.dx = -1;
    state.shot.dy = 3;
    var recorded = FlightFixture.flight(clip,clip.frames.get(clip.frameAt(1100)), new ReplayMotion(clip,false),
        new ReplayMotion(clip,true),null);
    assertEquals(179,recorded.at(0)[2],.001);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    state.shot = null;
    clip.crowd.shots.add(new ReplayCrowd.Shot(1200,TRAVEL,200,500,X,Y,X-1,Y+3).tracking(10));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    clip.crowd.shots.clear();
    var inferred = flight(clip,ReplayCasts.recover(clip).get(0));
    for (int i = 0; i < 3; i++) assertEquals(recorded.at(0)[i],inferred.at(0)[i],.001);
  }

  @Test public void fastSurgeUsesOrdinaryTravelAndDoesNotRedirectOtherMagic() {
    var clip = clip();
    clip.frames.get(clip.frameAt(1400)).state.actor.seq = AnimationID.HUMAN_CAST_SURGE_FAST;
    observe(clip,1400,new Impact(SpotanimID.FIRESURGE_CASTING_FAST,X*128+64,Y*128+64,92,9));
    observe(clip,1900,hit(SpotanimID.FIRESURGE_IMPACT,0));
    var shot = flight(clip,ReplayCasts.recover(clip).get(0));
    assertEquals(SpotanimID.FIRESURGE_TRAVEL,shot.spot);
    assertEquals(130,shot.at(0)[2],.001);
    var point = new float[]{12,14};
    assertEquals(90,ReplayCasts.fromHand(clip,new ReplayMotion(clip,false),1400,0,TRAVEL,point));
    assertArrayEquals(new float[]{12,14},point,0);
  }

  @Test public void arrowTipAndSpellHeadFaceAlongVelocityOnBothSidesOfTheArc() {
    var clip = clip();
    for (int[] direction : new int[][] {{1,0},{-1,0},{0,1},{0,-1},{1,-1}}) {
      var shot = new ReplayCrowd.Shot(1000,10,0,500,X,Y,X+6*direction[0],Y+6*direction[1]);
      var arrow = FlightFixture.flight(clip,shot,null);
      for (int t : new int[]{0,100,380,460}) {
        float[] p = arrow.at(t), q = arrow.at(t+10);
        double yaw = p[3]*ReplayMotion.ANGLE, pitch = p[4];
        double dx = (q[0]-p[0])*128, dy = (q[1]-p[1])*128, dz = q[2]-p[2];
        double along = (-dx*Math.sin(yaw) - dy*Math.cos(yaw))*Math.cos(pitch) - dz*Math.sin(pitch);
        assertTrue("Projectile points backwards",along/Math.sqrt(dx*dx+dy*dy+dz*dz) > .999);
      }
    }
  }

  @Test public void rejectsWrongSpellMissingHitWrongDirectionAndChangedTarget() {
    var clip = clip();
    observe(clip,1400,cast(9));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    observe(clip,1900,hit(SpotanimID.WATERBOLT_IMPACT,0));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    observe(clip,1900,hit(SPLASH,0));
    var actor = clip.frames.get(clip.frameAt(1400)).state.actor;
    actor.yaw = 0;
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    actor.yaw = 919;
    clip.frames.get(clip.frameAt(1900)).state.npc.index++;
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  @Test public void aNewKeyLearnedInFlightCannotBeReplacedBeforeImpact() {
    var c = clip();
    observe(c, 1400, cast(9));
    observe(c, 1900, hit(SPLASH, 0));
    for (var f : c.frames) f.state.npc.crowdKey = f.time <= 1400 ? -1 : 16;
    assertEquals(1, ReplayCasts.recover(c).size());
    c.frames.get(c.frameAt(1700)).state.npc.crowdKey = 17;
    assertTrue(ReplayCasts.recover(c).isEmpty());
  }

  @Test public void existingSplashCannotBeReusedAsAnotherImpact() {
    var clip = clip();
    observe(clip,1400,cast(9),hit(SPLASH,1));
    observe(clip,1500,hit(SPLASH,2));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  private static ReplayClip wave(int distance) {
    var clip = clip();
    for (var frame : clip.frames) {
      var actor = frame.state.actor;
      actor.seq = AnimationID.HUMAN_CASTWAVE_STAFF_WALKMERGE;
      actor.yaw = 0;
      actor.motion = new MotionData(frame.time < 1400 ? 32 : 64,64,1210,3,true);
      frame.state.npc.actor.x = X;
      frame.state.npc.actor.y = Y - distance;
    }
    observe(clip,1300,new Impact(SpotanimID.FIREWAVE_CASTING,X*128+32,Y*128+64,92,13));
    return clip;
  }

  private static void targetEffect(ReplayClip clip, int time, int spot, int frame) {
    var actor = clip.frames.get(clip.frameAt(time)).state.npc.actor;
    observe(clip,time,new Impact(spot,actor.x*128+64,actor.y*128+64,124,frame));
  }

  @Test public void distantWaveReachesOnlyItsOwnRecordedImpactFromTheMovingCastersHand() throws Exception {
    var clip = wave(8);
    targetEffect(clip,3500,SpotanimID.FIREWAVE_IMPACT,1);
    targetEffect(clip,3600,SpotanimID.FIREWAVE_IMPACT,3);
    observe(clip,4900,new Impact(SpotanimID.FIREWAVE_CASTING,X*128+64,Y*128+64,92,13));
    targetEffect(clip,6900,SpotanimID.FIREWAVE_IMPACT,0);
    var original = ReplayCodec.encode(clip);
    var paths = ReplayCasts.recover(clip);
    assertEquals(2,paths.size());
    var scene = new ReplayScene(clip);
    scene.prepareFlights();
    assertTrue(Arrays.stream(scene.assets().effects).anyMatch(e -> e.spot == SpotanimID.FIREWAVE_TRAVEL));
    for (int i = 0; i < paths.size(); i++) {
      var shot = flight(clip,paths.get(i));
      assertEquals(SpotanimID.FIREWAVE_TRAVEL,shot.spot);
      assertEquals(i == 0 ? 1300 : 4900,shot.start);
      assertEquals(i == 0 ? 3500 : 6900,shot.start + shot.duration);
      assertEquals(X + (i == 0 ? .25 : .5) - clip.origin.x + ReplayGround.RADIUS,shot.at(0)[0],.001);
      assertEquals(217,shot.at(0)[2],.01);
      assertEquals(Y - 7.5 - clip.origin.y + ReplayGround.RADIUS,shot.at(shot.duration)[1],.001);
      assertEquals(124,shot.at(shot.duration)[2],.01);
    }
    assertArrayEquals(original,ReplayCodec.encode(clip));
    assertTrue(clip.frames.stream().allMatch(f -> f.state.shot == null && f.state.hit == null));
    clip.crowd.shots.add(new ReplayCrowd.Shot(1200,SpotanimID.FIREWAVE_TRAVEL,100,2200,X,Y,X,Y-8).tracking(10));
    var remaining = ReplayCasts.recover(clip);
    assertEquals(1,remaining.size());
    assertEquals(4900,remaining.get(0).start);
  }

  @Test public void lateWaveRequiresRangeSpecificImpactAndOneContinuousTarget() {
    var near = wave(7);
    targetEffect(near,3400,SpotanimID.FIREWAVE_IMPACT,1);
    assertTrue(ReplayCasts.recover(near).isEmpty());
    var clip = wave(9);
    targetEffect(clip,3400,SPLASH,0);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    targetEffect(clip,3400,SpotanimID.WATERWAVE_IMPACT,0);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    targetEffect(clip,3400,SpotanimID.FIREWAVE_IMPACT,0);
    clip.frames.get(clip.frameAt(2200)).state.npc.index++;
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    clip.frames.get(clip.frameAt(2200)).state.npc.index--;
    targetEffect(clip,3500,SpotanimID.FIREWAVE_IMPACT,2);
    targetEffect(clip,3650,SpotanimID.FIREWAVE_IMPACT,0);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    var stale = wave(9);
    targetEffect(stale,3800,SpotanimID.FIREWAVE_IMPACT,0);
    assertTrue(ReplayCasts.recover(stale).isEmpty());
  }

  @Test public void lateWaveCannotDuplicateAnOutgoingShotOrSelectBetweenNpcAndPlayer() {
    var clip = wave(8);
    targetEffect(clip,3300,SpotanimID.FIREWAVE_IMPACT,0);
    var state = clip.frames.get(clip.frameAt(1300)).state;
    state.shot = new KillCamRuntime.ShotData();
    state.shot.id = SpotanimID.FIREWAVE_TRAVEL;
    state.shot.outgoing = true;
    state.shot.duration = 2000;
    state.shot.dy = -8;
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    state.shot = null;
    var before = member(25,0,false);
    var after = member(25,0,false);
    before.actor.y = after.actor.y = Y-8;
    after.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SpotanimID.FIREWAVE_IMPACT,0,124)};
    crowd(clip,1300,before);
    crowd(clip,3300,after);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    observe(clip,3300);
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  private static void twinStaff(ReplayClip clip, int time) {
    var frame = clip.frames.get(clip.frameAt(time));
    clip.looks.get(frame.look).slots[KitType.WEAPON.getIndex()] =
        PlayerComposition.ITEM_OFFSET + ItemID.TWINFLAME_STAFF;
  }

  private static void damage(ReplayClip clip, int time, int amount) {
    clip.frames.get(clip.frameAt(time)).state.hit = new int[] {1, amount};
  }

  private static ReplayClip twinWave() {
    var clip = wave(9);
    twinStaff(clip, 1300);
    targetEffect(clip, 3400, SpotanimID.FIREWAVE_IMPACT, 1);
    damage(clip, 3000, 1);
    damage(clip, 3600, 0);
    return clip;
  }

  @Test public void twinflameFiresTwoWavesFromOnePoseIncludingAZeroEcho() throws Exception {
    var clip = twinWave();
    twinStaff(clip, 4900);
    observe(clip, 4900, new Impact(SpotanimID.FIREWAVE_CASTING, X*128+64, Y*128+64, 92, 13));
    targetEffect(clip, 6900, SpotanimID.FIREWAVE_IMPACT, 0);
    damage(clip, 6000, 4);
    damage(clip, 6600, 33);
    damage(clip, 7200, 13);
    damage(clip, 7800, 4);
    byte[] original = ReplayCodec.encode(clip);
    var paths = ReplayCasts.recover(clip);
    assertEquals(4, paths.size());
    for (int i = 0; i < paths.size(); i += 2) {
      var first = flight(clip, paths.get(i));
      var second = flight(clip, paths.get(i+1));
      assertEquals(SpotanimID.FIREWAVE_TRAVEL, first.spot);
      assertEquals(first.spot, second.spot);
      assertEquals(i == 0 ? 1300 : 4900, first.start);
      assertEquals(first.start, second.start);
      assertEquals(1700, first.duration);
      assertEquals(2300, second.duration);
      assertArrayEquals(first.at(0), second.at(0), .001f);
      assertTrue(first.at(1000)[1] < second.at(1000)[1]);
      assertEquals(first.at(first.duration)[1], second.at(second.duration)[1], .001);
    }
    new ReplayScene(clip).prepareFlights();
    assertArrayEquals(original, ReplayCodec.encode(clip));
  }

  @Test public void twinflameNeedsMatchingEquipmentTimingDamageAndTarget() {
    var ordinary = wave(9);
    targetEffect(ordinary, 3400, SpotanimID.FIREWAVE_IMPACT, 1);
    damage(ordinary, 3000, 33);
    damage(ordinary, 3600, 13);
    assertEquals(1, ReplayCasts.recover(ordinary).size());
    var wrong = twinWave();
    damage(wrong, 3600, 2);
    assertEquals(1, ReplayCasts.recover(wrong).size());
    var late = twinWave();
    late.frames.get(late.frameAt(3600)).state.hit = null;
    damage(late, 3900, 0);
    assertEquals(1, ReplayCasts.recover(late).size());
    var switched = twinWave();
    switched.frames.get(switched.frameAt(3500)).state.npc.index++;
    assertEquals(1, ReplayCasts.recover(switched).size());
    var other = twinWave();
    other.frames.get(other.frameAt(3600)).state.hit = new int[] {0, 0};
    assertEquals(1, ReplayCasts.recover(other).size());
    var anotherPlayersHit = twinWave();
    anotherPlayersHit.frames.get(anotherPlayersHit.frameAt(3000)).state.hit = new int[] {-18, 1};
    assertEquals(1, ReplayCasts.recover(anotherPlayersHit).size());
  }

  @Test public void twinflameOnlyRestoresTheMissingFlightWhenOneOrBothAreRecorded() {
    var clip = twinWave();
    var state = clip.frames.get(clip.frameAt(1300)).state;
    var shot = state.shot = new KillCamRuntime.ShotData();
    shot.id = SpotanimID.FIREWAVE_TRAVEL;
    shot.outgoing = true;
    shot.dy = -9;
    shot.duration = 1700;
    var paths = ReplayCasts.recover(clip);
    assertEquals(1, paths.size());
    assertEquals(3600, paths.get(0).end());
    clip.crowd.shots.add(new ReplayCrowd.Shot(1300, shot.id, 0, 2300, X, Y, X, Y-9).tracking(10));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    state.shot = null;
    paths = ReplayCasts.recover(clip);
    assertEquals(1, paths.size());
    assertEquals(3000, paths.get(0).end());
    clip.crowd.shots.clear();
    state.shot = shot;
    shot.dy = -5;
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  @Test public void onlyBoltBlastAndWaveSpellsCanEcho() {
    for (int spell : new int[]{SpotanimID.WINDBOLT_CASTING, SpotanimID.FIREBLAST_CASTING,
        SpotanimID.FIRESTRIKE_CASTING, SpotanimID.FIRESURGE_CASTING}) {
      var clip = clip();
      twinStaff(clip, 1400);
      if (spell == SpotanimID.FIRESURGE_CASTING)
        clip.frames.get(clip.frameAt(1400)).state.actor.seq = AnimationID.HUMAN_CAST_SURGE;
      observe(clip, 1400, new Impact(spell, X*128+64, Y*128+64, 92, 9));
      observe(clip, 1900, hit(spell+2, 1));
      damage(clip, 2000, 24);
      damage(clip, 2600, 9);
      int expected = spell == SpotanimID.WINDBOLT_CASTING || spell == SpotanimID.FIREBLAST_CASTING ? 2 : 1;
      assertEquals("spell " + spell, expected, ReplayCasts.recover(clip).size());
    }
  }

  @Test public void twinflameUsesThePlayersRecordedHitsAndRejectsAnAmbiguousChain() {
    var clip = clip();
    twinStaff(clip, 1400);
    for (var f : clip.frames) f.state.npc = null;
    observe(clip, 1400, cast(9));
    crowd(clip, 1400, member(25, 0, false));
    var target = member(25, 20, false);
    target.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(CAST+2, 1, 128)};
    crowd(clip, 1900, target);
    crowd(clip, 2500, member(25, 40, false));
    for (int t : new int[]{2000, 2600}) {
      var state = clip.frames.get(clip.frameAt(t)).state;
      state.hitPlayer = 25;
      state.hit = new int[] {0, t == 2000 ? 20 : 8};
    }
    var paths = ReplayCasts.recover(clip);
    assertEquals(2, paths.size());
    assertEquals(25, paths.get(1).member());
    assertEquals(2600, paths.get(1).end());
    assertTrue(flight(clip, paths.get(1)).at(1200)[0] > flight(clip, paths.get(0)).at(600)[0]);
    clip.frames.get(clip.frameAt(2600)).state.hitPlayer = 26;
    assertEquals(1, ReplayCasts.recover(clip).size());

    var twoPairs = twinWave();
    damage(twoPairs, 2400, 4);
    twoPairs.arena.frames.clear();
    observe(twoPairs, 1300, new Impact(SpotanimID.FIREWAVE_CASTING, X*128+32, Y*128+64, 92, 13));
    targetEffect(twoPairs, 3000, SpotanimID.FIREWAVE_IMPACT, 1);
    assertEquals(1, ReplayCasts.recover(twoPairs).size());
  }

  @Test public void previousSceneCannotBlockAConfirmedPair() {
    var clip = twinWave();
    clip.sceneChanges.add(new ReplayClip.Location(1000, 0, X, Y, null));
    var other = clip.frames.get(clip.frameAt(900)).state;
    other.shot = new KillCamRuntime.ShotData();
    other.shot.outgoing = true;
    other.shot.id = SpotanimID.FIREWAVE_TRAVEL;
    other.shot.duration = 900;
    assertEquals(2, ReplayCasts.recover(clip).size());
    clip.crowd.shots.add(new ReplayCrowd.Shot(1300, other.shot.id, 0, 2300, X, Y, X, Y-9).tracking(10));
    var paths = ReplayCasts.recover(clip);
    assertEquals(1, paths.size());
    assertEquals(3000, paths.get(0).end());
  }

  @Test public void distantTwinflamePlayerRequiresTheExactElementAndContinuousPlayerSlot() {
    var clip = twinWave();
    for (var f : clip.frames) {
      f.state.npc = null;
      if (f.state.hit != null) {
        f.state.hit[0] = 0;
        f.state.hitPlayer = 25;
      }
    }
    var before = member(25, 0, false);
    var after = member(25, 0, false);
    before.actor.y = after.actor.y = Y - 9;
    crowd(clip, 1300, before);
    crowd(clip, 3400, after);
    after.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SPLASH, 0, 124)};
    assertTrue(ReplayCasts.recover(clip).isEmpty());
    after.actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SpotanimID.FIREWAVE_IMPACT, 0, 124)};
    var paths = ReplayCasts.recover(clip);
    assertEquals(2, paths.size());
    assertEquals(25, paths.get(1).member());
    clip.crowd.frames.add(1, new ReplayCrowd.Frame(2000, new Member[0]));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  @Test public void mixedPrecisionUsesTheSameInterpolatedFacingForTheHandAndTheBolt() {
    var clip = clip();
    var current = clip.frames.get(clip.frameAt(1400));
    var next = clip.frames.get(clip.frameAt(1500));
    current.state.actor.yaw = 800;
    next.state.actor.yaw = 1000;
    next.state.actor.motion = new MotionData(64,64,-1,0,false);
    observe(clip,1450,cast(9));
    observe(clip,1950,hit(SPLASH,1));
    float[] start = flight(clip,ReplayCasts.recover(clip).get(0)).at(0);
    assertEquals(X + .5f - clip.origin.x + ReplayGround.RADIUS - Math.sin(900*ReplayMotion.ANGLE)*40/128,
        start[0],.001);
    assertEquals(Y + .5f - clip.origin.y + ReplayGround.RADIUS - Math.cos(900*ReplayMotion.ANGLE)*40/128,
        start[1],.001);
  }

  private static Member member(int key, int delta, boolean splash) {
    ActorData other = new ActorData();
    other.x = X-1;
    other.y = Y+3;
    other.motion = new MotionData(64+delta,64,-1,0,false);
    if (splash) other.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(SPLASH,1,128)};
    return new Member(key,~0,other);
  }

  private static void crowd(ReplayClip clip, int time, Member... members) {
    clip.crowd.frames.add(new ReplayCrowd.Frame(time,members));
  }

  @Test public void followsOneMovingPlayerAndRejectsTwoPlausibleVictims() {
    var clip = clip();
    for (var f : clip.frames) f.state.npc = null;
    observe(clip,1400,cast(9));
    for (int t = 1400; t <= 1900; t += 100)
      crowd(clip,t,member(25,(t-1400)/10,t == 1900),member(30,0,false));
    var paths = ReplayCasts.recover(clip);
    assertEquals(1,paths.size());
    assertEquals(25,paths.get(0).member());
    float[] finish = flight(clip,paths.get(0)).at(500);
    assertEquals(X - 1 + 114/128f - clip.origin.x + ReplayGround.RADIUS,finish[0],.001);
    assertEquals(128,finish[2],.001);
    crowd(clip,2000,member(30,0,true));
    assertTrue(ReplayCasts.recover(clip).isEmpty());
  }

  @Test public void recordedPvpLaunchUsesSubTilePositionAtReleaseAndTileShotsRemainFixed() {
    var clip = clip();
    for (var f : clip.frames)
      f.state.actor.motion = new MotionData(f.time < 1400 ? 20 : 80,99,-1,0,false);
    crowd(clip,1400,member(25,0,false));
    crowd(clip,1900,member(25,50,false));
    var shot = new ReplayCrowd.Shot(1300,TRAVEL,100,500,X,Y,X-1,Y+3);
    var fixed = FlightFixture.flight(clip,shot,null);
    var live = FlightFixture.flight(clip,shot.tracking(25),null);
    assertEquals(X + 80/128f - clip.origin.x + ReplayGround.RADIUS,live.at(0)[0],.001);
    assertEquals(Y + 99/128f - clip.origin.y + ReplayGround.RADIUS,live.at(0)[1],.001);
    assertEquals(X - 1 + 114/128f - clip.origin.x + ReplayGround.RADIUS,live.at(500)[0],.001);
    assertEquals(X - .5f - clip.origin.x + ReplayGround.RADIUS,fixed.at(500)[0],.001);
  }

  @Test public void outgoingShotFollowsOriginalNpcAfterPlayerSwitchesTargets() {
    var clip = clip();
    var start = clip.frames.get(clip.frameAt(1400));
    var shot = start.state.shot = new KillCamRuntime.ShotData();
    shot.outgoing = true;
    shot.id = TRAVEL;
    shot.dx = -1;
    shot.dy = 3;
    shot.duration = 500;
    for (var frame : clip.frames) {
      if (frame.time < 1500) continue;
      frame.state.npc.index = 36;
      frame.state.npc.crowdKey = 12;
      frame.state.npc.actor.x = X + 9;
    }
    var target = member(10,45,false).actor;
    crowd(clip,1500,new Member(10,260,target));
    crowd(clip,1900,new Member(10,260,target));
    var flight = FlightFixture.flight(clip,start,new ReplayMotion(clip,false),new ReplayMotion(clip,true),null);
    assertEquals(X - 1 + 109/128f - clip.origin.x + ReplayGround.RADIUS,flight.at(500)[0],.001);
  }
}
