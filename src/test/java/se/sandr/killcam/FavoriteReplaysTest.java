package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.UUID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FavoriteReplaysTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void keepsStarredReplaysAcrossRestartsUntilUnstarred() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays first = new FavoriteReplays(() -> root);
    assertTrue(first.load().isEmpty());
    ReplayClip clip = ReplayFixture.pkClip(243);
    clip.bank = null;
    byte[] data = ReplayCodec.encodeForRelay(clip, true);
    var recent = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 123_456, 0, true);
    first.save(recent);
    first.save(recent);
    root.join("saved-replays", "123_456.hcw").write(new byte[] {11});

    FavoriteReplays reopened = new FavoriteReplays(() -> root);
    var saved = reopened.load();
    assertEquals(1, saved.size());
    assertEquals(recent.id, saved.get(0).id);
    assertEquals("Mega Hard", saved.get(0).displayName);
    assertTrue(saved.get(0).pk);
    ReplayClip played = reopened.open(saved.get(0));
    assertEquals(243, played.revision);
    assertEquals("Mega Hard", played.pkVictim);

    reopened.remove(saved.get(0));
    assertTrue(new FavoriteReplays(() -> root).load().isEmpty());
    assertFalse(root.join("saved-replays", recent.receivedAt + "_" + recent.id + ".meta").exists());
  }

  @Test public void favoriteProvenanceIsLocalMetadataAndIsPrivateWhenMissing() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays favorites = new FavoriteReplays(() -> root);
    ReplayClip clip = ReplayFixture.clip(243);
    byte[] data = ReplayCodec.encodeForRelay(clip, false);
    assertFalse(ReplayCodec.decode(data).fromRelay);
    clip.fromRelay = true;
    var death = new RecentDeaths.Death(UUID.randomUUID(), clip, data, 123, 12345, true);
    favorites.save(death);
    assertTrue(favorites.open(favorites.load().get(0)).fromRelay);
    root.join("saved-replays", "123_" + death.id + ".meta").deleteIfExists();
    assertFalse(favorites.open(favorites.load().get(0)).fromRelay);
    assertFalse(favorites.open(favorites.load().get(0)).fromRelay);
  }

  @Test public void savedStatusSurvivesRestartWithoutRestoringUploadAuthority() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays favorites = new FavoriteReplays(() -> root);
    ReplayClip clip = ReplayFixture.clip(243);
    var recent = new RecentDeaths.Death(UUID.randomUUID(), clip, ReplayCodec.encode(clip), 123, 1234, true);
    recent.delivery = RecentDeaths.Delivery.SENDING;
    favorites.save(recent);
    var entry = favorites.load().get(0);
    assertEquals(RecentDeaths.Delivery.LOCAL, entry.delivery);
    recent.delivery = RecentDeaths.Delivery.FAILED;
    favorites.updateDelivery(recent);
    assertEquals(RecentDeaths.Delivery.FAILED, favorites.load().get(0).delivery);
    recent.delivery = RecentDeaths.Delivery.SENT;
    favorites.updateDelivery(recent);
    var saved = new FavoriteReplays(() -> root).load().get(0);
    assertEquals(RecentDeaths.Delivery.SENT, saved.delivery);
    assertEquals(clip.deceased(), saved.displayName);
    assertFalse(favorites.open(saved).fromRelay);
    favorites.remove(entry);
    favorites.updateDelivery(recent);
    assertFalse(root.join("saved-replays", "123_" + recent.id + ".meta").exists());
  }

  @Test public void onlyMarkedLocalDeathsCanBeSharedAndTheFileIsRechecked() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays store = new FavoriteReplays(() -> root);
    ReplayClip clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    byte[] data = ReplayCodec.encode(clip);
    UUID id = UUID.randomUUID();
    var old = store.save(new RecentDeaths.Death(id, clip, data, 100, 0, true));
    assertFalse(old.shareable());
    assertThrows(java.io.IOException.class, () -> store.openForSharing(old));
    var privateDeath = store.save(new RecentDeaths.Death(id, clip, data, 100, 0, true, true));
    assertTrue(privateDeath.shareable());
    assertTrue(store.openForSharing(privateDeath).isOwnDeath());
    Filepath file = root.join("saved-replays", "100_" + id + ".hcw");
    file.write(ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT, true));
    assertThrows(java.io.IOException.class, () -> store.openForSharing(privateDeath));
    clip.name = "Other";
    file.write(ReplayCodec.encode(clip));
    assertThrows(java.io.IOException.class, () -> store.openForSharing(privateDeath));
    file.write(data);
    root.join("saved-replays", "100_" + id + ".meta").deleteIfExists();
    assertThrows(java.io.IOException.class, () -> store.openForSharing(privateDeath));
    assertFalse(store.load().get(0).shareable());
    store.remove(privateDeath);
    assertThrows(java.io.IOException.class, () -> store.openForSharing(privateDeath));

    clip.fromRelay = true;
    assertFalse(clip.isOwnDeath());
    clip.fromRelay = false;
    clip.test = true;
    assertFalse(clip.isOwnDeath());
    clip.test = false;
    clip.normalWorld = true;
    assertFalse(clip.isOwnDeath());
    clip.normalWorld = false;
    clip.bank = new LocalBankValue.Report(500, false);
    assertTrue(clip.isOwnDeath());
    clip.bank = null;
    clip.pkVictim = "Opponent";
    assertFalse(clip.isOwnDeath());
  }

  @Test public void onlyIntactPersonalPksCanBeSharedAndUnstarringRemovesTheirTracks() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var clip = ReplayFixture.pkClip(243);
    clip.localMotion = clip.rich = true;
    byte[] data = ReplayCodec.encode(clip);
    UUID id = UUID.randomUUID();
    var legacy = store.save(new RecentDeaths.Death(id, clip, data, 100, 0, true));
    assertFalse(legacy.shareable());
    var publicData = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT, true);
    var publicClip = ReplayCodec.decode(publicData);
    publicClip.fromRelay = true;
    var relay = new RecentDeaths.Death(id, publicClip, publicData, 100, 0, true, true);
    assertFalse(store.save(relay).shareable());
    var own = new RecentDeaths.Death(id, clip, data, 100, 0, true, true);
    var entry = store.save(own);
    assertTrue(entry.shareable());
    var selection = root.join("saved-replays", "100_" + id + ".pk");
    var file = root.join("saved-replays", "100_" + id + ".hcw");
    assertTrue(selection.isFile());
    clip.pkVictim = "Other";
    file.write(ReplayCodec.encode(clip));
    assertThrows(java.io.IOException.class, () -> store.openForSharing(entry));
    file.write(data);
    selection.write(new byte[own.trackSelection.length]);
    assertThrows(java.io.IOException.class, () -> store.openForSharing(entry));
    selection.deleteIfExists();
    assertThrows(java.io.IOException.class, () -> store.openForSharing(entry));
    assertEquals(entry.displayName, store.open(entry).pkVictim);
    store.save(own);
    assertEquals(entry.displayName, store.openForSharing(entry).pkVictim);
    store.remove(entry);
    assertFalse(file.exists());
    assertFalse(selection.exists());
    assertFalse(root.join("saved-replays", "100_" + id + ".meta").exists());
    assertThrows(java.io.IOException.class, () -> store.openForSharing(entry));
  }

  @Test public void playbackAfterTransientLabelLockPreservesPrivateOwnerAndDelivery() throws Exception {
    org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\'); // Windows enforces byte-range locks
    var path = folder.getRoot().toPath();
    var root = Filepath.Unchecked.getRooted(path);
    var store = new FavoriteReplays(() -> root);
    var clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    var id = UUID.randomUUID();
    var saved = store.save(new RecentDeaths.Death(id, clip, ReplayCodec.encode(clip), 100, 0, true, true));
    assertTrue(saved.shareable());
    var label = path.resolve("saved-replays").resolve("100_" + id + ".meta");
    byte[] original = java.nio.file.Files.readAllBytes(label);
    FavoriteReplays.Entry stale;
    try (var file = java.nio.channels.FileChannel.open(label, java.nio.file.StandardOpenOption.WRITE);
         var lock = file.lock()) {
      stale = store.load().get(0);
      assertNull(stale.displayName);
      assertFalse(stale.shareable());
    }
    assertEquals(clip.name, store.open(stale).name);
    assertArrayEquals(original, java.nio.file.Files.readAllBytes(label));
    assertTrue(store.openForSharing(saved).isOwnDeath());
  }

  @Test public void listingDoesNotDecodeFavoritesAndLegacyFilesGetALabelOnPlay() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    FavoriteReplays favorites = new FavoriteReplays(() -> root);
    Filepath saved = root.joinSegment("saved-replays");
    saved.createDirectories();
    for (int i = 0; i < 80; i++)
      saved.joinSegment(i + "_" + UUID.randomUUID() + ".hcw").write(new byte[] {11});
    String basename = "100_" + UUID.randomUUID();
    ReplayClip clip = ReplayFixture.pkClip(243);
    saved.joinSegment(basename + ".hcw").write(ReplayCodec.encodeForRelay(clip, true));

    var listed = favorites.load();
    assertEquals(81, listed.size());
    assertNull(listed.get(0).displayName);
    assertFalse(saved.joinSegment(basename + ".meta").exists());
    assertEquals("Mega Hard", favorites.open(listed.get(0)).deceased());
    assertThrows(java.io.IOException.class, () -> favorites.open(listed.get(1)));
    var labelled = favorites.load().get(0);
    assertEquals("Mega Hard", labelled.displayName);
    assertTrue(labelled.pk);
  }
}
