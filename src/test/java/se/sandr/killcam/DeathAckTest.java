package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.DeathConfirmation.Signal.*;
import net.runelite.api.vars.AccountType;
import org.junit.Test;

public class DeathAckTest {
  @Test public void delayedDeathMessageRequiresANewLife() {
    var life = new DeathConfirmation();
    life.begin("hero", 300);
    life.marked(0, true);
    assertFalse(life.localDeathAllowed("Hero", 300, 0, 4169));
    life.health("Hero", 300, 99);
    assertFalse(life.localDeathAllowed("Hero", 300, 99, 5000));
    assertTrue(life.localDeathAllowed("Hero", 300, 0, 6000));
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
