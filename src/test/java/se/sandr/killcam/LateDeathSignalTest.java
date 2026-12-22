package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.DeathConfirmation.Signal.*;
import org.junit.Test;

public class LateDeathSignalTest {
  private static final String HERO = "HCW Demo";
  private static final int D = ReplayFixture.DEATH;
  private static final int WORLD = 300;

  private static DeathConfirmation death() {
    var loss = new DeathConfirmation();
    loss.signal(HERO, WORLD, DEATH, D);
    assertTrue(loss.needsMarker(D));
    loss.marked(D);
    loss.health(HERO, WORLD, 0);
    return loss;
  }

  @Test public void delayedDeathKeepsFightBeforeAndAfterRecorderFinishes() throws Exception {
    // At 4.2 s, first samples at +39, +62 and +107 ms after the post-roll
    // would leave just 161, 138 and 93 ms of history under a second marker.
    for (int first : new int[]{-1, 39, 62, 107}) {
      for (int delay : new int[]{4000, 4001, 4200, 7200}) {
        var recorder = new ReplayRecorder();
        for (int t = 0; t <= D + 3900; t += 100) {
          var sample = ReplayFixture.sample(t, 243);
          sample.rich = true;
          recorder.sample(t, sample);
        }
        var loss = death();
        int now = D + delay;
        if (first >= 0) {
          assertNull(recorder.finish(D + 4000));
          for (int t = D + 4000 + first; t < now; t += 60)
            recorder.sample(t, ReplayFixture.sample(t, 243));
        }
        loss.signal(HERO, WORLD, DEATH, now);
        assertFalse(loss.needsMarker(now));
        assertEquals(-1, loss.ready(now));
        loss.signal(HERO, WORLD, CHOICE, now + 15);
        assertEquals(D, loss.ready(now + 15));
        recorder.confirm(now + 15, loss.ready(now + 15));
        loss.confirmed();
        var clip = recorder.finish(now + 15);
        assertNotNull(clip);
        var received = ReplayCodec.decode(BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT));
        assertTrue(ReplayCodec.validRelayPayload(received));
        assertEquals(0, new ReplayPlayback(received, 0).time(0));
        assertEquals(10_000, received.eventTime());
        assertTrue(received.frames.stream().anyMatch(f -> f.time < 10_000 && f.state.hit != null));
        assertTrue(received.frames.stream().anyMatch(f -> f.time < 10_000 && f.state.shot != null));
        assertNull(recorder.finish(now + 5000));
      }
    }
  }

  @Test public void noSecondMarkerWithoutRecoveryInThisSession() {
    var loss = death();
    loss.health("Other", WORLD, 50);
    loss.health(HERO, WORLD + 1, 50);
    loss.health(HERO, WORLD, 0);
    loss.signal(HERO, WORLD, DEATH, D + 5100);
    assertFalse(loss.needsMarker(D + 5100));
    assertEquals(-1, loss.ready(D + 5100));
    loss.signal(HERO, WORLD, ANNOUNCEMENT, D + 5200);
    assertEquals(D, loss.ready(D + 5200));
  }

  @Test public void positiveHpAtFirstMarkerDoesNotProveARespawn() {
    var loss = new DeathConfirmation();
    loss.signal(HERO, WORLD, DEATH, D);
    loss.marked(D);
    loss.health(HERO, WORLD, 15);
    loss.health(HERO, WORLD, 0);
    loss.signal(HERO, WORLD, DEATH, D + 4200);
    assertFalse(loss.needsMarker(D + 4200));
    loss.signal(HERO, WORLD, CHOICE, D + 4250);
    assertEquals(D, loss.ready(D + 4250));
  }

  @Test public void lateChatAfterRespawnIsNotANewLifeLoss() {
    var loss = death();
    loss.health(HERO, WORLD, 50);
    loss.signal(HERO, WORLD, DEATH, D + 4400, false);
    assertFalse(loss.needsMarker(D + 4400));
    loss.signal(HERO, WORLD, CHOICE, D + 4500);
    assertEquals(D, loss.ready(D + 4500));
  }

  @Test public void keepEvidenceWhileRetryingARejectedConfirmation() {
    var loss = death();
    loss.signal(HERO, WORLD, CHOICE, D + 500);
    assertEquals(D, loss.ready(D + 500));
    loss.health(HERO, WORLD, 50);
    loss.signal(HERO, WORLD, DEATH, D + 4200);
    assertFalse(loss.needsMarker(D + 4200));
    assertEquals(D, loss.ready(D + 4200));
    loss.confirmed();
    assertEquals(-1, loss.ready(D + 4201));
  }

  @Test public void separateDeathAfterRecoveryCanReplaceAnUnconfirmedDeath() {
    var loss = death();
    loss.health(HERO, WORLD, 50);
    loss.signal(HERO, WORLD, DEATH, D + 9000);
    assertTrue(loss.needsMarker(D + 9000));
    loss.marked(D + 9000);
    loss.health(HERO, WORLD, 0);
    loss.signal(HERO, WORLD, DEATH, D + 13_200);
    assertFalse(loss.needsMarker(D + 13_200));
    loss.signal(HERO, WORLD, ANNOUNCEMENT, D + 13_250);
    assertEquals(D + 9000, loss.ready(D + 13_250));
  }
}
