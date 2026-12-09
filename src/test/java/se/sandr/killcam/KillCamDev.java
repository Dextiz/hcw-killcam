package se.sandr.killcam;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public final class KillCamDev {
  public static void main(String[] args) throws Exception {
    ExternalPluginManager.loadBuiltin(KillCamPlugin.class);
    RuneLite.main(args);
  }
}
