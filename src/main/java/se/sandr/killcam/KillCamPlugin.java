package se.sandr.killcam;

import com.google.inject.Provides;
import javax.inject.Inject;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

@PluginDescriptor(
    name = "HCW Kill Cam",
    internalName = "hcw-killcam",
    description = "Replay your hardcore death or PK, from ten seconds before to four seconds after.",
    tags = {"hcw", "hardcore", "death", "killcam", "replay"})
public final class KillCamPlugin extends Plugin {
  @Inject private KillCamRuntime replay;
  @Inject private EventBus eventBus;

  @Provides
  KillCamConfig config(ConfigManager settings) {
    return settings.getConfig(KillCamConfig.class);
  }

  @Override
  protected void startUp() {
    replay.start(this::getPluginDirectory);
    eventBus.register(replay);
  }

  @Override
  protected void shutDown() {
    eventBus.unregister(replay);
    replay.stop();
  }
}
