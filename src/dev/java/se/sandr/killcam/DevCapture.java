package se.sandr.killcam;

import static net.runelite.api.GameState.*;
import static se.sandr.killcam.KillCamRuntime.now;

import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.client.plugins.Plugin;

public final class DevCapture extends KillCamRuntime.Preview {
  private ReplayItems previous;

  @Override ReplayEngine.LocalPair localPair() { return DevPair.configured(); }

  public static void attach(Plugin plugin) {
    ((KillCamPlugin) plugin).preview(new DevCapture());
  }

  @Override void panel(ReplayHistoryPanel history, Runnable play) {
    DevHistory.addUploadPreview(history, play);
  }

  @Override int command(String[] args, Client client, ReplayEngine worker, int sources) {
    String type = args.length == 1 ? args[0] : "";
    if ("battle".equalsIgnoreCase(type)) {
      worker.playBattle(client.getRevision());
      return 0;
    }
    if (args.length > 1 || !type.isEmpty() && !"hcw".equalsIgnoreCase(type)
        && !"hcim".equalsIgnoreCase(type) && !"hcgim".equalsIgnoreCase(type)) {
      client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "Usage: ::killcamtest [hcw|hcim|hcgim|battle]", null);
      return 0;
    }
    int kind = "hcim".equalsIgnoreCase(type) ? ReplayDetails.HCIM
        : "hcgim".equalsIgnoreCase(type) ? ReplayDetails.HCGIM : ReplayDetails.HCW;
    if ((sources & kind) == 0)
      client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", "Local test only. Enable " + ReplayDetails.label(kind)
          + " in Types of deaths for notifications.", null);
    return kind;
  }

  @Override ReplayItems items(Client client, boolean death) {
    if (itemsChanged || death) {
      previous = KillCamRuntime.captureItems(client);
      itemsChanged = false;
    }
    return previous;
  }

  @Override void death(Client client, ReplayEngine worker, IronLoss iron, Runnable mark) {
    GameState state = client.getGameState();
    if (state != LOGGED_IN && state != LOADING) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    if (name != null && iron.source(name, client.getWorld(), now()) != 0) return;
    if (state == LOGGED_IN && name != null && player.getPlayerComposition() != null)
      mark.run();
    else worker.localDeath(now(), client.getWorld(), name);
  }
}
