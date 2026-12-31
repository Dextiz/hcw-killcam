package se.sandr.killcam;

import static org.junit.Assert.*;
import org.junit.Test;

public class ProjectilePathsTest {
  @Test public void eachMeasuredPathReplacesOnlyOneMatchingFlight() {
    var paths = new PovProjectiles.Paths();
    paths.add(42, 100, 600, 128, 256);
    assertFalse(paths.match(42, 100, 600, 1024, 256));
    assertFalse(paths.match(42, 300, 600, 128, 256));
    assertFalse(paths.match(43, 100, 600, 128, 256));
    assertTrue(paths.match(42, 120, 600, 135, 250));
    assertFalse(paths.match(42, 120, 600, 135, 250));
    paths.add(42, 100, 600, 128, 256);
    paths.clear();
    assertFalse(paths.match(42, 100, 600, 128, 256));
    assertEquals(2048f, PovProjectiles.turn(2040, 8, .5f), .001f);
  }
}
