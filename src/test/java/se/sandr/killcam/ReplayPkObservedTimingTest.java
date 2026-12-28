package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFixture.DEATH;
import static se.sandr.killcam.ReplayPlayback.*;

import java.util.concurrent.TimeUnit;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.ReplayCrowd.Observation;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayPkObservedTimingTest {
  private static final String VICTIM = "Mega Hard";
  private static final int TARGET = 25;

  private static Sample attacker(int offset, int fill) {
    int t = DEATH + offset;
    var sample = ReplayFixture.pkSample(t, 243);
    sample.rich = true;
    sample.state.npc = null;
    sample.state.hit = null;
    sample.state.shot = null;
    sample.pov = new PovTrack.Buffer();
    sample.pov.put(PovTrack.CAM, 0, PovFixedTest.eye());
    setActor(sample, TARGET, VICTIM, VICTIM, fill, t);
    return sample.at(t);
  }

  private static void setActor(Sample s, int key, String fighter, String label, int fill, long observedAt) {
    var actor = ReplayFixture.sample(0, 243).state.actor;
    actor.playerBar = fill;
    s.crowd = new Observation[]{new Observation(key, -1, s.look, actor, fighter, observedAt, label, 87)};
  }

  private static Sample announcement(int delay) {
    var s = attacker(delay, -1);
    s.pkVictimTotalLevel = 1676;
    s.crowd = new Observation[0];
    return s;
  }

  private static ReplayClip finish(int delay, Sample... observations) {
    var main = new ReplayRecorder();
    for (Sample o : observations) assertFalse(main.sample(o));
    assertFalse(main.recordingEvent());
    assertNull(main.finish(DEATH + delay));
    var message = announcement(delay);
    assertNull(main.forkForPk(message, "Wrong Name"));
    var pk = main.forkForPk(message, "Mega_Hard");
    assertNotNull(pk);
    assertFalse(main.recordingEvent());
    var result = pk.finish(DEATH + delay + ReplayClip.AFTER);
    assertNotNull(result);
    assertEquals(1676, result.archiveTotalLevel);
    assertNull(result.bank);
    return result;
  }

  @Test public void delayedMessageUsesFirstFreshZeroAfterPositiveBar() throws Exception {
    for (int delay : new int[]{1, 600, 1200, 3000}) {
      var positive = attacker(-100, 11);
      var zero = attacker(0, 0);
      var repeat = attacker(1, 0);
      var c = finish(delay, positive, zero, repeat);
      assertEquals(DEATH, c.recordedAt);
      assertEquals(9900, c.availableFrom);
      assertEquals(42, c.healthAt(10000).hp);
      assertEquals("Mega_Hard", c.pkVictim);
      assertEquals(0, zero.crowd[0].actor.playerBar);
      for (var copy : new ReplayClip[]{ReplayCodec.decode(ReplayCodec.encodePrivate(c)),
          ReplayCodec.decode(BattleReplayTest.send(c, 80000))}) {
        assertEquals(10000, copy.eventTime());
        assertEquals(11, copy.crowd.frames.get(copy.crowd.frameAt(9999)).members[0].actor.playerBar);
        assertEquals(0, copy.crowd.frames.get(copy.crowd.frameAt(10000)).members[0].actor.playerBar);
      }
    }
  }

  @Test public void delayedMessageDoesNotMoveTheObservedActorDeath() {
    var fall = attacker(50, 0);
    fall.fallenOpponent = "mega hard";
    assertEquals(DEATH + 50, finish(600, attacker(-100, 11), attacker(0, 0), fall).recordedAt);
  }

  @Test public void previouslyEngagedActorCanStopTargetingOnTheFatalFrame() {
    var zero = attacker(0, 0);
    setActor(zero, TARGET, null, "Mega_Hard", 0, DEATH);
    assertEquals(DEATH, finish(600, attacker(-100, 11), zero).recordedAt);
  }

  @Test public void noTimeShiftForMissingOrStaleEvidence() {
    var stale = attacker(0, 0);
    setActor(stale, TARGET, VICTIM, VICTIM, 0, DEATH - 55);
    var positive = attacker(-100, 11);
    for (var o : new Sample[]{stale, attacker(0, -1), attacker(0, 1)}) {
      assertEquals(DEATH + 600, finish(600, positive, o).recordedAt);
    }
    assertEquals(DEATH + 600, finish(600, attacker(0, 0)).recordedAt);
    assertEquals(DEATH + 600, finish(600, attacker(-500, 7), attacker(0, 0)).recordedAt);
    assertEquals(DEATH + 3001, finish(3001, positive, attacker(0, 0)).recordedAt);
    assertEquals(DEATH + 600, finish(600, positive, attacker(0, 0), attacker(100, 9)).recordedAt);
    assertEquals(DEATH + 600, finish(600, positive, attacker(0, 0), attacker(100, 3), attacker(150, 0)).recordedAt);
  }

  @Test public void noTimeShiftForAChangedIdentityOrConflictingObservation() {
    var other = attacker(0, 0);
    setActor(other, TARGET + 1, VICTIM, VICTIM, 0, DEATH);
    var bystander = attacker(0, 0);
    setActor(bystander, TARGET + 1, "Other", "Other", 0, DEATH);
    var conflict = attacker(0, 0);
    setActor(conflict, TARGET, VICTIM, "Other", 0, DEATH);
    var duplicate = attacker(0, 0);
    duplicate.crowd = new Observation[]{duplicate.crowd[0], other.crowd[0]};
    for (var o : new Sample[]{other, bystander, conflict, duplicate}) {
      assertEquals(DEATH + 600, finish(600, attacker(-100, 11), o).recordedAt);
    }
  }

  @Test public void healthAndHitsAloneNeverInitiateCaptureOrEstablishCombat() {
    var r = new ReplayRecorder();
    for (int dt : new int[]{-100, 0}) {
      var s = attacker(dt, dt < 0 ? 11 : 0);
      setActor(s, TARGET, null, VICTIM, dt < 0 ? 11 : 0, s.time);
      s.state.hit = new int[]{0, 18};
      s.state.hitPlayer = TARGET;
      assertFalse(r.sample(s));
    }
    assertFalse(r.recordingEvent());
    assertNull(r.forkForPk(announcement(600), VICTIM));
    assertNull(r.finish(DEATH + 5000));
  }

  @Test public void interruptionOrLaterConflictingIdentityInvalidatesTheBarTime() {
    var before = attacker(-100, 11);
    var after = attacker(0, 0);
    var gap = attacker(-50, 0);
    gap.crowd = new Observation[0];
    assertEquals(DEATH + 600, finish(600, before, gap, after).recordedAt);
    var reused = attacker(100, 7);
    setActor(reused, TARGET, "Other", "Other", 7, DEATH + 100);
    assertEquals(DEATH + 600, finish(600, before, after, reused).recordedAt);
    var delayed = attacker(0, 0);
    delayed.crowd[0].actor.barDelay = 20;
    assertEquals(DEATH + 600, finish(600, before, delayed).recordedAt);
    var otherScene = attacker(0, 0);
    otherScene.chunks = new int[25];
    assertEquals(DEATH + 600, finish(600, before, otherScene).recordedAt);
    var beforeScene = attacker(-100, 11);
    beforeScene.chunks = new int[25];
    assertEquals(DEATH + 600, finish(600, beforeScene, after).recordedAt);
    var missed = attacker(-50, 0);
    setActor(missed, TARGET, VICTIM, VICTIM, 0, DEATH - 60);
    assertEquals(DEATH + 600, finish(600, before, missed, after).recordedAt);
  }

  @Test public void messageWithLiveOpponentCannotBackdateTheKill() {
    var main = new ReplayRecorder();
    main.sample(attacker(-100, 11));
    main.sample(attacker(0, 0));
    var pk = main.forkForPk(attacker(600, 5), VICTIM);
    assertNotNull(pk);
    assertEquals(DEATH + 600, pk.finish(DEATH + 4600).recordedAt);
  }

  @Test public void reusedSnapshotDoesNotMoveTheDropOrExtendItsWindow() {
    var before = attacker(-100, 11);
    var after = attacker(0, 0);
    var cachedBefore = attacker(-50, 11);
    cachedBefore.crowd = before.crowd;
    var cachedAfter = attacker(50, 0);
    cachedAfter.crowd = after.crowd;
    assertEquals(DEATH, finish(600, before, cachedBefore, after, cachedAfter).recordedAt);
    assertEquals(DEATH + 3001, finish(3001, before, cachedBefore, after, cachedAfter).recordedAt);
  }

  @Test public void postrollAndPrehistoryRemainBoundToActualSamples() {
    var main = new ReplayRecorder();
    for (int t = -10000; t < 3000; t += 100)
      main.sample(attacker(t, t < 0 ? 11 : 0));
    var pk = main.forkForPk(announcement(3000), VICTIM);
    assertNotNull(pk);
    for (int t = 3100; t <= 4000; t += 100) pk.sample(attacker(t, -1));
    assertNull(pk.finish(DEATH + 3999));
    var c = pk.finish(DEATH + 4000);
    assertNotNull(c);
    assertEquals(2800, c.availableFrom);
    assertEquals(c.availableFrom, c.frames.get(0).time);
    assertEquals(14000, c.frames.get(c.frames.size()-1).time);
    assertNull(pk.finish(DEATH + 4001));
  }

  @Test public void bothPanesAndFreeCameraKeepTheSameKnockoutAfterRewind() throws Exception {
    var p = finish(600, attacker(-100, 11), attacker(0, 0), attacker(100, 0));
    var d = ReplayPairTest.recording(false);
    try (var v = new Viewer()) {
      v.engine.playHistoryDeath(ReplayPairTest.entry(d, 3000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 9999, 0);
      v.await(false, 4, 9999);
      v.requests.poll(5, TimeUnit.SECONDS).accept(ReplayPairTest.entry(p, 4900));
      var pk = v.paired.poll(5, TimeUnit.SECONDS);
      assertNotNull(pk);
      v.engine.control(id, 'v', SPLIT_SCREEN, 9999);
      for (int t : new int[]{9999, 10000, 10001, 9900, 10000}) {
        if (t != 9999) v.engine.control(id, 't', t, 0);
        var a = v.await(false, 4, t);
        var b = v.companions.poll(5, TimeUnit.SECONDS);
        assertNotNull(b);
        assertEquals(a.time, b.time);
        assertEquals(42, b.hp);
        assertEquals(t < 10000 ? 18 : 0, a.hp);
        var roster = pk.crowd.frames.get(pk.crowd.frameAt(t));
        assertEquals(a.hp == 0, roster.members[0].actor.barAt(t - roster.time) == 0);
      }
      v.engine.control(id, 'v', REPLAY_3D, 10000);
      assertEquals(0, v.await(false, 2, 10000).hp);
      v.engine.control(id, 'v', PK_CAM, 10000);
      assertEquals(42, v.await(true, 4, 10000).hp);
      v.engine.control(id, 'v', DEATH_CAM, 10000);
      assertEquals(0, v.await(false, 4, 10000).hp);
    }
  }
}
