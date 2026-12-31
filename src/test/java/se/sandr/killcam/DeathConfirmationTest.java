package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.DeathConfirmation.Signal.*;

import org.junit.Test;

public class DeathConfirmationTest {
  @Test public void everyOrderAndDuplicateSignalsConfirmOnlyOnce() {
    for (var first : DeathConfirmation.Signal.values()) {
      for (var second : DeathConfirmation.Signal.values()) {
        if (first == second) continue;
        var loss = new DeathConfirmation();
        loss.signal("Test Hero", 655, first, 1000, false);
        if (loss.needsMarker(1000)) loss.marked(1000);
        assertEquals(-1, loss.ready(1000));
        loss.signal("test_hero", 655, second, 1600, false);
        if (loss.needsMarker(1600)) loss.marked(1600);
        long anchor = first == DEATH ? 1000 : 1600;
        assertEquals(anchor, loss.ready(1600));
        loss.signal("Test\u00a0Hero", 655, DEATH, 1800, false);
        assertFalse(loss.needsMarker(1800));
        assertEquals(anchor, loss.ready(1900));
        loss.confirmed();
        for (var duplicate : DeathConfirmation.Signal.values()) {
          loss.signal("Test Hero", 655, duplicate, 9500, false);
          assertFalse(loss.needsMarker(9500));
          assertEquals(-1, loss.ready(9500));
        }
      }
    }
  }

  @Test public void loadingCanOnlyCompleteSignalsForTheKnownCharacterAndWorld() {
    var loss = new DeathConfirmation();
    loss.duringLoad(655, ANNOUNCEMENT, "Test Hero", 10);
    assertFalse(loss.active(10));
    loss.signal("Test Hero", 655, DEATH, 1000, false);
    loss.marked(1000);
    loss.duringLoad(655, ANNOUNCEMENT, "Someone", 1150);
    loss.duringLoad(656, ANNOUNCEMENT, "Test Hero", 1250);
    assertEquals(-1, loss.ready(1250));
    loss.duringLoad(655, ANNOUNCEMENT, "Test_Hero", 1500);
    assertEquals(1000, loss.ready(1500));
    assertFalse(loss.active(61001));
    assertFalse(loss.matches("Test Hero", 655));
    loss.signal("Test Hero", 655, CHOICE, 62000, false);
    assertFalse(loss.active(67001));
    loss.signal("Test Hero", 655, DEATH, 68000, false);
    loss.marked(68000);
    assertEquals(-1, loss.ready(68000));
  }

  @Test public void ignoresUncorroboratedStaleAndCrossSessionSignals() {
    var loss = new DeathConfirmation();
    loss.signal("Test Hero", 655, ANNOUNCEMENT, 100, false);
    assertFalse(loss.needsMarker(100));
    loss.signal("Test Hero", 655, DEATH, 5200, false);
    loss.marked(5200);
    assertEquals(-1, loss.ready(5200));
    loss.signal("Test Hero", 655, ANNOUNCEMENT, 20201, false);
    assertEquals(-1, loss.ready(20201));
    loss.signal("Other", 655, CHOICE, 20300, false);
    assertEquals(-1, loss.ready(20300));
    loss.signal("Test Hero", 656, DEATH, 20500, false);
    loss.marked(20500);
    loss.duringLoad(655, CHOICE, null, 21000);
    assertEquals(-1, loss.ready(21000));
    loss.reset();
    loss.signal("Test Hero", 656, CHOICE, 21200, false);
    assertEquals(-1, loss.ready(21200));
    loss.reset();
    loss.signal("Test Hero", 656, DEATH, 22500, false);
    loss.marked(22500);
    loss.duringLoad(656, CHOICE, null, 82000);
    assertEquals(22500, loss.ready(82000));
    assertEquals(-1, loss.ready(82501));
  }
}
