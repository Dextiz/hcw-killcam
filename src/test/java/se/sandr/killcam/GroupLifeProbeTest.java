package se.sandr.killcam;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.CommandExecuted;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.vars.AccountType;
import net.runelite.client.eventbus.EventBus;
import org.junit.Test;

public class GroupLifeProbeTest {
  private static final int DEATHS = VarbitID.GIM_HARDCORE_DEATHS;
  private final List<String> recorded = new ArrayList<>();
  private final EventBus bus = new EventBus(t -> { throw new AssertionError(t); });
  private final Player player = actor();
  private AccountType account = AccountType.HARDCORE_GROUP_IRONMAN;
  private final EnumSet<WorldType> world = EnumSet.noneOf(WorldType.class);
  private int local, server, reads;

  private static Player actor() {
    return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
        (p, method, args) -> { throw new AssertionError(method.getName()); });
  }

  public GroupLifeProbeTest() {
    Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
        (p, method, args) -> {
          switch (method.getName()) {
            case "getGameState": return GameState.LOGGED_IN;
            case "getWorldType": return world;
            case "getAccountType": return account;
            case "getLocalPlayer": return player;
            case "addChatMessage": return null;
            case "getServerVarbitValue": reads++; return (int)args[0] == DEATHS ? server : 0;
            case "getVarbitValue": reads++; return (int)args[0] == DEATHS ? local : 0;
            default: throw new AssertionError(method.getName());
          }
        });
    bus.register(new GroupLifeProbe(client,recorded::add));
  }

  private void command(String action) { bus.post(new CommandExecuted("hcgimprobe",new String[]{action})); }

  @Test public void manualStartOnlyAndNoUnrelatedValues() {
    bus.post(new ActorDeath(player));
    bus.post(new GameTick());
    account = AccountType.HARDCORE_IRONMAN;
    command("start");
    account = AccountType.HARDCORE_GROUP_IRONMAN;
    world.add(WorldType.HARDCORE_MAIN);
    command("start");
    assertTrue(recorded.isEmpty());
    assertEquals(0,reads);
    world.clear();
    command("start");
    assertEquals(1,recorded.size());
    var unrelated = new VarbitChanged();
    unrelated.setVarbitId(34);
    unrelated.setValue(111111);
    bus.post(unrelated);
    bus.post(new ActorDeath(actor()));
    bus.post(new GameTick());
    assertEquals(1,recorded.size());
    command("stop");
    int before = reads;
    bus.post(new GameTick());
    bus.post(new ActorDeath(player));
    assertEquals(before,reads);
  }

  @Test public void distinguishesLocalActorFromPartyCounterAndServerFromClientPrediction() {
    command("start");
    local = 1;
    bus.post(new GameTick());
    server = 1;
    bus.post(new GameTick());
    assertTrue(recorded.get(1).endsWith("change 13050=0/1"));
    assertTrue(recorded.get(2).endsWith("change 13050=1/1"));
    assertFalse(recorded.toString().contains("local-death"));
    bus.post(new ActorDeath(player));
    assertTrue(recorded.get(3).contains("local-death"));
    var pulse = new VarbitChanged();
    pulse.setVarbitId(VarbitID.GIM_HARDCORE_UPDATE_LIVES);
    pulse.setValue(1);
    bus.post(pulse);
    pulse.setValue(0);
    bus.post(pulse);
    assertTrue(recorded.get(4).endsWith("event 13057=1"));
    assertTrue(recorded.get(5).endsWith("event 13057=0"));
    var state = new GameStateChanged();
    state.setGameState(GameState.LOADING);
    bus.post(state);
    account = AccountType.GROUP_IRONMAN;
    local = server = 2;
    bus.post(new GameTick());
    assertTrue(recorded.get(6).endsWith("change 13050=2/2"));
    state.setGameState(GameState.HOPPING);
    bus.post(state);
    int before = reads;
    bus.post(new GameTick());
    bus.post(pulse);
    assertEquals(before,reads);
    assertTrue(recorded.get(recorded.size()-1).endsWith("stop"));
  }

  @Test public void stopsAfterThirtyMinutesOrEventLimit() {
    command("start");
    for (int i=0;i<3000;i++) bus.post(new GameTick());
    assertTrue(recorded.get(recorded.size()-1).endsWith("tick=3000 stop"));
    command("start");
    var pulse = new VarbitChanged();
    pulse.setVarbitId(DEATHS);
    for (int i=0;i<400;i++) bus.post(pulse);
    assertTrue(recorded.get(recorded.size()-1).endsWith("sample limit"));
    int before = reads;
    bus.post(new ActorDeath(player));
    assertEquals(before,reads);
  }
}
