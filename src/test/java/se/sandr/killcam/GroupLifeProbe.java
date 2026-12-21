package se.sandr.killcam;

import java.util.function.Consumer;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.WorldType;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.CommandExecuted;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.vars.AccountType;
import net.runelite.client.eventbus.Subscribe;

/** Opt-in observer for the local test launcher only. Never confirms a death or reads chat. */
final class GroupLifeProbe {
  private static final int[] BITS = {
      VarbitID.IRONMAN, VarbitID.IRONMAN_HARDCORE_DEAD, VarbitID.GIM_GROUPSIZE,
      VarbitID.GIM_HARDCORE_DEATHS, VarbitID.GIM_HARDCORE_SLOT_NUMBER,
      VarbitID.GIM_HARDCORE_HISCORE_DOWNGRADE, VarbitID.GIM_HARDCORE_UPDATE_DEATHS_MESSAGE,
      VarbitID.GIM_HARDCORE_UPDATE_LIVES, VarbitID.GIM_HARDCORE_TOB_DEATH,
      VarbitID.GIM_HARDCORE_LIVES_LEFT_MESSAGE, VarbitID.HCGIM_DOWNGRADE_FIX
  };
  private static final int MAX_TICKS = 3000;
  private final Client client;
  private final Consumer<String> output;
  private final int[] lastServer = new int[BITS.length];
  private final int[] lastLocal = new int[BITS.length];
  private int tick, remaining;

  GroupLifeProbe(Client client, Consumer<String> output) {
    this.client = client;
    this.output = output;
  }

  @Subscribe public void onCommandExecuted(CommandExecuted event) {
    if (!"hcgimprobe".equalsIgnoreCase(event.getCommand()) || client.getGameState() != GameState.LOGGED_IN) return;
    String[] args = event.getArguments();
    if (args.length == 1 && "stop".equalsIgnoreCase(args[0])) {
      stop();
      notice("Stopped.");
    } else if (args.length == 1 && "start".equalsIgnoreCase(args[0])) {
      if (client.getAccountType() != AccountType.HARDCORE_GROUP_IRONMAN
          || client.getWorldType().contains(WorldType.HARDCORE_MAIN)) {
        notice("Requires a Hardcore Group Ironman on a normal world.");
        return;
      }
      tick = 0;
      remaining = 128;
      sample("start");
      notice("Logging selected game values locally for up to 3,000 ticks. Use ::hcgimprobe stop to end.");
    } else {
      notice((remaining > 0 ? "Running. " : "Off. ") + "Use ::hcgimprobe start or ::hcgimprobe stop.");
    }
  }

  private void notice(String message) {
    client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "HCGIM check. " + message, null);
  }

  @Subscribe public void onActorDeath(ActorDeath event) {
    if (remaining > 0 && event.getActor() != null && event.getActor() == client.getLocalPlayer())
      sample("local-death");
  }

  @Subscribe public void onVarbitChanged(VarbitChanged event) {
    if (remaining == 0) return;
    for (int id : BITS) {
      if (id == event.getVarbitId()) {
        record("event " + id + "=" + event.getValue());
        return;
      }
    }
  }

  @Subscribe public void onGameTick(GameTick event) {
    if (remaining == 0) return;
    if (++tick >= MAX_TICKS) stop();
    else if (client.getGameState() == GameState.LOGGED_IN) sample(null);
  }

  @Subscribe public void onGameStateChanged(GameStateChanged event) {
    if (event.getGameState() != GameState.LOGGED_IN && event.getGameState() != GameState.LOADING) stop();
  }

  // Server confirmation of a client prediction need not fire a second VarbitChanged.
  private void sample(String reason) {
    StringBuilder line = reason == null ? null : new StringBuilder(reason);
    for (int i = 0; i < BITS.length; i++) {
      int server = client.getServerVarbitValue(BITS[i]), local = client.getVarbitValue(BITS[i]);
      if (reason == null && server == lastServer[i] && local == lastLocal[i]) continue;
      lastServer[i] = server;
      lastLocal[i] = local;
      if (line == null) line = new StringBuilder("change");
      line.append(' ').append(BITS[i]).append('=').append(server).append('/').append(local);
    }
    if (line != null) record(line.toString());
  }

  private void record(String value) {
    output.accept("HCGIM probe tick=" + tick + " " + value);
    if (--remaining == 0) output.accept("HCGIM probe stopped at sample limit");
  }

  private void stop() {
    if (remaining > 0) record("stop");
    remaining = 0;
  }
}
