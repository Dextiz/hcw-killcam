package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.DeathConfirmation.Signal.*;
import net.runelite.api.vars.AccountType;
import org.junit.Test;

public class DeathAckTest {
  @Test public void confirmationDoesNotRearmCapture() {
    for (AccountType type : new AccountType[]{AccountType.NORMAL, AccountType.HARDCORE_IRONMAN,
        AccountType.HARDCORE_GROUP_IRONMAN}) {
      var life = new IronLoss();
      life.update("Hero", 300, type, 0, 1000);
      assertTrue(life.canCapture("Hero", 300, true));
      boolean hard = type != AccountType.NORMAL;
      life.captured("Hero", 300, 1000, hard);
      if (hard) {
        life.message("You have lost a life for your group.", 1500);
        life.update("Hero", 300, type == AccountType.HARDCORE_IRONMAN ? AccountType.IRONMAN : type, 1, 1500);
        assertEquals(1000, life.ready(1500));
        life.confirmQueued(1000);
        life.confirmResult(1000, true);
      }
      assertFalse(life.canCapture("Hero", 300, true));
      life.alive();
      assertFalse(life.canCapture("Hero", 300, false));
      assertTrue(life.canCapture("Hero", 300, true));
      assertEquals(type == AccountType.HARDCORE_GROUP_IRONMAN ? ReplayDetails.HCGIM : 0,
          life.source("Hero", 300, 2100));
      if (type == AccountType.HARDCORE_GROUP_IRONMAN) {
        life.captured("Hero", 300, 2100, true);
        assertFalse(life.canCapture("Hero", 300, true));
        life.update("Hero", 300, type, 2, 2200);
        assertEquals(-1, life.ready(2200));
        life.message("You have lost a life for your group.", 2300);
        assertEquals(2100, life.ready(2300));
      }
    }
  }

  @Test public void nextDeathCanInterruptTheFourSecondTail() throws Exception {
    var recorder = new ReplayRecorder();
    int first = ReplayFixture.DEATH, second = first + 3000;
    for (int t = 0; t <= second + ReplayClip.AFTER; t += 100) {
      var frame = ReplayFixture.sample(t, 243);
      frame.hcw = false;
      if (t > first && t < second) frame.state.hp = 50;
      if (t == second) {
        assertNotNull(ReplayCodec.encodePrivate(recorder.finish(t, true)));
        frame.death = true;
      }
      assertEquals(frame.death, recorder.sample(frame));
    }
    var clip = recorder.finish(second + ReplayClip.AFTER);
    assertEquals(second, clip.recordedAt);
    assertNotNull(ReplayCodec.encodePrivate(clip));
    assertNull(recorder.finish(second + ReplayClip.AFTER + 1));
  }

  @Test public void hcwWaitsForActualMarkerAndConfirmationAck() {
    var loss = new DeathConfirmation();
    loss.signal("Hero", 300, DEATH, 1000, false);
    loss.marked(1000, true);
    loss.markerQueued(1000);
    loss.signal("Hero", 300, ANNOUNCEMENT, 1100, false);
    assertEquals(-1, loss.ready(1100));
    loss.markerResult(999, true);
    assertEquals(-1, loss.ready(1100));
    loss.markerResult(1000, true);
    assertEquals(1000, loss.ready(1100));
    loss.confirmQueued(1000);
    assertEquals(-1, loss.ready(1300));
    loss.confirmResult(999, false);
    loss.confirmResult(1000, false);
    assertEquals(-1, loss.ready(1400));
    loss.health("Hero", 300, 50);
    loss.signal("Hero", 300, DEATH, 8000, true);
    assertTrue(loss.needsMarker(8000));
  }

  @Test public void ironNeverAcceptsRejectedMarkerOrUnacknowledgedConfirmation() {
    var iron = new IronLoss();
    iron.update("Local", 301, AccountType.HARDCORE_GROUP_IRONMAN, 0, 1000);
    iron.marked(1100);
    iron.markerQueued(1100);
    iron.message("You have lost a life for your group.", 1150);
    iron.update("Local", 301, AccountType.HARDCORE_GROUP_IRONMAN, 1, 1200);
    assertEquals(-1, iron.ready(1250));
    iron.markerResult(1100, true);
    assertEquals(1100, iron.ready(1250));
    iron.confirmQueued(1100);
    assertEquals(-1, iron.ready(1300));
    assertTrue(iron.marked());
    iron.confirmResult(1100, true);
    assertFalse(iron.marked());
    iron.update("Local", 301, AccountType.HARDCORE_GROUP_IRONMAN, 1, 2000);
    iron.marked(2100);
    iron.markerQueued(2100);
    iron.markerResult(2100, false);
    iron.message("You have lost a life for your group.", 2150);
    iron.update("Local", 301, AccountType.HARDCORE_GROUP_IRONMAN, 2, 2200);
    assertEquals(-1, iron.ready(2250));
  }
}
