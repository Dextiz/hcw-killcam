package se.sandr.killcam;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.WorldType;
import net.runelite.api.events.ChatMessage;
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

  private static ReplayEngine engine(CountDownLatch saved) {
    return new ReplayEngine(new ReplayEngine.Listener() {
      public void historyChanged() { saved.countDown(); }
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {}
      public void open(int id, ReplayClip clip, boolean cached) {}
      public void frame(ReplayRaster pixels) {}
      public void end() {}
      public void death() {}
      public void notice(String notice) { fail(notice); }
    });
  }

  private void loadingClient(ReplayEngine engine, boolean hcw) throws ReflectiveOperationException {
    field("engine").set(runtime, engine);
    field("client").set(runtime, Proxy.newProxyInstance(Client.class.getClassLoader(),
        new Class<?>[]{Client.class}, (proxy, method, args) -> {
          switch (method.getName()) {
            case "getGameState": return GameState.LOADING;
            case "getLocalPlayer": return null;
            case "getWorld": return 655;
            case "getRevision": return 243;
            case "getWorldType": return hcw ? EnumSet.of(WorldType.HARDCORE_MAIN) : EnumSet.noneOf(WorldType.class);
            case "getBoostedSkillLevel": return 0;
            default: throw new AssertionError(method);
          }
        }));
  }

  private void loadAfter(String name, int world, int revision, long age) throws ReflectiveOperationException {
    field("lastHcwName").set(runtime, name);
    field("lastHcwWorld").setInt(runtime, world);
    field("lastHcwRevision").setInt(runtime, revision);
    field("lastHcwAt").setLong(runtime, KillCamRuntime.now() - age);
    change(GameState.LOADING);
  }

  private void chat(ChatMessageType type, String message) {
    runtime.onChatMessage(new ChatMessage(null, type, "", message, "", (int) (System.currentTimeMillis() / 1000)));
  }

  @Test public void missingPlayerDuringLoadRequiresOwnBroadcastToConfirmDeath() throws Exception {
    var loss = (DeathConfirmation) field("loss").get(runtime);
    try (var engine = engine(new CountDownLatch(1))) {
      loadingClient(engine, true);
      for (boolean own : new boolean[]{false, true}) {
        loadAfter("test_hero", 655, 243, 100);
        chat(ChatMessageType.GAMEMESSAGE, "Oh dear, you are dead!");
        assertTrue(field("loadDeath").getBoolean(runtime));
        assertTrue(loss.matches("Test Hero", 655));
        assertTrue(loss.needsMarker(KillCamRuntime.now()));
        chat(ChatMessageType.BROADCAST, own ? DeathBroadcastTest.RAW_LOSS
            : DeathBroadcastTest.RAW_LOSS.replace("Hero", "Hero2"));
        assertTrue(loss.matches("Test Hero", 655));
        // The recorder can only supply a marker once the player is available again.
        long marker = KillCamRuntime.now();
        loss.marked(marker);
        assertEquals(own ? marker : -1, loss.ready(marker));
        change(GameState.HOPPING);
        assertFalse(field("loadDeath").getBoolean(runtime));
        assertNull(field("lastHcwName").get(runtime));
      }
    }
  }

  private void assertLoadIgnored() throws ReflectiveOperationException {
    chat(ChatMessageType.GAMEMESSAGE, "Oh dear, you are dead!");
    chat(ChatMessageType.BROADCAST, DeathBroadcastTest.RAW_LOSS);
    assertFalse(field("loadDeath").getBoolean(runtime));
    assertFalse(((DeathConfirmation) field("loss").get(runtime)).active(KillCamRuntime.now()));
  }

  @Test public void missingPlayerDuringLoadCannotUseStaleOrUnrelatedIdentity() throws Exception {
    try (var engine = engine(new CountDownLatch(1))) {
      loadingClient(engine, true);
      loadAfter(null, 655, 243, 100);
      assertLoadIgnored();
      loadAfter("Test Hero", 656, 243, 100);
      assertLoadIgnored();
      loadAfter("Test Hero", 655, 242, 100);
      assertLoadIgnored();
      loadAfter("Test Hero", 655, 243, ReplayRecorder.LOAD_GRACE_MS + 1);
      assertLoadIgnored();
      loadingClient(engine, false);
      loadAfter("Test Hero", 655, 243, 100);
      assertLoadIgnored();
    }
  }

  @Test public void secondLossConfirmsTheNewFightWhenFirstMarkerFollowedRespawn() throws Exception {
    var loss = (DeathConfirmation) field("loss").get(runtime);
    var recorder = new ReplayRecorder();
    int d = ReplayFixture.DEATH;
    for (int time = 0; time <= d; time += 100) {
      var s = ReplayFixture.sample(time, 243);
      s.death = false;
      recorder.sample(time, s);
      runtime.acceptedHcwSample(time, s);
    }
    change(GameState.LOADING);
    recorder.loading(d + 1);
    loss.signal("HCW Demo", 300, DeathConfirmation.Signal.DEATH, d + 250);
    for (int offset : new int[]{400, 500}) {
      var s = ReplayFixture.sample(d + offset, 243);
      s.deathDuringLoad = true;
      s.death = offset == 500;
      s.state.actor.y = 5725;
      s.state.hp = 50;
      assertEquals(s.death, recorder.sample(d + offset, s));
      runtime.acceptedHcwSample(d + offset, s);
    }
    assertNull(recorder.finish(d + 5000));
    loss.signal("HCW Demo", 300, DeathConfirmation.Signal.DEATH, d + 5200, false);
    assertFalse(loss.needsMarker(d + 5200));
    int next = d + 16_000;
    for (int time = next - d; time < next; time += 100) {
      var s = ReplayFixture.sample(time - next + d, 243);
      recorder.sample(time, s);
      runtime.acceptedHcwSample(time, s);
    }
    loss.signal("HCW Demo", 300, DeathConfirmation.Signal.DEATH, next);
    assertTrue(loss.needsMarker(next));
    var second = ReplayFixture.sample(d, 243);
    second.rich = true;
    assertTrue(recorder.sample(next, second));
    runtime.acceptedHcwSample(next, second);
    loss.signal("HCW Demo", 300, DeathConfirmation.Signal.CHOICE, next + 100);
    assertEquals(next, loss.ready(next + 100));
    recorder.confirm(next + 100, loss.ready(next + 100));
    var clip = recorder.finish(next + ReplayClip.AFTER);
    assertNotNull(clip);
    assertTrue(clip.sceneChanges.isEmpty());
    var shared = ReplayCodec.decode(BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT));
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertEquals(0, shared.availableFrom);
    assertTrue(shared.frames.stream().anyMatch(f -> f.state.shot != null));
    assertNull(recorder.finish(next + 5000));
  }

  @Test public void previousZeroCannotProveRecoveryAcrossSessionsOrAfterExpiry() throws Exception {
    var loss = (DeathConfirmation) field("loss").get(runtime);
    int d = ReplayFixture.DEATH;
    for (String mismatch : new String[]{"player", "world", "revision", "hop", "expired"}) {
      var before = ReplayFixture.sample(d, 243);
      before.death = false;
      if (mismatch.equals("player")) before.name = "Other";
      if (mismatch.equals("world")) before.world++;
      if (mismatch.equals("revision")) before.revision++;
      runtime.acceptedHcwSample(d, before);
      change(mismatch.equals("hop") ? GameState.HOPPING : GameState.LOADING);
      long mark = d + (mismatch.equals("expired") ? ReplayRecorder.LOAD_GRACE_MS + 1 : 500);
      var arrival = ReplayFixture.sample(d, 243);
      arrival.state.hp = 50;
      loss.signal(arrival.name, arrival.world, DeathConfirmation.Signal.DEATH, mark);
      runtime.acceptedHcwSample(mark, arrival);
      loss.signal(arrival.name, arrival.world, DeathConfirmation.Signal.DEATH, mark + 5000);
      assertFalse(mismatch, loss.needsMarker(mark + 5000));
      change(GameState.HOPPING);
    }
  }

  @Test public void liveClientKeepsFightThroughLoadBeforeLateDeathSignal() throws Exception {
    var saved = new CountDownLatch(1);
    try (var engine = engine(saved)) {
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
