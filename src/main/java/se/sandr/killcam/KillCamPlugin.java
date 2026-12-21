package se.sandr.killcam;

import com.google.inject.Provides;
import javax.inject.Inject;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

@PluginDescriptor(
    name = KillCamPlugin.NAME,
    internalName = "hcw-killcam",
    description = "Replay HCW deaths and PKs, Hardcore Ironman deaths and Hardcore Group Ironman life losses.",
    tags = {"hcw", "hcim", "hcgim", "hardcore", "death", "killcam", "replay"})
public final class KillCamPlugin extends Plugin {
  static final String NAME = "HC Kill Cam";

  @Inject private KillCamRuntime replay;
  @Inject private EventBus eventBus;

  void preview(KillCamRuntime.Preview preview) {
    replay.preview(preview);
  }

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
