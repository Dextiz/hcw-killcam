package se.sandr.killcam;

import static org.junit.Assert.*;

import org.junit.Test;

public class AssetJobTest {
  @Test public void effectsAndSceneryGetTurnsEvenWhenActorPosesFillTheBudget() {
    int[] loaded = new int[3];
    AssetJob.ModelQueue queue = new AssetJob.ModelQueue(
        () -> ++loaded[0] <= 1788, () -> ++loaded[1] <= 31, () -> ++loaded[2] <= 200);
    for (int slots = 0; slots < 90; slots++) assertTrue(queue.advance());
    assertArrayEquals(new int[] {30, 30, 30}, loaded);
  }

  @Test public void unavailableEffectsRetryWithoutBlockingReadyActorsOrScenery() {
    boolean[] ready = {false};
    StringBuilder sent = new StringBuilder();
    AssetJob.ModelQueue queue = new AssetJob.ModelQueue(
        () -> { sent.append('A'); return true; },
        () -> { if (!ready[0]) return false; sent.append('E'); return true; },
        () -> { sent.append('S'); return true; });
    for (int i = 0; i < 4; i++) assertTrue(queue.advance());
    ready[0] = true;
    for (int i = 0; i < 3; i++) assertTrue(queue.advance());
    assertEquals("ASASAES", sent.toString());
    assertFalse(new AssetJob.ModelQueue(() -> false, () -> false, () -> false).advance());
  }
}
