package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayFixture.DEATH;
import static se.sandr.killcam.ReplayFixture.sample;

import java.util.function.Consumer;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;

public class ReplayLoadRecoveryTest {
  private static final int ARRIVAL = DEATH + 500;
  private static final int FINISH = ARRIVAL + ReplayClip.AFTER;

  private static ReplayRecorder beforeLoad(boolean killed) {
    var r = new ReplayRecorder();
    for (int t = 0; t <= DEATH; t += 100) {
      Sample s = sample(t == DEATH && !killed ? t - 1 : t, 243);
      s.plane = 1;
      s.rich = true;
      s.death = false;
      s.levels = Replay12Test.stats(s.state.hp, 80, 1920);
      assertFalse(r.sample(t, s));
    }
    assertFalse(r.recordingEvent());
    r.loading(DEATH + 1);
    return r;
  }

  private static Sample respawn(boolean death) {
    Sample s = sample(ARRIVAL, 243);
    s.rich = true;
    s.death = death;
    s.state.actor.x = 3172;
    s.state.actor.y = 5725;
    s.state.actor.seq = 808;
    s.state.actor.frame = 0;
    s.state.npc = null;
    s.state.hp = s.state.max_hp;
    s.levels = Replay12Test.stats(s.state.hp, 80, 1920);
    return s;
  }

  private static void verify(ReplayClip c) {
    assertEquals(0, new ReplayPlayback(c, 0).time(0));
    assertEquals(10_000, c.eventTime());
    assertEquals(14_000, c.duration);
    assertEquals(1, c.origin.plane);
    assertEquals(3218, c.origin.y);
    assertTrue(c.frames.get(0).state.hp > 0);
    assertTrue(c.frames.stream().anyMatch(f -> f.time < c.eventTime() && f.state.hit != null));
    assertTrue(c.frames.stream().anyMatch(f -> f.time < c.eventTime() && f.state.shot != null));
    var marker = c.frames.get(c.frameAt(c.eventTime()));
    assertEquals(c.eventTime(), marker.time);
    assertEquals(0, marker.state.hp);
    assertEquals(0, c.levels.at(c.eventTime()).current(1));
    assertEquals(3218, marker.state.actor.y);
    assertEquals(1, c.sceneChanges.size());
    var location = c.sceneChanges.get(0);
    assertTrue(location.time > c.eventTime());
    assertEquals(0, c.levels.at(location.time - 1).current(1));
    assertEquals(5725, location.y);
    assertEquals(0, location.plane);
    var arrival = c.frames.get(c.frameAt(location.time));
    assertEquals(location.time, arrival.time);
    assertTrue(arrival.state.visible);
    assertEquals(5725, arrival.state.actor.y);
    assertEquals(50, arrival.state.hp);
    assertEquals(50, c.levels.at(location.time).current(1));
    assertEquals(50, c.frames.get(c.frameAt(c.duration)).state.hp);
    assertEquals(50, c.levels.at(c.duration).current(1));
  }

  private static void recover(boolean zeroBeforeLoad, boolean delayed) throws Exception {
    var r = beforeLoad(zeroBeforeLoad);
    int signal = delayed ? ARRIVAL + 120 : ARRIVAL;
    if (delayed) {
      var first = respawn(false);
      first.deathDuringLoad = !zeroBeforeLoad;
      assertFalse(r.sample(ARRIVAL, first));
      assertNull(r.finish(ARRIVAL));
    }
    var s = respawn(true);
    s.deathDuringLoad = !zeroBeforeLoad;
    if (delayed) s.state.actor.y++; // The first respawn frame must not be lost.
    assertTrue(r.sample(signal, s));
    r.confirm(signal + 15, signal);
    var clip = r.finish(signal + ReplayClip.AFTER);
    assertNotNull(clip);
    assertTrue(clip.isOwnDeath());
    var local = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    verify(local);
    var shared = ReplayCodec.decode(BattleReplayTest.send(local, ReplayCodec.STANDARD_LIMIT));
    assertTrue(ReplayCodec.validRelayPayload(shared));
    verify(shared);
    assertNull(r.finish(signal + ReplayClip.AFTER + 1));
  }

  @Test public void zeroHpBeforeLoadSurvivesFirstRespawnAndDelayedDeathSignal() throws Exception {
    recover(true, false);
    recover(true, true);
  }

  @Test public void deathSignalDuringLoadCanRecoverWithoutAZeroHpSample() throws Exception {
    recover(false, false);
    recover(false, true);
  }

  @Test public void newLocationCanArriveBeforeHitpointsRecover() throws Exception {
    var r = beforeLoad(true);
    var stale = respawn(true);
    stale.deathDuringLoad = true;
    stale.state.hp = 0;
    stale.levels = Replay12Test.stats(0, 80, 1920);
    assertTrue(r.sample(ARRIVAL, stale));
    r.confirm(ARRIVAL + 15, ARRIVAL);
    assertFalse(r.sample(ARRIVAL + 600, respawn(false)));
    var clip = r.finish(FINISH);
    assertNotNull(clip);
    assertEquals(ARRIVAL + 600 - DEATH + ReplayClip.BEFORE, clip.sceneChanges.get(0).time);
    verify(ReplayCodec.decode(BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT)));
  }

  @Test public void sceneCutDoesNotFireTheLastProjectileTwice() {
    var r = new ReplayRecorder();
    r.sample(0, sample(0, 243));
    var last = sample(DEATH, 243);
    last.death = false;
    last.crowdShot = new ReplayCrowd.Shot(0, 54, 0, 600, 3225, 3220, 3223, 3218);
    r.sample(DEATH, last);
    r.loading(DEATH + 1);
    assertTrue(r.sample(ARRIVAL, respawn(true)));
    r.confirm(ARRIVAL + 15, ARRIVAL);
    var clip = r.finish(FINISH);
    assertNotNull(clip);
    assertEquals(1, clip.crowd.shots.size());
    assertEquals(clip.eventTime(), clip.crowd.shots.get(0).time);
  }

  @Test public void neitherRespawnNorDeathSignalCanSubstituteForConfirmation() {
    var r = beforeLoad(true);
    assertFalse(r.sample(ARRIVAL, respawn(false)));
    assertFalse(r.recordingEvent());
    assertNull(r.finish(FINISH));

    r = beforeLoad(true);
    assertTrue(r.sample(ARRIVAL, respawn(true)));
    r.confirm(ARRIVAL + 30, ARRIVAL - 1);
    assertNull(r.finish(FINISH));
    r.confirm(FINISH + 50, ARRIVAL);
    var late = r.finish(FINISH + 50);
    assertNotNull(late);
    verify(late);

    r = beforeLoad(true);
    assertTrue(r.sample(ARRIVAL, respawn(true)));
    assertNull(r.finish(FINISH));
    assertNull(r.finish(ARRIVAL + ReplayRecorder.CONFIRM_WINDOW + 1));
  }

  private static void reject(ReplayRecorder r, int signal, Consumer<Sample> change) {
    var s = respawn(true);
    change.accept(s);
    r.sample(signal, s);
    r.confirm(signal + 15, signal);
    var clip = r.finish(signal + ReplayClip.AFTER);
    if (clip != null) {
      assertEquals(ReplayClip.BEFORE, clip.availableFrom);
      assertEquals(5725, clip.origin.y);
      assertTrue(clip.frames.stream().noneMatch(f -> f.state.actor.y == 3218));
    }
  }

  @Test public void teleportExpiredBufferOrSessionChangeCannotRecoverTheFight() {
    reject(beforeLoad(false), ARRIVAL, s -> {});
    reject(beforeLoad(true), DEATH + 3001, s -> {});
    reject(beforeLoad(true), ARRIVAL, s -> s.name = "Other");
    reject(beforeLoad(true), ARRIVAL, s -> s.world++);
    reject(beforeLoad(true), ARRIVAL, s -> s.revision++);
    reject(beforeLoad(true), ARRIVAL, s -> s.hcw = false);
    reject(beforeLoad(true), ARRIVAL, s -> s.devCapture = true);
    for (boolean reset : new boolean[]{true, false}) {
      var r = beforeLoad(true);
      if (reset) r.reset();
      else r.leave(DEATH + 300);
      reject(r, ARRIVAL, s -> s.deathDuringLoad = true);
    }
  }

  @Test public void firstUnrelatedFrameOrSecondJumpPermanentlyDiscardsParkedFight() {
    for (boolean changedSession : new boolean[]{true, false}) {
      var r = beforeLoad(true);
      var first = respawn(false);
      if (changedSession) first.world++;
      assertFalse(r.sample(ARRIVAL, first));
      var death = respawn(true);
      if (!changedSession) {
        var teleport = respawn(false);
        teleport.state.actor.y += 40;
        assertFalse(r.sample(ARRIVAL + 50, teleport));
        death.state.actor.y = teleport.state.actor.y;
      }
      int signal = ARRIVAL + 120;
      assertTrue(r.sample(signal, death));
      r.confirm(signal + 15, signal);
      var clip = r.finish(signal + ReplayClip.AFTER);
      assertNotNull(clip);
      assertEquals(death.state.actor.y, clip.origin.y);
      assertTrue(clip.availableFrom >= ReplayClip.BEFORE - 120);
      assertTrue(clip.frames.stream().noneMatch(f -> f.state.actor.y == 3218));
    }
  }
}
