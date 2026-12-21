package se.sandr.killcam;

import java.io.IOException;
import java.lang.invoke.MethodHandles.Lookup;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.inject.Inject;
import javax.swing.Timer;
import net.runelite.api.Client;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.events.ExternalPluginsChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.util.ReflectUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Watches the local build pointer in a development client. */
@PluginDescriptor(name = "HCW Kill Cam reload", hidden = true, developerPlugin = true)
public final class DevReloadPlugin extends Plugin {
  private static final Logger LOG = LoggerFactory.getLogger(DevReloadPlugin.class);
  private static final String PLUGIN_CLASS = "se.sandr.killcam.KillCamPlugin";

  @Inject private PluginManager plugins;
  @Inject private EventBus events;
  @Inject private Client client;
  private GroupLifeProbe lifeProbe;
  private Path pointer;
  private Timer timer;
  private String attempted;
  private Plugin active;
  private ReloadClassLoader loader;

  @Override
  protected void startUp() {
    pointer = Path.of(System.getProperty("hcw.devBundleFile"));
    lifeProbe = new GroupLifeProbe(client, LOG::info);
    events.register(lifeProbe);
    timer = new Timer(1000, e -> checkBuild());
    timer.setInitialDelay(0);
    timer.start();
  }

  @Override
  protected void shutDown() throws Exception {
    timer.stop();
    events.unregister(lifeProbe);
    lifeProbe = null;
    attempted = null;
    if (active == null) return;
    try {
      plugins.stopPlugin(active);
    } finally {
      plugins.remove(active);
      closeLoader(loader);
      active = null;
      loader = null;
    }
  }

  private void checkBuild() {
    String build;
    try {
      build = Files.readString(pointer).strip();
    } catch (IOException e) {
      return;
    }
    if (build.equals(attempted)) return;
    attempted = build;
    try {
      if (!build.matches("run-[0-9-]+")) throw new IOException("Invalid local HCW build name");
      load(pointer.resolveSibling(build).resolve("hcw-killcam-prototype.jar"));
      LOG.info("HCW Kill Cam loaded {} (active={})", build, plugins.isPluginActive(active));
    } catch (Exception | LinkageError e) {
      LOG.warn("Could not load HCW Kill Cam build {}", build, e);
    }
  }

  private void load(Path jar) throws Exception {
    if (!Files.isRegularFile(jar)) throw new IOException("The local build is missing the plugin");
    ReloadClassLoader nextLoader = new ReloadClassLoader(jar.toUri().toURL());
    boolean wasRunning = active != null && plugins.isPluginActive(active);
    boolean previousDetached = false;
    Plugin next = null;
    try {
      if (nextLoader.findResource("hcw-dev-bundle") == null)
        throw new IllegalStateException("The reload launcher only accepts offline development builds");
      ReflectUtil.installLookupHelper(nextLoader);
      Class<?> type = nextLoader.loadClass(PLUGIN_CLASS);
      if (type.getClassLoader() != nextLoader)
        throw new IllegalStateException("Start the reloadable dev launcher without the plugin on its classpath");
      List<Plugin> loaded = plugins.loadPlugins(List.of(type), null);
      if (loaded.size() != 1) throw new IllegalStateException("Could not instantiate HCW Kill Cam");
      next = loaded.get(0);
      // Resolve the dev hooks from this build, never from the launcher or production JAR.
      if (nextLoader.findResource("se/sandr/killcam/DevCapture.class") != null)
        nextLoader.loadClass("se.sandr.killcam.DevCapture").getMethod("attach", Plugin.class).invoke(null, next);
      if (wasRunning) plugins.stopPlugin(active);
      if (active != null) {
        plugins.remove(active);
        previousDetached = true;
      }
      plugins.loadDefaultPluginConfiguration(loaded);
      if (wasRunning && !plugins.isPluginEnabled(next)) plugins.setPluginEnabled(next, true);
      plugins.startPlugin(next);
    } catch (Exception | LinkageError failure) {
      if (next != null) plugins.remove(next);
      closeLoader(nextLoader);
      if (previousDetached) plugins.add(active);
      if (wasRunning && !plugins.isPluginActive(active)) {
        try {
          if (!plugins.isPluginEnabled(active)) plugins.setPluginEnabled(active, true);
          plugins.startPlugin(active);
        } catch (Exception rollback) {
          failure.addSuppressed(rollback);
        }
      }
      events.post(new ExternalPluginsChanged());
      throw failure;
    }
    if (loader != null) closeLoader(loader);
    loader = nextLoader;
    active = next;
    events.post(new ExternalPluginsChanged());
  }

  private static void closeLoader(ReloadClassLoader loader) {
    try {
      loader.close();
    } catch (IOException e) {
      LOG.warn("Could not close the old HCW Kill Cam class loader", e);
    }
  }

  private static final class ReloadClassLoader extends URLClassLoader
      implements ReflectUtil.PrivateLookupableClassLoader {
    private Lookup lookup;

    ReloadClassLoader(URL jar) {
      super(new URL[] {jar}, DevReloadPlugin.class.getClassLoader());
    }

    @Override public Class<?> defineClass0(String name, byte[] bytes, int offset, int size) {
      return defineClass(name, bytes, offset, size);
    }

    @Override public Lookup getLookup() { return lookup; }
    @Override public void setLookup(Lookup lookup) { this.lookup = lookup; }
  }
}
