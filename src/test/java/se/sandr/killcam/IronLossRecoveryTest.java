package se.sandr.killcam;

import static org.junit.Assert.*;
import net.runelite.api.vars.AccountType;
import org.junit.Test;

public class IronLossRecoveryTest {
  private static final String HERO = "Iron Test";
  private static final int WORLD = 300;
  private static final int FIRST = ReplayFixture.DEATH;
  private static final int SECOND = FIRST + 18000;

  private static KillCamRuntime.Sample sample(int time, int kind, boolean later) {
    var s = ReplayFixture.sample(time, 243);
    s.name = HERO;
    s.hcw = false;
    s.kind = kind;
    s.rich = true;
    if (later) s.state.actor.x += 64;
    return s;
  }

  @Test public void actualIronLossAfterProtectedDeathUsesSecondFight() throws Exception {
    for (boolean group : new boolean[]{false, true}) {
      var iron = new IronLoss();
      var recorder = new ReplayRecorder();
      int kind = group ? ReplayDetails.HCGIM : ReplayDetails.HCIM;
      var account = group ? AccountType.HARDCORE_GROUP_IRONMAN : AccountType.HARDCORE_IRONMAN;
      iron.update(HERO, WORLD, account, 0, 0);
      for (int t = 0; t <= FIRST + ReplayClip.AFTER; t += 100) {
        var s = sample(t, kind, false);
        recorder.sample(t, s);
        if (s.death) iron.marked(t);
        iron.health(HERO, WORLD, s.state.hp);
      }
      assertNull(recorder.finish(FIRST + ReplayClip.AFTER));
      assertEquals(-1, iron.ready(FIRST + ReplayClip.AFTER));
      assertFalse(iron.nextDeath(HERO, WORLD, 50, FIRST + 6000));
      for (int t = SECOND - FIRST; t < SECOND; t += 100) {
        var s = sample(t - SECOND + FIRST, kind, true);
        recorder.sample(t, s);
        iron.health(HERO, WORLD, s.state.hp);
      }
      iron.update(HERO, WORLD, account, 0, SECOND - 100);
      assertTrue(iron.nextDeath(HERO, WORLD, 0, SECOND));
      assertFalse(iron.marked());
      var fatal = sample(FIRST, kind, true);
      assertTrue(recorder.sample(SECOND, fatal));
      iron.marked(SECOND);
      iron.health(HERO, WORLD, 0);
      if (group) {
        iron.update(HERO, WORLD, account, 1, SECOND + 100);
        iron.message("Another has lost a group life", SECOND + 120);
        assertEquals(-1, iron.ready(SECOND + 150));
        iron.message("You have lost a life for your group.", SECOND + 160);
      } else {
        iron.update(HERO, WORLD, AccountType.IRONMAN, 0, SECOND + 100);
      }
      assertEquals(SECOND, iron.ready(SECOND + 200));
      recorder.confirm(SECOND + 200, iron.ready(SECOND + 200));
      iron.confirmed();
      for (int offset = 100; offset <= ReplayClip.AFTER; offset += 100)
        recorder.sample(SECOND + offset, sample(FIRST + offset, kind, true));
      var clip = recorder.finish(SECOND + ReplayClip.AFTER);
      assertNotNull(clip);
      assertTrue(clip.normalWorld);
      assertFalse(clip.unconfirmed);
      assertEquals(kind, clip.kind);
      assertEquals(fatal.state.actor.x, clip.origin.x);
      assertEquals(0, clip.availableFrom);
      assertTrue(clip.frames.stream().anyMatch(f -> f.time < 10000 && f.state.shot != null));
      assertNull(recorder.finish(SECOND + 5000));
    }
  }

  @Test public void protectedDeathAloneCanBeSavedButNeverShared() throws Exception {
    for (int kind : new int[]{ReplayDetails.HCIM, ReplayDetails.HCGIM}) {
      var recorder = new ReplayRecorder();
      for (int t = 0; t <= FIRST + ReplayClip.AFTER; t += 100)
        recorder.sample(t, sample(t, kind, false));
      assertNull(recorder.finish(FIRST + ReplayClip.AFTER));
      var protectedClip = recorder.finish(FIRST + ReplayRecorder.CONFIRM_WINDOW + 1);
      assertNotNull(protectedClip);
      assertTrue(protectedClip.unconfirmed);
      assertFalse(ReplayCodec.eligibleForRelay(protectedClip));
      assertThrows(java.io.IOException.class,
          () -> ReplayCodec.encodeForRelay(protectedClip, true, ReplayCodec.STANDARD_LIMIT, true));
    }
  }

  @Test public void recoveryMustBeObservedAndBelongToSameCharacterAndWorld() {
    var iron = new IronLoss();
    iron.update(HERO, WORLD, AccountType.HARDCORE_IRONMAN, 0, 0);
    iron.marked(1000);
    iron.health(HERO, WORLD, 0);
    iron.health("Other", WORLD, 50);
    iron.health(HERO, WORLD+1, 50);
    assertFalse(iron.nextDeath(HERO, WORLD, 0, 6000));
    iron.health(HERO, WORLD, 50);
    assertFalse(iron.nextDeath(HERO, WORLD, 50, 7000));
    assertFalse(iron.nextDeath("Other", WORLD, 0, 7100));
    assertFalse(iron.nextDeath(HERO, WORLD+1, 0, 7100));
    assertTrue(iron.nextDeath(HERO, WORLD, 0, 7200));
  }
}
