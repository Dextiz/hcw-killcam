package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import org.junit.Test;

public class ReplayBoundaryTest {
  @Test public void leaveAndCloseSurviveSaturatedCaptureAndDeathQueues() throws Exception {
    var rendered = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var ended = new CountDownLatch(1);
    var listener = new ReplayEngine.Listener() {
      int scene;
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        ReplayFixture.loadPlayer(assets);
        assets.ready();
      }
      public void open(int id, ReplayClip clip, boolean cached) { scene = id; }
      public void frame(ReplayRaster pixels) {
        rendered.countDown();
        try {
          resume.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
        }
      }
      public void end() { ended.countDown(); }
      public void notice(String notice) { fail(notice); }
      public void death() { fail("Unexpected death alert"); }
    };
    try (var engine = new ReplayEngine(listener)) {
      engine.playDemo(ReplayDemo.GAUNTLET, 243);
      assertTrue(rendered.await(5, TimeUnit.SECONDS));
      try {
        var sample = ReplayFixture.pkSample(1000, 243);
        assertTrue(engine.observe(1000, sample));
        for (int i = 1; i < 256; i++) engine.pulse(1000);
        assertFalse(engine.observe(1000, sample));
        for (int i = 0; i < 8; i++) assertTrue(engine.confirm(1000, 1000));
        assertFalse(engine.confirm(1000, 1000));
        engine.leave(1100);
        engine.control(listener.scene, 'x', 0, 0);
      } finally {
        resume.countDown();
      }
      assertTrue("Viewer remained open", ended.await(5, TimeUnit.SECONDS));
      // Closing the viewer does not clear combat. The preceding leave must have done so.
      var field = ReplayEngine.class.getDeclaredField("recorder");
      field.setAccessible(true);
      var recorder = (ReplayRecorder) field.get(engine);
      assertNull(recorder.forkForPk(1200, ReplayFixture.pkSample(1200, 243), "Mega Hard"));
    }
  }

  private static <T> T stub(Class<T> type, Function<String, Object> value) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, method, args) -> {
      Object result = value.apply(method.getName());
      return result == null && method.getReturnType() == int.class ? 0 : result;
    }));
  }

  @Test public void combatSurvivesRosterEvictionButNotSceneChangesOrTimeout() {
    var roster = new ArrayList<Player>();
    var view = stub(WorldView.class, method -> {
      if (method.equals("players")) return stub(IndexedObjectSet.class, m -> roster.iterator());
      if (method.equals("npcs")) return stub(IndexedObjectSet.class, m -> List.of().iterator());
      return null;
    });
    var look = stub(PlayerComposition.class, method -> {
      if (method.equals("getEquipmentIds")) return new int[12];
      if (method.equals("getColors")) return new int[5];
      return null;
    });
    Function<String, Object> player = method -> {
      switch (method) {
        case "getName": return "Mega Hard";
        case "getWorldView": return view;
        case "getWorldLocation": return new WorldPoint(3200, 3200, 0);
        case "getLocalLocation": return new LocalPoint(128, 128, 0);
        case "getPlayerComposition": return look;
        default: return null;
      }
    };
    var local = stub(Player.class, player);
    var victim = stub(Player.class, player);
    var capture = new ReplayCrowdCapture();
    roster.add(victim);
    capture.sample(local, null, 1000, 50, victim);
    roster.clear();
    capture.sample(local, null, 2200, 110, null);
    assertEquals(-1, capture.key(victim));
    assertTrue(capture.recentlyFought(victim, 2200));
    assertFalse(capture.recentlyFought(stub(Player.class, player), 2200));
    assertTrue(capture.recentlyFought(victim, 1000 + ReplayClip.BEFORE));
    assertFalse(capture.recentlyFought(victim, 1001 + ReplayClip.BEFORE));
    capture.reset();
    assertFalse(capture.recentlyFought(victim, 2200));

    // Churn through three complete rosters within one recording window.
    for (int i = 0; i < 3 * ReplayCrowd.PLAYER_LIMIT; i++) {
      var opponent = i == 0 ? victim : stub(Player.class, player);
      roster.clear();
      roster.add(opponent);
      capture.sample(local, null, 3000 + i, 150, opponent);
    }
    assertFalse(capture.recentlyFought(victim, 3200));
    assertTrue(capture.recentlyFought(roster.get(0), 3200));
  }
}
