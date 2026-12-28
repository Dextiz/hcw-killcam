package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Projectile;
import net.runelite.api.WorldView;
import net.runelite.api.WorldType;
import net.runelite.api.events.ProjectileMoved;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayProjectileTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private final WorldPoint player = new WorldPoint(3223, 3218, 0), origin = new WorldPoint(3229, 3219, 0);
  private final WorldView view = stub(WorldView.class, method -> null);
  private final NPC boss = stub(NPC.class, method -> {
    switch (method) {
      case "getId": return NpcID.SNAKEBOSS_BOSS_RANGED;
      case "getWorldView": return view;
      case "getWorldLocation": return origin;
      case "getWorldArea": return new WorldArea(3227, 3217, 5, 5, 0);
      default: return null;
    }
  });
  private final Player local = stub(Player.class, method -> {
    switch (method) {
      case "getWorldLocation": return player;
      case "getInteracting": return boss;
      case "getWorldView": return view;
      default: return null;
    }
  });

  private static <T> T stub(Class<T> type, Function<String, Object> get) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, method, args) -> get.apply(method.getName())));
  }

  private static Projectile projectile(int id, Actor source, Actor target, WorldPoint from, WorldPoint to) {
    return stub(Projectile.class, method -> {
      switch (method) {
        case "getSourceActor": return source;
        case "getTargetActor": return target;
        case "getSourcePoint": return from;
        case "getTargetPoint": return to;
        case "getId": return id;
        case "getStartCycle": return 100;
        case "getEndCycle": return 141;
        default: return null;
      }
    });
  }

  @Test public void tracksCombatEveryClientTickWithoutIncreasingIdleSampling() {
    var idle = stub(Player.class, method -> method.equals("getHealthRatio") ? -1 : null);
    assertEquals(40, KillCamRuntime.motionInterval(idle, null));
    assertEquals(0, KillCamRuntime.motionInterval(local, boss));
    var attacker = stub(NPC.class, method -> method.equals("getInteracting") ? idle : null);
    assertEquals(0, KillCamRuntime.motionInterval(idle, attacker));
    var hurt = stub(Player.class, method -> method.equals("getHealthRatio") ? 0 : null);
    assertEquals(0, KillCamRuntime.motionInterval(hurt, null));
    var pvp = stub(Player.class, method -> method.equals("getInteracting") ? idle : null);
    assertEquals(0, KillCamRuntime.motionInterval(pvp, null));
  }

  @Test public void oneMovementEventIsEnoughForLateTargetsAndGroundShots() throws Exception {
    var runtime = new KillCamRuntime();
    var cycle = new AtomicInteger(100);
    var target = new AtomicReference<Actor>();
    var client = stub(Client.class, method -> {
      switch (method) {
        case "getGameState": return GameState.LOGGED_IN;
        case "getWorldType": return EnumSet.of(WorldType.HARDCORE_MAIN);
        case "getLocalPlayer": return local;
        case "getGameCycle": return cycle.get();
        default: return null;
      }
    });
    try (var engine = new ReplayEngine(stub(ReplayEngine.Listener.class, m -> null))) {
      field(runtime, "engine").set(runtime, engine);
      field(runtime, "client").set(runtime, client);
      field(runtime, "nextMotion").setLong(runtime, Long.MAX_VALUE);
      var projectiles = (ProjectileCapture) field(runtime, "projectiles").get(runtime);
      var event = new ProjectileMoved();
      var ground = projectile(SpotanimID.FIREWAVE_TRAVEL, local, null, player, origin);
      event.setProjectile(ground);
      runtime.onProjectileMoved(event);
      var aimed = stub(Projectile.class, method -> {
        switch (method) {
          case "getSourceActor": return local;
          case "getTargetActor": return target.get();
          case "getSourcePoint": return player;
          case "getTargetPoint": return origin;
          case "getId": return SpotanimID.FIREWAVE_TRAVEL;
          case "getStartCycle": return 100;
          case "getEndCycle": return 141;
          default: return null;
        }
      });
      event.setProjectile(aimed);
      runtime.onProjectileMoved(event);
      runtime.onProjectileMoved(event);
      assertEquals(2, projectiles.pending());
      assertTrue(projectiles.recorded() == 0);
      target.set(boss);
      cycle.incrementAndGet();
      runtime.onClientTick(null);
      assertTrue(projectiles.pending() == 0);
      assertEquals(2, projectiles.recorded());
      assertSame(boss, field(runtime, "opponent").get(runtime));
      runtime.onProjectileMoved(event);
      assertEquals(2, projectiles.recorded());
    }
  }

  @Test public void suspendingMeasuredViewKeepsTheDelayedRoleAndNeverDuplicatesIt() {
    var target = new AtomicReference<Actor>();
    var projectile = stub(Projectile.class, method -> {
      switch (method) {
        case "getSourceActor": return local;
        case "getTargetActor": return target.get();
        case "getSourcePoint": return player;
        case "getTargetPoint": return origin;
        case "getId": return SpotanimID.FIREWAVE_TRAVEL;
        case "getStartCycle": return 100;
        case "getEndCycle": return 141;
        case "getSourceLevel": case "getTargetLevel": return 0;
        case "getX": return 1024d;
        case "getY": return 2048d;
        case "getZ": return -350d;
        case "getOrientation": return 1536;
        default: return null;
      }
    });
    var records = new AtomicInteger();
    var capture = new ProjectileCapture(new ReplayCrowdCapture(), (shot, additional, npc) -> {
      assertNotNull(shot);
      assertSame(boss, npc);
      records.incrementAndGet();
    });
    var buffer = new PovTrack.Buffer();
    buffer.put(PovTrack.CAM, 0, 0,0,0,256,320,512,0,0,512,334,765,503);
    capture.moved(projectile, local, 100);
    assertEquals(1, capture.pending());
    capture.observe(java.util.List.of(projectile), 100, 0, 1024, 2048, -240, 0, buffer);
    capture.suspend();
    assertEquals(1, capture.pending());
    target.set(boss);
    capture.retry(local, 101);
    capture.moved(projectile, local, 101);
    assertEquals(0, capture.pending());
    assertEquals(1, capture.recorded());
    assertEquals(1, records.get());
    capture.observe(java.util.List.of(projectile), 101, 0, 1024, 2048, -240, 20, buffer);
    var tape = buffer.take(0, 0);
    assertEquals(2, tape.total(PovTrack.PROJECTILE));
    assertEquals(1, tape.rows(PovTrack.PROJECTILE).get(0).v[PovProjectiles.KEY]);
    assertEquals(2, tape.rows(PovTrack.PROJECTILE).get(1).v[PovProjectiles.KEY]);
    capture.retire(142);
    assertEquals(0, capture.recorded());
  }

  private static java.lang.reflect.Field field(KillCamRuntime runtime, String name) throws Exception {
    var field = runtime.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  @Test public void capturesZulrahWithMissingSourceAndPreservesRealFlightTiming() throws Exception {
    var capture = new ReplayCrowdCapture();
    var orb = projectile(SpotanimID.SNAKEBOSS_ORB, null, local, origin, player);
    var shot = capture.shot(orb, local, 102);
    assertNotNull(shot);
    assertTrue("Source-less orb discarded during public filtering", shot.npcShot);
    var clip = ownDeath();
    var tracking = KillCamRuntime.playerShot(orb, local, 102, shot, capture.shooter(orb,local));
    assertNotNull(tracking);
    assertEquals(6, tracking.dx);
    assertEquals(1, tracking.dy);
    assertFalse(tracking.outgoing);
    clip.frames.get(clip.frameAt(2600)).state.shot = tracking;
    var shared = share(clip);
    assertTrue(shared.crowd.shots.isEmpty());
    var flight = FlightFixture.flight(shared, shared.frames.get(shared.frameAt(2600)),
        new ReplayMotion(shared, false), new ReplayMotion(shared, true), null);
    assertEquals(2560, flight.start);
    assertEquals(820, flight.duration);
    assertEquals(SpotanimID.SNAKEBOSS_ORB, flight.spot);
    var scene = new ReplayScene(shared);
    scene.prepareFlights();
    assertTrue(Arrays.stream(scene.assets().effects).anyMatch(e -> e.spot == flight.spot));
  }

  @Test public void keepsRealGroundTargetWhenBothActorsAreMissing() {
    var capture = new ReplayCrowdCapture();
    var to = new WorldPoint(3226, 3220, 0);
    var egg = projectile(SpotanimID.SNAKEBOSS_EGG, null, null, origin, to);
    var shot = capture.shot(egg, local, 97);
    assertNotNull("Missing tile-targeted projectile", shot);
    assertNull(KillCamRuntime.playerShot(egg, local, 97, shot, capture.shooter(egg, local)));
    assertTrue(shot.npcShot);
    assertEquals(to.getX(), shot.toX);
    assertEquals(to.getY(), shot.toY);
    assertEquals(60, shot.delay);
  }

  @Test public void explicitActorTargetsStillWorkInBothDirections() {
    var capture = new ReplayCrowdCapture();
    var incoming = projectile(SpotanimID.SNAKEBOSS_DOUBLE_ORB, boss, local, origin, player);
    var outgoing = projectile(55, local, boss, player, origin);
    var a = KillCamRuntime.playerShot(incoming, local, 97, capture.shot(incoming, local, 97), capture.shooter(incoming, local));
    var b = KillCamRuntime.playerShot(outgoing, local, 97, capture.shot(outgoing, local, 97), capture.shooter(outgoing, local));
    assertFalse(a.outgoing);
    assertTrue(b.outgoing);
    assertEquals(SpotanimID.SNAKEBOSS_DOUBLE_ORB, a.id);
    assertEquals(55, b.id);
    assertEquals(6, a.dx);
    assertEquals(6, b.dx);
    assertEquals(60, b.delay);
  }

  @Test public void doesNotAttributeOtherShotsToTheBoss() throws Exception {
    var capture = new ReplayCrowdCapture();
    var bystander = stub(Player.class, method -> method.equals("getName") ? "Other" : null);
    int orb = SpotanimID.SNAKEBOSS_ORB;
    var clip = ownDeath();
    for (Projectile p : new Projectile[] {
        projectile(orb, bystander, local, origin, player),
        projectile(orb, null, local, new WorldPoint(3222, 3218, 0), player),
        projectile(orb, null, local, new WorldPoint(3229, 3219, 1), player),
        projectile(orb, null, bystander, origin, player),
        projectile(55, null, local, origin, player),
        projectile(orb, null, local, null, player)
    }) {
      var shot = capture.shot(p, local, 100);
      assertNull(KillCamRuntime.playerShot(p, local, 100, shot, capture.shooter(p, local)));
      if (shot != null) {
        assertFalse(shot.npcShot);
        clip.crowd.shots.add(shot.at(1000));
      }
    }
    assertTrue(share(clip).crowd.shots.isEmpty());
  }

  @Test public void delayedShareAfterRestartKeepsOnlyNpcShots() throws Exception {
    var clip = ownDeath();
    clip.crowd.shots.add(new ReplayCrowd.Shot(1000, SpotanimID.SNAKEBOSS_EGG, 40, 800,
        3229, 3219, 3226, 3220, null, true));
    clip.crowd.shots.add(new ReplayCrowd.Shot(1400, 55, 0, 700, 3228, 3219, 3226, 3220, "Other"));
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var entry = new FavoriteReplays(() -> root).save(new RecentDeaths.Death(
        UUID.randomUUID(), clip, ReplayCodec.encode(clip), 123456L, 0, true, true));
    var reopened = new FavoriteReplays(() -> root);
    assertEquals(2, reopened.open(entry).crowd.shots.size());
    var shared = share(reopened.openForSharing(entry));
    assertEquals(1, shared.crowd.shots.size());
    assertEquals(SpotanimID.SNAKEBOSS_EGG, shared.crowd.shots.get(0).effect);
    assertNull(shared.crowd.shots.get(0).combatant);
    assertArrayEquals(ReplayCodec.encode(share(clip)), ReplayCodec.encode(shared));
  }

  @Test public void tileSourceOnOurTileAndActualTargetSurvivesPublicSharing() throws Exception {
    var capture = new ReplayCrowdCapture();
    var bolt = projectile(SpotanimID.WINDBOLT_TRAVEL, null, boss, player, origin);
    var source = capture.shooter(bolt,local);
    assertSame(local,source);
    var direct = KillCamRuntime.playerShot(bolt, local, 103, capture.shot(bolt,local,103,source), source);
    assertTrue(direct.outgoing);
    assertEquals(-60,direct.delay);
    var clip = ownDeath();
    clip.frames.get(clip.frameAt(2600)).state.shot = direct;
    var shared = share(clip);
    var saved = shared.frames.get(shared.frameAt(2600)).state.shot;
    assertEquals(SpotanimID.WINDBOLT_TRAVEL,saved.id);
    assertEquals(820,saved.duration);
    assertTrue(saved.outgoing);
    assertTrue(shared.crowd.shots.isEmpty());
  }

  @Test public void tileSourceTracksOnlyAnEngagedPlayerAndPreservesExplicitSources() {
    var capture = new ReplayCrowdCapture();
    var opponent = stub(Player.class, method -> {
      switch(method) {
        case "getName": return "Fighter 0";
        case "getWorldView": return view;
        case "getWorldLocation": return origin;
        default: return null;
      }
    });
    var attacking = stub(Player.class, method -> {
      switch(method) {
        case "getInteracting": return opponent;
        case "getWorldView": return view;
        case "getWorldLocation": return player;
        default: return null;
      }
    });
    var bolt = projectile(118,null,opponent,player,origin);
    assertNull(capture.shooter(bolt,local));
    assertSame(attacking,capture.shooter(bolt,attacking));
    var shot = capture.shot(bolt,attacking,97);
    assertEquals("Fighter 0",shot.combatant);
    assertTrue(shot.target >= 0);
    assertEquals(capture.key(opponent),shot.target);
    assertEquals(60,shot.delay);
    assertNull(capture.shooter(projectile(118,null,null,player,origin),attacking));
    assertNull(capture.shooter(projectile(118,null,opponent,origin,player),attacking));
    assertNull(capture.shooter(projectile(118,null,opponent,new WorldPoint(3223,3218,1),origin),attacking));
    assertSame(boss,capture.shooter(projectile(118,boss,opponent,player,origin),attacking));
  }

  private static ReplayClip ownDeath() {
    var clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    return clip;
  }

  private static ReplayClip share(ReplayClip local) throws Exception {
    return ReplayCodec.decode(ReplayCodec.encodeForRelay(local, true, ReplayCodec.LIMIT, true));
  }
}
