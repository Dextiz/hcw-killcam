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
    var active = stub(net.runelite.api.ActorSpotAnim.class, method -> {
      switch (method) {
        case "getId": return 369;
        case "getStartCycle": return 500;
        case "getFrame": return 2;
        case "getHeight": return 44;
        default: return null;
      }
    });
    AtomicInteger reads = new AtomicInteger();
    AtomicInteger names = new AtomicInteger();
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
          case "getSpotAnims":
            return stub(net.runelite.api.IterableHashTable.class, m -> List.of(active).iterator());
          case "getPoseAnimation": return 819;
          case "getPoseAnimationFrame": return 3;
          case "getIdlePoseAnimation": return 808;
          case "getName": names.incrementAndGet(); return "Demo " + index;
          case "getCombatLevel": return index == 198 ? 126 : 73;
          case "getLocalLocation": return point;
          case "getInteracting": return index == 198 ? local : null;
          case "getAnimation": return 7855;
          default: return null;
        }
      }));
    }
    ReplayCrowdCapture capture = new ReplayCrowdCapture();
    ReplayCrowd.Observation[] selected = capture.sample(local, null, 1000, 499);
    assertNotNull(selected[0].actor.motion);
    assertEquals(819, selected[0].actor.motion.movement);
    assertEquals(3, selected[0].actor.motion.frame);
    assertTrue(selected[0].actor.motion.action);
    assertNull(selected[0].actor.spots);
    assertEquals(50, selected.length);
    assertEquals("Demo 198", selected[0].localLabel);
    assertEquals("Demo 199", selected[1].localLabel);
    assertEquals(126, selected[0].combatLevel);
    assertEquals(73, selected[1].combatLevel);
    assertEquals(50,names.get());
    assertEquals(capture.key(players.get(198)), selected[0].key);
    assertEquals(capture.key(players.get(199)), selected[1].key);
    for (int i = 0; i < 17; i++) assertEquals(capture.key(players.get(i * 12)), selected[i + 2].key);
    assertEquals(-1, capture.key(players.get(11)));
    assertTrue("Location reads: " + reads, reads.get() <= players.size() + 2 * selected.length);
    var effects = capture.sample(local,null,1100,500);
    for (var entry : effects) {
      assertEquals(1, entry.actor.spots.length);
      assertEquals(369, entry.actor.spots[0].id);
      assertEquals(44, entry.actor.spots[0].height);
    }
    assertEquals("Names must not be looked up on every sample",50,names.get());
    for (int i = 0; i < 80; i++) {
      int idx = i;
      npcs.add(stub(NPC.class, method -> {
        switch (method) {
          case "getWorldView": return view;
          case "getWorldLocation": return new WorldPoint(3200 + idx % 12,3200,0);
          case "getLocalLocation": return point;
          case "getId": return 70 + idx;
          default: return null;
        }
      }));
    }
    var full = capture.sample(local,npcs.get(79),1200,501);
    assertEquals(100,full.length);
    assertEquals(149,full[0].npc);
    assertEquals("Demo 198",full[50].localLabel);
    assertEquals("Demo 199",full[51].localLabel);
    assertEquals(100,java.util.Arrays.stream(full).mapToInt(a->a.key).distinct().count());
    assertEquals(50,java.util.Arrays.stream(full).filter(a->a.npc>=0).count());
    int before = reads.get();
    var projectile = stub(net.runelite.api.Projectile.class, method -> {
      switch(method) {
        case "getSourceActor": return players.get(0);
        case "getTargetActor": return local;
        case "getStartCycle": return 501;
        case "getEndCycle": return 530;
        case "getId": return 156;
        default: return null;
      }
    });
    assertNotNull(capture.shot(projectile,local,501));
    var marked = capture.sample(local,npcs.get(79),1210,501);
    assertTrue("Extra position reads after a projectile: " + (reads.get()-before), reads.get()-before < 5);
    assertEquals("Demo 0", marked[52].combatant);
    assertNull(full[52].combatant);
    assertSame(full[51],marked[51]);
  }

  @Test public void firstShotKeepsItsKeyAndStackedShootersNeedAnExplicitSource() {
    List<Player> players = new ArrayList<>();
    var view = stub(WorldView.class, method -> {
      if (method.equals("players")) return stub(IndexedObjectSet.class, m -> players.iterator());
      if (method.equals("npcs")) return stub(IndexedObjectSet.class, m -> List.of().iterator());
      return null;
    });
    var look = stub(PlayerComposition.class, method -> {
      if (method.equals("getEquipmentIds")) return new int[12];
      if (method.equals("getColors")) return new int[5];
      return null;
    });
    var origin = new WorldPoint(3200,3200,0);
    for (int i = 0; i < 3; i++) {
      int id = i;
      players.add(stub(Player.class, method -> {
        switch (method) {
          case "getName": return "Test " + id;
          case "getWorldView": return view;
          case "getPlayerComposition": return look;
          case "getWorldLocation": return id == 1 ? new WorldPoint(3201,3200,0) : origin;
          case "getLocalLocation": return new LocalPoint((id == 1 ? 3201 : 3200)*128,3200*128,0);
          case "getInteracting": return id == 1 ? null : players.get(0);
          default: return null;
        }
      }));
    }
    Player local = players.remove(0), target = players.get(0);
    var shot = stub(net.runelite.api.Projectile.class, method -> {
      switch (method) {
        case "getTargetActor": return target;
        case "getSourcePoint": return origin;
        case "getStartCycle": return 100;
        case "getEndCycle": return 125;
        case "getId": return 118;
        default: return null;
      }
    });
    var capture = new ReplayCrowdCapture();
    var first = capture.shot(shot,local,100,local);
    assertTrue(first.target >= 0);
    capture.sample(local,null,1000,100);
    assertEquals(first.target,capture.key(target));
    assertNull(capture.shooter(shot,local));
  }

  @Test public void changedEquipmentAndDyesNeverRewriteEarlierAppearances() {
    int[] equipment = new int[12];
    int[] colors = new int[5];
    short[] dye = {50};
    var overrides = new net.runelite.api.ColorTextureOverride[12];
    var composition = stub(PlayerComposition.class, method -> {
      switch(method) {
        case "getEquipmentIds": return equipment;
        case "getColors": return colors;
        case "getColorTextureOverrides": return overrides;
        default: return null;
      }
    });
    var plain=CacheRequest.Look.from(composition);
    assertTrue(plain.matches(composition));
    equipment[3]=2048+861;
    assertFalse(plain.matches(composition));
    assertEquals(0,plain.slots[3]);
    var bow=CacheRequest.Look.from(composition);
    overrides[3] = stub(net.runelite.api.ColorTextureOverride.class,
        method -> method.equals("getColorToReplaceWith") ? dye : null);
    assertFalse(bow.matches(composition));
    var dyed=CacheRequest.Look.from(composition);
    assertTrue(dyed.matches(composition));
    dye[0]=100;
    assertFalse(dyed.matches(composition));
    assertEquals(50,dyed.dyes[3][0]);
    overrides[3]=null;
    assertTrue(bow.matches(composition));
    colors[2]=6;
    assertFalse(bow.matches(composition));
  }

  @Test public void instanceMapUsesVisibleTileEvenWhenTheServerHasCrossedAChunkBoundary() {
    int[][][] templates = new int[1][13][13];
    for (int x = 0; x < 13; x++) for (int y = 0; y < 13; y++)
      templates[0][x][y] = (157 + x) << 14 | (1191 + y) << 3;
    WorldView view = stub(WorldView.class, method -> {
      switch (method) {
        case "isInstance": return true;
        case "getInstanceTemplateChunks": return templates;
        case "getBaseX": return 12208;
        case "getBaseY": return 16184;
        default: return null;
      }
    });
    for (int[] step : new int[][] {{55,52,56,53}, {56,48,55,47}, {50,56,50,54}, {51,51,51,51}}) {
      LocalPoint point = new LocalPoint(step[0] * 128 + 64, step[1] * 128 + 12, 0);
      Player player = stub(Player.class, method -> {
        switch (method) {
          case "getWorldView": return view;
          case "getLocalLocation": return point;
          case "getWorldLocation": return new WorldPoint(12208 + step[2], 16184 + step[3], 0);
          default: return null;
        }
      });
      var actor = KillCamRuntime.ActorData.from(player, true);
      var sample = new KillCamRuntime.Sample();
      sample.state.actor = actor;
      sample.plane = player.getWorldLocation().getPlane();
      sample.captureInstance(player.getWorldView(), null);
      int[] chunks = sample.chunks;
      assertEquals(12208 + step[0], actor.x);
      assertEquals(16184 + step[1], actor.y);
      assertEquals(templates[0][step[0] >> 3][step[1] >> 3], chunks[12]);
    }
  }

  @Test public void departedActorLosesItsKeyAndAppearanceButKeepsBoundedFightEvidence() {
    List<Player> players = new ArrayList<>();
    Player[] target = new Player[1];
    WorldView view = stub(WorldView.class, method -> {
      if (method.equals("players")) return stub(IndexedObjectSet.class, m -> players.iterator());
      if (method.equals("npcs")) return stub(IndexedObjectSet.class, m -> List.of().iterator());
      return null;
    });
    var tile = new WorldPoint(3200,3200,0);
    var loc = new LocalPoint(128,128,0);
    Player local = stub(Player.class, method -> {
      if (method.equals("getWorldView")) return view;
      if (method.equals("getWorldLocation")) return tile;
      if (method.equals("getInteracting")) return target[0];
      return null;
    });
    PlayerComposition look = stub(PlayerComposition.class, method -> {
      if (method.equals("getEquipmentIds")) return new int[12];
      if (method.equals("getColors")) return new int[5];
      return null;
    });
    AtomicInteger names = new AtomicInteger();
    target[0] = stub(Player.class, method -> {
      switch (method) {
        case "getWorldView": return view;
        case "getWorldLocation": return tile;
        case "getLocalLocation": return loc;
        case "getPlayerComposition": return look;
        case "getInteracting": return local;
        case "getName": names.incrementAndGet(); return "Example";
        default: return null;
      }
    });
    var capture = new ReplayCrowdCapture();
    players.add(target[0]);
    var first = capture.sample(local,null,1000,500);
    assertEquals(1,first.length);
    int oldKey = first[0].key;
    assertTrue(capture.recentlyFought(target[0],1000));
    players.clear();
    capture.rosterChanged(); capture.sampleChanged();
    assertEquals(0,capture.sample(local,null,1200,510).length);
    assertEquals(-1,capture.key(target[0]));
    assertTrue(capture.recentlyFought(target[0],1200));
    players.add(target[0]);
    capture.rosterChanged(); capture.sampleChanged();
    var returned = capture.sample(local,null,1400,520);
    assertNotEquals(oldKey,returned[0].key);
    assertEquals(oldKey,first[0].key);
    assertEquals(2,names.get());
    assertFalse(capture.recentlyFought(target[0],1400 + ReplayClip.BEFORE + 1));
  }

  private static <T> T stub(Class<T> type, Function<String, Object> get) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
      Object result = get.apply(method.getName());
      if (result == null && method.getReturnType() == int.class) return 0;
      return result;
    }));
  }
}
