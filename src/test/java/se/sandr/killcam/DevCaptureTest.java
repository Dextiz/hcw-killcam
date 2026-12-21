package se.sandr.killcam;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.vars.AccountType;
import org.junit.Test;

public class DevCaptureTest {
  private final DevCapture dev = new DevCapture();
  private final List<String> messages = new ArrayList<>();
  private GameState state = GameState.LOGGED_IN;
  private Player player;
  private ItemContainer inventory;
  private int reads, revisions;

  @FunctionalInterface
  private interface Call {
    Object invoke(String name, Object[] args);
  }

  private static <T> T mock(Class<T> type, Call call) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> call.invoke(method.getName(), args)));
  }

  private final Client client = mock(Client.class, (method, args) -> {
    switch (method) {
      case "getGameState": return state;
      case "getLocalPlayer": return player;
      case "getWorld": return 300;
      case "getRevision": revisions++; return 243;
      case "addChatMessage":
        assertEquals(ChatMessageType.GAMEMESSAGE, args[0]);
        messages.add((String) args[2]);
        return null;
      case "getItemContainer":
        reads++;
        if ((int) args[0] == InventoryID.INV) return inventory;
        assertEquals(InventoryID.WORN, args[0]);
        return null;
      default: throw new AssertionError(method);
    }
  });

  @Test public void ordinaryPluginRejectsTheDevLauncherWithoutTheBundleMarker() throws Exception {
    assertNull(KillCamRuntime.class.getResource("/hcw-dev-bundle"));
    var runtime = new KillCamRuntime();
    var plugin = new KillCamPlugin();
    var replay = KillCamPlugin.class.getDeclaredField("replay");
    replay.setAccessible(true);
    replay.set(plugin, runtime);
    assertThrows(IllegalStateException.class, () -> DevCapture.attach(plugin));
    var preview = KillCamRuntime.class.getDeclaredField("preview");
    preview.setAccessible(true);
    assertNull(preview.get(runtime));
  }

  @Test public void testCommandsSelectOnlyTheRequestedKindAndWarnAboutHiddenNotifications() {
    int all = ReplayDetails.HCW | ReplayDetails.HCIM | ReplayDetails.HCGIM;
    assertEquals(ReplayDetails.HCW, dev.command(new String[0], client, null, all));
    assertEquals(ReplayDetails.HCW, dev.command(new String[]{"hCW"}, client, null, all));
    assertEquals(ReplayDetails.HCIM, dev.command(new String[]{"HCim"}, client, null, all));
    assertEquals(ReplayDetails.HCGIM, dev.command(new String[]{"hcgim"}, client, null, all));
    assertTrue(messages.isEmpty());
    assertEquals(ReplayDetails.HCGIM, dev.command(new String[]{"HCGIM"}, client, null, ReplayDetails.HCW));
    assertEquals(1, messages.size());
    assertTrue(messages.get(0).contains("Enable HCGIM"));
    for (String[] bad : new String[][]{{"invalid"}, {"hcw", "hcim"}, {"battle", "hcw"}}) {
      messages.clear();
      assertEquals(0, dev.command(bad, client, null, all));
      assertEquals(List.of("Usage: ::killcamtest [hcw|hcim|hcgim|battle]"), messages);
    }
  }

  @Test public void battleUsesTheClientRevisionAndNeverMarksADeath() {
    // With no dev bundle this engine ignores playBattle, so it needs no synthetic fixture.
    try (ReplayEngine worker = new ReplayEngine(mock(ReplayEngine.Listener.class, (method, args) -> null))) {
      assertEquals(0, dev.command(new String[]{"BATTLE"}, client, worker, 0));
      assertEquals(1, revisions);
      assertTrue(messages.isEmpty());
    }
  }

  @Test public void localSignalMarksOnlyAnOrdinaryLoggedInCharacter() {
    var iron = new IronLoss();
    var marks = new AtomicInteger();
    var look = mock(PlayerComposition.class, (method, args) -> { throw new AssertionError(method); });
    player = mock(Player.class, (method, args) -> {
      switch (method) {
        case "getName": return "Example";
        case "getPlayerComposition": return look;
        default: throw new AssertionError(method);
      }
    });
    state = GameState.LOGIN_SCREEN;
    dev.death(client, null, iron, marks::incrementAndGet);
    assertEquals(0, marks.get());
    state = GameState.LOGGED_IN;
    dev.death(client, null, iron, marks::incrementAndGet);
    assertEquals(1, marks.get());
    iron.update("Example", 300, AccountType.HARDCORE_IRONMAN, 0, KillCamRuntime.now());
    dev.death(client, null, iron, marks::incrementAndGet);
    assertEquals(1, marks.get());
  }

  private static ItemContainer coins(int quantity) {
    return mock(ItemContainer.class, (method, args) -> {
      switch (method) {
        case "size": return 1;
        case "getItem": return new Item(995, quantity);
        default: throw new AssertionError(method);
      }
    });
  }

  @Test public void inventoryIsCachedUntilChangedAndDeathForcesAFreshRead() {
    inventory = coins(10);
    ReplayItems first = dev.items(client, false);
    assertEquals(10, first.inventory[0].quantity);
    inventory = coins(20);
    assertSame(first, dev.items(client, false));
    assertEquals(2, reads);
    dev.itemsChanged = true;
    assertEquals(20, dev.items(client, false).inventory[0].quantity);
    inventory = coins(30);
    assertEquals(30, dev.items(client, true).inventory[0].quantity);
    assertEquals(6, reads);
    inventory = null;
    assertNull(dev.items(client, true));
    assertNull(dev.items(client, false));
  }

  @Test public void sceneResetInvalidatesThePreviousInventoryAndHp() throws Exception {
    var runtime = new KillCamRuntime();
    // Simulate the installed hook independently of the marker guard tested above.
    var preview = KillCamRuntime.class.getDeclaredField("preview");
    preview.setAccessible(true);
    preview.set(runtime, dev);
    inventory = coins(100);
    assertNotNull(dev.items(client, false));
    dev.lastHp = 42;
    inventory = null;
    var event = new GameStateChanged();
    event.setGameState(GameState.HOPPING);
    runtime.onGameStateChanged(event);
    assertEquals(-1, dev.lastHp);
    assertTrue(dev.itemsChanged);
    assertNull(dev.items(client, false));
    assertEquals(4, reads);
  }
}
