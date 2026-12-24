package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.io.File;
import java.lang.reflect.Field;
import com.google.gson.Gson;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.ConfigDescriptor;
import net.runelite.client.config.ConfigItemDescriptor;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.events.ProfileChanged;
import okhttp3.OkHttpClient;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.eventbus.EventBus;
import org.junit.Test;
import se.sandr.killcam.KillCamConfig.Audience;
import se.sandr.killcam.KillCamConfig.Display;
import se.sandr.killcam.KillCamConfig.NormalWorlds;

public class ReplaySettingsTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private static void setField(Object owner, String name, Object value) throws Exception {
    Field field = owner.getClass().getDeclaredField(name);
    field.setAccessible(true);
    field.set(owner, value);
  }

  private static final String GROUP = KillCamRuntime.CONFIG_GROUP;
  private static final String MIGRATED = "normalWorldsMigrated20";

  /** Real RuneLite configuration and component factory, isolated from the user's profiles. */
  private final class SettingsFixture implements AutoCloseable {
    final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    final EventBus bus = new EventBus();
    final ConfigManager manager;
    final KillCamConfig config;
    final KillCamRuntime runtime = new KillCamRuntime();

    SettingsFixture() throws Exception {
      var constructor = ConfigManager.class.getDeclaredConstructors()[0];
      constructor.setAccessible(true);
      var http = new OkHttpClient();
      var gson = new Gson();
      manager = (ConfigManager) constructor.newInstance(null, executor, bus, null, gson, null, null, null);
      config = manager.getConfig(KillCamConfig.class);
      var game = new ClientThread() {
        @Override public void invokeLater(Runnable action) { action.run(); }
      };
      setField(runtime, "game", game);
      setField(runtime, "bankValue", new LocalBankValue(game, null, gson, http));
      setField(runtime, "hiscores", new ReplayHiscores(http, gson));
      setField(runtime, "config", config);
      setField(runtime, "settings", manager);
      bus.register(runtime);
    }

    Object newProfile() throws Exception {
      var type = Class.forName("net.runelite.client.config.ConfigData");
      var constructor = type.getDeclaredConstructor(File.class);
      constructor.setAccessible(true);
      return constructor.newInstance(folder.newFile());
    }

    void selectProfile(Object profile) throws Exception {
      // Swap only the isolated profile data (the real switch also invalidates the config proxy).
      setField(manager, "configProfile", profile);
      var field = ConfigManager.class.getDeclaredField("handler");
      field.setAccessible(true);
      Object handler = field.get(manager);
      var invalidate = handler.getClass().getDeclaredMethod("invalidate");
      invalidate.setAccessible(true);
      invalidate.invoke(handler);
      manager.setDefaultConfiguration(config, false);
      manager.setConfiguration(GROUP, "replayModePromptSeen", true);
    }

    void legacy(boolean enabled, boolean hcim, boolean group) {
      manager.setConfiguration(GROUP, "watchNormal", enabled);
      manager.setConfiguration(GROUP, "watchHcim", hcim);
      manager.setConfiguration(GROUP, "watchHcgim", group);
    }

    void migrate() throws Exception {
      var method = KillCamRuntime.class.getDeclaredMethod("migratePreferences");
      method.setAccessible(true);
      method.invoke(runtime);
    }

    int sources() throws Exception {
      var method = KillCamRuntime.class.getDeclaredMethod("deathSources");
      method.setAccessible(true);
      return (Integer) method.invoke(runtime);
    }

    JComboBox<?> nativeDropdown() throws Exception {
      ConfigDescriptor descriptor = manager.getConfigDescriptor(config);
      ConfigItemDescriptor item = descriptor.getItems().stream()
          .filter(row -> row.getItem().keyName().equals(KillCamConfig.NORMAL_WORLDS_KEY))
          .findFirst().orElseThrow();
      var type = Class.forName("net.runelite.client.plugins.config.ConfigPanel");
      var constructor = type.getDeclaredConstructors()[0];
      constructor.setAccessible(true);
      Object panel = constructor.newInstance(null, manager, null, null, null, null, null);
      var create = type.getDeclaredMethod("createComboBox", ConfigDescriptor.class, ConfigItemDescriptor.class);
      create.setAccessible(true);
      return (JComboBox<?>) create.invoke(panel, descriptor, item);
    }

    @Override public void close() {
      bus.unregister(runtime);
      executor.shutdownNow();
    }
  }

  @Test public void allEightLegacyCombinationsPreserveEffectiveReceiveFilters() throws Exception {
    try (var fixture = new SettingsFixture()) {
      for (int mask = 0; mask < 8; mask++) {
        fixture.selectProfile(fixture.newProfile());
        boolean enabled = (mask & 1) != 0, iron = (mask & 2) != 0, group = (mask & 4) != 0;
        fixture.legacy(enabled, iron, group);
        int expected = (enabled && iron ? ReplayDetails.HCIM : 0)
            | (enabled && group ? ReplayDetails.HCGIM : 0);
        fixture.migrate();
        assertEquals(expected, fixture.config.normalWorlds().sources);
        assertEquals("true", fixture.manager.getConfiguration(GROUP, MIGRATED));
        assertEquals(ReplayDetails.HCW | expected, fixture.sources());
        fixture.manager.setConfiguration(GROUP, "watchHcw", false);
        assertEquals(expected, fixture.sources());
        assertFalse(fixture.config.shareDeathReplays());
        assertFalse(fixture.config.viewerOnly());
      }
    }
  }

  @Test public void nativeDropdownPersistsEveryChoiceAndExplicitOffAcrossProfileSwitch() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new SettingsFixture()) {
        Object first = fixture.newProfile(), second = fixture.newProfile(), fresh = fixture.newProfile();
        fixture.selectProfile(first);
        fixture.legacy(true, true, true);
        fixture.migrate();
        JComboBox<?> dropdown = fixture.nativeDropdown();
        assertEquals(4, dropdown.getItemCount());
        @SuppressWarnings("unchecked")
        JComboBox<NormalWorlds> choices = (JComboBox<NormalWorlds>) dropdown;
        for (int i = 0; i < choices.getItemCount(); i++) {
          var label = (javax.swing.JLabel) choices.getRenderer().getListCellRendererComponent(
              new javax.swing.JList<NormalWorlds>(), choices.getItemAt(i), i, false, false);
          assertEquals(List.of("Off", "HCIM only", "HCGIM only", "Both").get(i), label.getText());
        }
        assertEquals(NormalWorlds.BOTH, dropdown.getSelectedItem());
        for (NormalWorlds value : NormalWorlds.values()) {
          dropdown.setSelectedItem(value);
          assertEquals(value.name(), fixture.manager.getConfiguration(GROUP, KillCamConfig.NORMAL_WORLDS_KEY));
          assertEquals(value, fixture.config.normalWorlds());
          assertEquals(ReplayDetails.HCW | value.sources, fixture.sources());
        }
        dropdown.setSelectedItem(NormalWorlds.OFF);

        fixture.selectProfile(second);
        fixture.legacy(true, false, true);
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertEquals(NormalWorlds.HCGIM, fixture.nativeDropdown().getSelectedItem());

        fixture.selectProfile(first);
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertEquals(NormalWorlds.OFF, fixture.nativeDropdown().getSelectedItem());
        assertEquals(ReplayDetails.HCW, fixture.sources());

        fixture.selectProfile(fresh);
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertEquals(NormalWorlds.OFF, fixture.nativeDropdown().getSelectedItem());

        fixture.selectProfile(second);
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertEquals(NormalWorlds.HCGIM, fixture.nativeDropdown().getSelectedItem());
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Test public void migrationNeverOverridesExistingNewSelection() throws Exception {
    try (var fixture = new SettingsFixture()) {
      fixture.selectProfile(fixture.newProfile());
      fixture.legacy(true, true, true);
      fixture.manager.setConfiguration(GROUP, KillCamConfig.NORMAL_WORLDS_KEY, NormalWorlds.HCIM);
      fixture.migrate();
      assertEquals(NormalWorlds.HCIM, fixture.config.normalWorlds());
      fixture.manager.setConfiguration(GROUP, KillCamConfig.NORMAL_WORLDS_KEY, NormalWorlds.OFF);
      fixture.migrate();
      assertEquals(NormalWorlds.OFF, fixture.config.normalWorlds());
    }
  }

  @Test public void profileChangedRestoresWindowPositionFromTheActiveProfile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var fixture = new SettingsFixture()) {
        Object first = fixture.newProfile(), second = fixture.newProfile();
        fixture.selectProfile(first);
        fixture.manager.setConfiguration(GROUP, "replayLocation", new java.awt.Point(30, 40));
        var viewer = new ReplayWindow(() -> new java.awt.Dimension(765, 503),
            new java.awt.Point(30, 40), p -> fail("Profile restoration may not write position"),
            n -> fail("Profile restoration may not write area"), (id, op, arg, b) -> {});
        viewer.open(1, ReplayFixture.clip(243));
        setField(fixture.runtime, "window", viewer);
        fixture.selectProfile(second);
        fixture.manager.setConfiguration(GROUP, "replayLocation", new java.awt.Point(70, 80));
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertWindowLocation(viewer, new java.awt.Point(70, 80));
        fixture.selectProfile(first);
        fixture.runtime.onProfileChanged(new ProfileChanged());
        assertWindowLocation(viewer, new java.awt.Point(30, 40));
        viewer.close();
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  private static void assertWindowLocation(ReplayWindow viewer, java.awt.Point at) {
    var image = new java.awt.image.BufferedImage(765, 503, java.awt.image.BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.translate(viewer.getBounds().x, viewer.getBounds().y);
    viewer.getBounds().setSize(viewer.render(graphics));
    graphics.dispose();
    assertEquals(at, viewer.getBounds().getLocation());
  }

  @Test public void visibleConfigurationHasOneTopLevelDropdownAndThreeClosedSections() {
    List<String> root = new ArrayList<>(), extra = new ArrayList<>(), types = new ArrayList<>();
    for (var method : KillCamConfig.class.getDeclaredMethods()) {
      var item = method.getAnnotation(ConfigItem.class);
      if (item == null || item.hidden()) continue;
      if (item.section().isEmpty()) root.add(item.name());
      else if (item.section().equals(KillCamConfig.EXTRA)) extra.add(item.name());
      else if (item.section().equals(KillCamConfig.SOURCES)) types.add(item.name());
      else assertEquals(KillCamConfig.SHARING, item.section());
    }
    assertEquals(List.of("New deaths"), root);
    assertEquals(Set.of("Show", "Hardcore Worlds", "Normal Worlds"), Set.copyOf(types));
    assertEquals(Set.of("Min total level", "Replay sound", "Sound volume", "HCW on regular worlds"), Set.copyOf(extra));
    int count = 0;
    for (var field : KillCamConfig.class.getDeclaredFields()) {
      var section = field.getAnnotation(ConfigSection.class);
      if (section != null) {
        assertTrue(section.closedByDefault());
        count++;
      }
    }
    assertEquals(3, count);
    assertEquals(4, Display.values().length);
    assertEquals(Display.CAMERA, new KillCamConfig() {}.display());
    assertEquals(Display.CAMERA, Display.migrate(true, true, true));
    assertEquals(Display.POPUP, Display.migrate(true, false, false));
    assertEquals(Display.NONE, Display.migrate(false, false, false));
  }

  @Test public void audienceAndIconChangesRemoveStaleAndDuplicateAlerts() {
    assertEquals(Audience.ALL, Audience.from(false,false));
    assertEquals(Audience.FRIENDS, Audience.from(true,false));
    assertEquals(Audience.CLAN, Audience.from(false,true));
    assertEquals(Audience.BOTH, Audience.from(true,true));
    var inbox = new ReplayInbox();
    inbox.configure(7, 1500);
    inbox.audience(Set.of("demo 1","demo 2"));
    assertTrue(inbox.offer(Replay12Test.entry(1,1)));
    assertTrue(inbox.offer(Replay12Test.entry(2,2)));
    assertFalse(inbox.offer(Replay12Test.entry(4,3)));
    assertEquals(2, inbox.count());
    inbox.audience(Set.of("demo 2"));
    assertEquals(1, inbox.count());
    assertTrue(inbox.allowed(2, 1500, "Demo_2"));
    assertFalse(inbox.allowed(2, 1499, "Demo_2"));
    inbox.icons(false);
    inbox.audience(null);
    assertTrue(inbox.offer(Replay12Test.entry(4,3)));
    inbox.icons(true);
    assertFalse(inbox.offer(Replay12Test.entry(4,3)));
    assertEquals(0, inbox.count());
  }

  @Test public void cameraUsesTheSelectedSoundAndRespectsAllMuteOptions() {
    assertTrue(KillCamRuntime.soundEnabled(new KillCamConfig() {}));
    assertTrue(KillCamRuntime.soundEnabled(new KillCamConfig() {
      public ReplaySound replaySound() { return ReplaySound.CUSTOM_FILE; }
    }));
    assertFalse(KillCamRuntime.soundEnabled(new KillCamConfig() {
      public ReplaySound replaySound() { return ReplaySound.OFF; }
    }));
    assertFalse(KillCamRuntime.soundEnabled(new KillCamConfig() {
      public int soundVolume() { return 0; }
    }));
    assertFalse(KillCamRuntime.soundEnabled(new KillCamConfig() {
      public Display display() { return Display.NONE; }
    }));
  }

  @Test public void fourModesKeepTheSameLocalRecordingAndOnlyNotifyAsSelected() throws Exception {
    for (Display mode : Display.values()) {
      var ready = new CountDownLatch(1);
      var frame = new CountDownLatch(1);
      var sound = new CountDownLatch(1);
      var opened = new AtomicInteger();
      var alerts = new AtomicInteger();
      var listener = new ReplayEngine.Listener() {
        public void newDeath(RecentDeaths.Death entry) { ready.countDown(); }
        public void open(int id, ReplayClip clip, boolean cached) { opened.incrementAndGet(); }
        public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
          ReplayFixture.loadPlayer(assets);
          assets.ready();
        }
        public void frame(ReplayRaster data) { frame.countDown(); }
        public void end() {}
        public void notice(String notice) {}
        public void death() { alerts.incrementAndGet(); sound.countDown(); }
      };
      try (var engine = new ReplayEngine(listener, true)) {
        engine.display(mode);
        engine.filters(7,0);
        engine.setClientRevision(243);
        long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
        for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 200) {
          var sample = ReplayFixture.sample(t,243);
          sample.hcw = sample.death = false;
          sample.test = t == ReplayFixture.DEATH;
          sample.devCapture = sample.rich = true;
          sample.kind = ReplayDetails.HCIM;
          sample.levels = Replay12Test.stats(45,99,1920);
          assertTrue(engine.observe(start+t,sample));
        }
        assertTrue(ready.await(5,TimeUnit.SECONDS));
        assertEquals(1, engine.visibleDeaths().size());
        assertEquals(mode == Display.CAMERA ? 1 : 0, engine.inbox.count());
        assertEquals(mode == Display.POPUP, frame.await(mode == Display.POPUP ? 5000 : 150,TimeUnit.MILLISECONDS));
        if (mode == Display.POPUP) assertTrue(sound.await(3,TimeUnit.SECONDS));
        assertEquals(mode == Display.POPUP ? 1 : 0, opened.get());
        assertEquals(mode.toString(), mode == Display.NONE ? 0 : 1, alerts.get());
      }
    }
  }
}
