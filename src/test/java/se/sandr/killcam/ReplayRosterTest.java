package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import org.junit.Test;

public class ReplayRosterTest {
  @Test public void boundsLocationReadsAndKeepsCombatantsAndStableTiesInACrowd() {
    List<Player> players = new ArrayList<>();
    List<NPC> npcs = new ArrayList<>();
    WorldView view = stub(WorldView.class, method -> {
      if (method.equals("players")) return stub(IndexedObjectSet.class, m -> players.iterator());
      if (method.equals("npcs")) return stub(IndexedObjectSet.class, m -> npcs.iterator());
      return null;
    });
    PlayerComposition look = stub(PlayerComposition.class, method -> {
      if (method.equals("getEquipmentIds")) return new int[12];
      if (method.equals("getColors")) return new int[5];
      return null;
    });
    AtomicInteger reads = new AtomicInteger();
    LocalPoint point = new LocalPoint(128, 128, 0);
    Player local = stub(Player.class, method -> {
      switch (method) {
        case "getWorldLocation": return new WorldPoint(3200, 3200, 0);
        case "getWorldView": return view;
        case "getInteracting": return players.get(199);
        default: return null;
      }
    });
    for (int i = 0; i < 200; i++) {
      int index = i;
      players.add(stub(Player.class, method -> {
        switch (method) {
          case "getWorldLocation":
            reads.incrementAndGet();
            return new WorldPoint(3200 + (index >= 198 ? 12 : index % 12), 3200, 0);
          case "getWorldView": return view;
          case "getPlayerComposition": return look;
          case "getLocalLocation": return point;
          case "getInteracting": return index == 198 ? local : null;
          case "getAnimation": return -1;
          default: return null;
        }
      }));
    }
    ReplayCrowdCapture capture = new ReplayCrowdCapture();
    ReplayCrowd.Observation[] selected = capture.sample(local, null, 1000);
    assertEquals(10, selected.length);
    assertEquals(capture.key(players.get(198)), selected[0].key);
    assertEquals(capture.key(players.get(199)), selected[1].key);
    for (int i = 0; i < 8; i++) assertEquals(capture.key(players.get(i * 12)), selected[i + 2].key);
    assertEquals(-1, capture.key(players.get(96)));
    // One world position per candidate, plus validation and pose for the ten retained players.
    assertTrue("Location reads: " + reads, reads.get() <= players.size() + 2 * selected.length);
  }

  private static <T> T stub(Class<T> type, Function<String, Object> get) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
      Object result = get.apply(method.getName());
      if (result == null && method.getReturnType() == int.class) return 0;
      return result;
    }));
  }
}
