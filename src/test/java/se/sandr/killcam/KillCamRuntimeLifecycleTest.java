package se.sandr.killcam;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.vars.AccountType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.ui.NavigationButton;
import okhttp3.OkHttpClient;
import org.junit.Test;

public class KillCamRuntimeLifecycleTest {
  private final KillCamRuntime runtime = new KillCamRuntime();

  private Field field(String name) throws ReflectiveOperationException {
    Field field = KillCamRuntime.class.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private void change(GameState state) {
    GameStateChanged event = new GameStateChanged();
    event.setGameState(state);
    runtime.onGameStateChanged(event);
  }

  @Test public void loadingDropsSceneButRetainsLossEvidenceUntilWorldChange() throws Exception {
    var loss = (DeathConfirmation) field("loss").get(runtime);
    var iron = (IronLoss) field("iron").get(runtime);
    for (GameState disconnect : new GameState[]{GameState.HOPPING, GameState.CONNECTION_LOST}) {
      loss.signal("Example", 301, DeathConfirmation.Signal.DEATH, 1000);
      loss.marked(1000);
      iron.update("Example", 301, AccountType.HARDCORE_IRONMAN, 0, 1000);
      field("lastPlayer").set(runtime, new KillCamRuntime.ActorData());
      change(GameState.LOADING);
      assertNull(field("lastPlayer").get(runtime));
      assertTrue(loss.pending(301, 1100));
      assertEquals(ReplayDetails.HCIM, iron.source("Example", 301, 1100));
      change(disconnect);
      assertFalse(loss.pending(301, 1200));
      assertEquals(0, iron.source("Example", 301, 1200));
    }
  }

  @Test public void liveClientKeepsFightThroughLoadBeforeLateDeathSignal() throws Exception {
    var saved = new CountDownLatch(1);
    try (var engine = new ReplayEngine(new ReplayEngine.Listener() {
      public void historyChanged() { saved.countDown(); }
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {}
      public void open(int id, ReplayClip clip, boolean cached) {}
      public void frame(byte[] pixels) {}
      public void end() {}
      public void death() {}
      public void notice(String notice) { fail(notice); }
    })) {
      field("engine").set(runtime, engine);
      long start = KillCamRuntime.now() - ReplayFixture.DEATH;
      for (int t = 0; t <= ReplayFixture.DEATH - 200; t += 100)
        assertTrue(engine.observe(start + t, ReplayFixture.sample(t, 243)));
      change(GameState.LOADING);
      engine.setClientRevision(243);
      long death = KillCamRuntime.now() + 161;
      for (int offset : new int[]{-161, -125, -63, -42, 0, 1}) {
        var s = ReplayFixture.sample(ReplayFixture.DEATH + offset, 243);
        s.rich = true;
        s.state.hp = 0;
        s.state.actor.seq = 836;
        assertTrue(engine.observe(death + offset, s));
      }
      assertTrue(engine.confirm(death + 1, death));
      engine.leave(death + 45, true);
      for (int offset = 190; offset <= ReplayClip.AFTER; offset += 100) {
        var s = ReplayFixture.sample(ReplayFixture.DEATH + offset, 243);
        s.state.actor.y = 5725;
        s.state.hp = s.state.max_hp;
        s.state.npc = null;
        assertTrue(engine.observe(death + offset, s));
      }
      engine.pulse(death + ReplayClip.AFTER);
      assertTrue(saved.await(5, TimeUnit.SECONDS));
      var local = ReplayCodec.decode(engine.visibleDeaths().get(0).data);
      assertEquals(0, local.availableFrom);
      var shared = ReplayCodec.decode(BattleReplayTest.send(local, ReplayCodec.STANDARD_LIMIT));
      assertTrue(ReplayCodec.validRelayPayload(shared));
      assertEquals(0, new ReplayPlayback(shared, 0).time(0));
      assertEquals(10_000, shared.eventTime());
      assertEquals(14_000, shared.duration);
      assertTrue(shared.frames.get(0).state.hp > 0);
      assertTrue(shared.frames.stream().anyMatch(f -> f.time < 9839 && f.state.hit != null));
      assertTrue(shared.frames.stream().anyMatch(f -> f.time < 9839 && f.state.shot != null));
      assertEquals(1, shared.sceneChanges.size());
      assertEquals(10_190, shared.sceneChanges.get(0).time);
      assertEquals(50, shared.frames.get(shared.frames.size() - 1).state.hp);
    }
  }

  @Test public void delayedShutdownCannotRemoveNewSidebarOrReuseClientChat() throws Exception {
    field("game").set(runtime, new ClientThread());
    field("hiscores").set(runtime, new ReplayHiscores(new OkHttpClient(), new Gson()));
    var chat = field("replayChat");
    Object oldChat = chat.get(runtime);
    var button = field("historyButton");
    var replacement = NavigationButton.builder().tooltip("Restarted")
        .icon(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)).build();
    SwingUtilities.invokeAndWait(() -> {
      runtime.stop();
      try {
        button.set(runtime, replacement);
      } catch (IllegalAccessException error) {
        throw new AssertionError(error);
      }
    });
    SwingUtilities.invokeAndWait(() -> {}); // Flush the old shutdown callback.
    assertSame(replacement, button.get(runtime));
    assertNotSame(oldChat, chat.get(runtime));
  }
}
