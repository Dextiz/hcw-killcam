package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import org.junit.Test;
import se.sandr.killcam.KillCamConfig.Audience;
import se.sandr.killcam.KillCamConfig.Display;

public class ReplaySettingsTest {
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
    assertEquals(Set.of("Show", "Hardcore Worlds", "Normal Worlds", "Hardcore Ironman", "Hardcore Group Ironman"), Set.copyOf(types));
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

  @Test public void normalExpandsInPlaceAndPreservesBothNativeCheckboxes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var section = new javax.swing.JPanel(new net.runelite.client.ui.DynamicGridLayout(0,1));
      for (String name : List.of("Hardcore Worlds","Normal Worlds","Hardcore Ironman","Hardcore Group Ironman")) {
        var row = new javax.swing.JPanel(new java.awt.BorderLayout());
        row.add(new javax.swing.JLabel(name), java.awt.BorderLayout.WEST);
        row.add(new JCheckBox("",true), java.awt.BorderLayout.EAST);
        section.add(row);
      }
      int expanded = section.getPreferredSize().height;
      IronWorldsPanel.expand(section,false);
      assertTrue(section.getPreferredSize().height < expanded);
      for (int i=0;i<4;i++) assertEquals(i<2,section.getComponent(i).isVisible());
      IronWorldsPanel.expand(section,true);
      assertEquals(expanded,section.getPreferredSize().height);
      for (var row : section.getComponents()) {
        assertTrue(row.isVisible());
        assertTrue(((JCheckBox)((javax.swing.JPanel)row).getComponent(1)).isSelected());
      }
    });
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
        public void frame(byte[] data) { frame.countDown(); }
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
