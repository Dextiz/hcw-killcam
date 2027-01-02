package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.Ground.*;

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class ReplayInspectionTest {
  private final Targets frame = new Targets(8);
  private final ReplayClip clip = new ReplayClip();
  private final Rectangle image = new Rectangle(27, 39, 40, 20);
  private final Map<Integer, Color> inks = new HashMap<>();

  private List<String> click(int time) {
    inks.clear();
    return frame.inspect(new Point(42, 51), image, 4, 2, clip, time, inks);
  }

  @Test public void showsBothActorsAndOnlyTheStackAtTheDisplayedTime() {
    clip.origin = new ReplayClip.Location(0, 0, 3200, 3200, null);
    int tile = RADIUS * SIDE + RADIUS;
    clip.loot.drops.add(new Loot.Drop(tile, 995, 100001, 1200, 2400));
    clip.loot.drops.get(0).price(1);
    clip.loot.drops.add(new Loot.Drop(tile + 1, 995, 5, 1200, 2400));
    frame.items = Map.of(995, "<col=ff9040>Coins</col>");
    frame.actor(-1, "Player", 3200.5f, 3200.5f, 0);
    frame.pixels[5] = (short) frame.actor(10, "<col=00ffff>Guard</col>", 3200.25f, 3200.1f, 21);
    var actors = List.of("Examine Guard  (level-21)", "Examine Player");
    assertEquals(actors, click(1199));
    assertEquals(List.of(actors.get(0), actors.get(1), "Examine Coins (100,001)"), click(1200));
    assertEquals(Map.of(2, new Color(0x99ff99)), inks);
    assertEquals(actors, click(2400));
    assertEquals(3, click(2399).size());
    frame.reset(8);
    assertTrue(click(1200).isEmpty());
  }

  @Test public void keepsOppositeCornersDistinctAndHandlesMissingNamesAndLargeQuantities() {
    int far = SIDE * SIDE - 1;
    clip.loot.drops.add(new Loot.Drop(0, 995, 3000000000L, 0, 1000));
    clip.loot.drops.add(new Loot.Drop(far, 537, 1, 0, 1000));
    frame.pixels[5] = (short) ~far;
    assertEquals(List.of("Examine Item #537"), click(0));
    frame.pixels[5] = (short) ~0;
    assertEquals(List.of("Examine Item #995 (3,000,000,000)"), click(0));
    frame.pixels[5] = 0;
    assertTrue(click(0).isEmpty());
  }
}
