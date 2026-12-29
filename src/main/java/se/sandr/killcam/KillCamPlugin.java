package se.sandr.killcam;

import com.google.inject.Provides;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.PropertyResourceBundle;
import javax.inject.Inject;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

@PluginDescriptor(
    name = KillCamPlugin.NAME,
    internalName = "hcw-killcam",
    description = "Replay HCW deaths and kills, HCIM deaths and HCGIM life losses in Real View or free-camera 3D.",
    tags = {"hcw", "hcim", "hcgim", "hardcore", "death", "killcam", "replay"})
public final class KillCamPlugin extends Plugin {
  static final String NAME = "HC Kill Cam";

  @Inject private KillCamRuntime replay;
  @Inject private EventBus eventBus;

  static PropertyResourceBundle table(String file) {
    try (var input = KillCamPlugin.class.getResourceAsStream(file)) {
      if (input == null) throw new IllegalStateException("Missing " + file);
      return new PropertyResourceBundle(new InputStreamReader(input, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException(file, e);
    }
  }

  @Provides
  KillCamConfig config(ConfigManager settings) { return settings.getConfig(KillCamConfig.class); }

  @Override protected void startUp() {
    replay.start(this::getPluginDirectory);
    eventBus.register(replay);
  }

  @Override protected void shutDown() {
    eventBus.unregister(replay);
    replay.stop();
  }
}
