package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.util.Filepath;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Frozen synthetic files written by the Hub build at c876e17 using ReplayFixture, never user data. */
public class ReplayUpgradeTest {
  private static final long NOW = 1797842400000L;
  private static final long YEAR_LATER = NOW + TimeUnit.DAYS.toMillis(365);
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private Filepath root, saved;

  @Before public void prepareOldProfile() throws Exception {
    PluginDescriptor plugin = KillCamPlugin.class.getAnnotation(PluginDescriptor.class);
    assertEquals("HC Kill Cam", plugin.name());
    assertEquals("hcw-killcam", plugin.internalName());
    assertEquals("hcwkillcam", KillCamConfig.class.getAnnotation(net.runelite.client.config.ConfigGroup.class).value());
    assertEquals("", plugin.legacyDataDirectory());
    root = Filepath.Unchecked.getRooted(folder.getRoot().toPath()).join("plugin-data", "hcw-killcam");
    saved = root.joinSegment("saved-replays");
    saved.createDirectories();
  }

  private static byte[] fixture(String name) throws IOException {
    try (var in = ReplayUpgradeTest.class.getResourceAsStream("upgrade-113/" + name)) {
      assertNotNull(name, in);
      return in.readAllBytes();
    }
  }

  private static void unchanged(Filepath file, byte[] bytes) throws IOException {
    try (var in = file.openInputStream()) {
      assertArrayEquals(bytes, in.readAllBytes());
    }
  }

  private String star(int index, byte[] clip, String label) throws IOException {
    String base = (NOW - 1000L * index) + "_" + new UUID(0, 80000000L + index);
    saved.joinSegment(base + ".hcw").write(clip);
    saved.joinSegment(base + ".meta").write(label.getBytes(StandardCharsets.UTF_8));
    return base;
  }

  @Test public void privateRecordingsKeepTheirOwnerTracksAndSharingStatusAcrossRestarts() throws Exception {
    String deathLabel = "OHCW Demo\nPRIVATE\n1456";
    String pkLabel = "KMega Hard\nPRIVATE\n1456\nHCW Demo";
    String death = star(1, fixture("own-death.hcw"), deathLabel);
    String pk = star(2, fixture("own-pk.hcw"), pkLabel);
    saved.joinSegment(pk + ".pk").write(fixture("own-pk.pk"));
    for (long time : new long[]{NOW, NOW + ReplayNames.WEEK_MS, YEAR_LATER}) {
      var store = new FavoriteReplays(() -> root);
      assertFalse(store.prune(time));
      var entries = store.load(time);
      assertEquals(2, entries.size());
      assertFalse(entries.get(0).pk);
      assertTrue(entries.get(1).pk);
      assertEquals("HCW Demo", entries.get(1).ownerName);
      for (var entry : entries) {
        assertTrue(entry.starred);
        assertFalse(entry.fromRelay);
        assertEquals(RecentDeaths.Delivery.PRIVATE, entry.delivery);
        assertTrue(entry.shareable());
        assertFalse(store.open(entry).frames.isEmpty());
        assertTrue(store.openForSharing(entry).isOwnRecording());
      }
    }
    unchanged(saved.joinSegment(death + ".hcw"), fixture("own-death.hcw"));
    unchanged(saved.joinSegment(death + ".meta"), deathLabel.getBytes(StandardCharsets.UTF_8));
    unchanged(saved.joinSegment(pk + ".hcw"), fixture("own-pk.hcw"));
    unchanged(saved.joinSegment(pk + ".meta"), pkLabel.getBytes(StandardCharsets.UTF_8));
    unchanged(saved.joinSegment(pk + ".pk"), fixture("own-pk.pk"));
  }

  @Test public void aDirectoryCannotUnstarAnExistingFavorite() throws Exception {
    String base = star(1, fixture("own-death.hcw"), "OHCW Demo\nPRIVATE\n1456");
    saved.joinSegment(base + ".temporary").createDirectories();
    var store = new FavoriteReplays(() -> root);
    assertFalse(store.prune(YEAR_LATER));
    assertTrue(store.load(YEAR_LATER).get(0).starred);
    unchanged(saved.joinSegment(base + ".hcw"), fixture("own-death.hcw"));
  }

  @Test public void failedCleanupOfAnExpiredClipCannotHideOtherFavorites() throws Exception {
    star(1, fixture("own-death.hcw"), "OHCW Demo\nPRIVATE\n1456");
    String expired = star(2, fixture("own-pk.hcw"), "PMega Hard");
    saved.joinSegment(expired + ".temporary").write(new byte[]{1});
    // A nonempty directory makes deletion fail deterministically, even as administrator.
    var blocked = saved.joinSegment(expired + ".pk");
    blocked.createDirectories();
    blocked.joinSegment("busy").write(new byte[]{1});
    var store = new FavoriteReplays(() -> root);
    var entries = store.load(YEAR_LATER);
    assertEquals(1, entries.size());
    assertTrue(entries.get(0).starred);
    assertFalse(store.open(entries.get(0)).frames.isEmpty());
    assertFalse(store.prune(YEAR_LATER));
    assertTrue(saved.joinSegment(expired + ".temporary").exists());
    blocked.joinSegment("busy").deleteIfExists();
    assertTrue(store.prune(YEAR_LATER));
    assertEquals(1, store.load(YEAR_LATER).size());
  }

  @Test public void expiringTheLegacyDownloadLeavesTheStarredCopyPlayableOffline() throws Exception {
    var id = new UUID(0, 80000003L);
    var downloads = root.joinSegment("downloaded-replays");
    downloads.createDirectories();
    var cached = downloads.joinSegment(id + ".hcc");
    cached.write(fixture("received.hcc"));
    long limit = NOW + TimeUnit.DAYS.toMillis(1);
    var original = new DownloadedReplays(() -> root, () -> limit - 1).open(id, null);
    assertNotNull(original);
    String base = star(3, original.data, "dHCW Demo");
    assertTrue(new DownloadedReplays(() -> root, () -> limit).load().isEmpty());
    assertFalse(cached.exists());
    var store = new FavoriteReplays(() -> root);
    assertFalse(store.prune(YEAR_LATER));
    var entries = store.load(YEAR_LATER);
    assertEquals(1, entries.size());
    var entry = entries.get(0);
    assertEquals(id, entry.id);
    assertTrue(entry.starred);
    assertTrue(entry.fromRelay);
    assertFalse(entry.shareable());
    assertTrue(store.open(entry).fromRelay);
    unchanged(saved.joinSegment(base + ".hcw"), original.data);
  }
}
