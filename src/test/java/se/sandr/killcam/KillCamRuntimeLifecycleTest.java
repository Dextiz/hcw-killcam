package se.sandr.killcam;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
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
