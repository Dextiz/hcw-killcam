package se.sandr.killcam;

import static org.junit.Assert.*;

import org.junit.Test;

public class PkSpansTest {
  @Test public void delayedShareAfterRestartKeepsDamageOnTheSamePlayer() throws Exception {
    ReplayClip original = ReplayPkTimingTest.pk(1200, true);
    byte[] local = ReplayCodec.encodePrivate(original);
    byte[] roles = SavedTracks.encode(original, local);
    ReplayClip restored = ReplayCodec.decode(local);
    SavedTracks.restore(restored, local, roles);

    byte[] sent = BattleReplayTest.send(restored, 80000);
    ReplayClip remote = ReplayCodec.decode(sent);
    assertTrue(ReplayCodec.validRelayPayload(remote));
    assertEquals(10000, remote.eventTime());
    assertEquals(4, remote.frames.stream().filter(f -> f.state.hitPlayer == 0).count());
    assertTrue(remote.frames.stream().anyMatch(f -> f.time == remote.eventTime()
        && f.state.hitPlayer == 0 && f.state.hit[1] == 37));
    ReplayClip old = ReplayCodec.decode(ReplayCodec.previousTrack(sent));
    assertEquals(7000, old.eventTime());
    assertFalse(old.frames.stream().anyMatch(f -> f.state.hit != null && f.state.hit[1] == 37));
  }

  @Test public void sameMillisecondDespawnCannotEraseTheKillingBlow() throws Exception {
    int death = ReplayFixture.DEATH;
    ReplayRecorder main = new ReplayRecorder();
    for (int time = 0; time <= death; time += 100) {
      var sample = ReplayFixture.pkSample(time, 243);
      sample.name = "Clip Tester";
      sample.rich = true;
      if (time == death) {
        sample.state.hit = new int[] {0, 37};
        sample.state.hitPlayer = 25;
        sample.fallenOpponent = "mega hard";
      }
      main.sample(time, sample);
    }
    // A second observation in this millisecond no longer has the victim in the roster.
    var announcement = ReplayFixture.pkSample(death + 1, 243);
    announcement.name = "Clip Tester";
    announcement.rich = true;
    announcement.crowd = new ReplayCrowd.Observation[0];
    ReplayRecorder pk = main.forkForPk(death, announcement, "Mega Hard");
    assertNotNull(pk);
    for (int time = death + 100; time <= death + 4000; time += 100) {
      var next = ReplayFixture.pkSample(time, 243);
      next.name = "Clip Tester";
      next.rich = true;
      next.crowd = new ReplayCrowd.Observation[0];
      pk.sample(time, next);
    }
    ReplayClip saved = pk.finish(death + 4000);
    assertNotNull(saved);
    assertTrue(saved.frames.stream().anyMatch(f -> f.time == saved.eventTime()
        && f.state.hitPlayer == 25 && f.state.hit[1] == 37));
    assertEquals(-1, saved.crowd.playerIndex(saved.crowd.frameAt(saved.eventTime() + 100), 25));
    ReplayClip shared = ReplayCodec.decode(BattleReplayTest.send(saved, 80000));
    assertTrue(shared.frames.stream().anyMatch(f -> f.time == shared.eventTime()
        && f.state.hitPlayer == 0 && f.state.hit[1] == 37));
  }
}
