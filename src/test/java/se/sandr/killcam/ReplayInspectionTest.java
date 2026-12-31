package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayGround.*;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class ReplayInspectionTest {
  private final ReplayTargets frame = new ReplayTargets(8);
  private final ReplayClip clip = new ReplayClip();
  private final Rectangle image = new Rectangle(27, 39, 40, 20);

  private List<String> click(int time) {
    return frame.inspect(new Point(42, 51), image, 4, 2, clip, time);
  }

  @Test public void showsBothActorsAndOnlyTheStackAtTheDisplayedTime() {
    clip.origin = new ReplayClip.Location(0, 0, 3200, 3200, null);
    int tile = RADIUS * SIDE + RADIUS;
    clip.loot.drops.add(new ReplayLoot.Drop(tile, 995, 3400, 1200, 2400));
    clip.loot.drops.add(new ReplayLoot.Drop(tile + 1, 995, 5, 1200, 2400));
    frame.items = Map.of(995, "<col=ff9040>Coins</col>");
    frame.actor(-1, "Player", 3200.5f, 3200.5f, 0);
    frame.pixels[5] = (short) frame.actor(10, "<col=00ffff>Guard</col>", 3200.25f, 3200.1f, 21);
    var actors = List.of("Examine Guard  (level-21)", "Examine Player");
    assertEquals(actors, click(1199));
    assertEquals(List.of(actors.get(0), actors.get(1), "Examine Coins (3,400)"), click(1200));
    assertEquals(actors, click(2400));
    assertEquals(3, click(2399).size());
    frame.reset(8);
    assertTrue(click(1200).isEmpty());
  }

  @Test public void keepsOppositeCornersDistinctAndHandlesMissingNamesAndLargeQuantities() {
    int far = SIDE * SIDE - 1;
    clip.loot.drops.add(new ReplayLoot.Drop(0, 995, 3000000000L, 0, 1000));
    clip.loot.drops.add(new ReplayLoot.Drop(far, 537, 1, 0, 1000));
    frame.pixels[5] = (short) ~far;
    assertEquals(List.of("Examine Item #537"), click(0));
    frame.pixels[5] = (short) ~0;
    assertEquals(List.of("Examine Item #995 (3,000,000,000)"), click(0));
    frame.pixels[5] = 0;
    assertTrue(click(0).isEmpty());
  }
}
