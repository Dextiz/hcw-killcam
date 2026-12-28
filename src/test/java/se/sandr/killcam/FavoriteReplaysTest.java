package se.sandr.killcam;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FavoriteReplaysTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void storesOnlyDistinctViewedIdsAndRecoversFromInvalidRecords() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    var file = root.join("saved-replays", "viewed-v1.bin");
    UUID id = UUID.randomUUID();
    assertTrue(saved.viewed().isEmpty());
    saved.markViewed(id);
    saved.markViewed(id);
    assertEquals(16, ReplayFiles.read(file, 64).length);
    assertEquals(Set.of(id), new FavoriteReplays(() -> root).viewed());
    for (int length : new int[]{17, (FavoriteReplays.VIEW_LIMIT + 1) * 16}) {
      file.write(new byte[length]);
      assertTrue(saved.viewed().isEmpty());
      saved.markViewed(id);
      assertEquals(Set.of(id), saved.viewed());
    }
    assertTrue(saved.load().isEmpty());
    assertFalse(saved.prune(System.currentTimeMillis()));
    assertEquals(Set.of(id), saved.viewed());
  }

  @Test public void aFailedViewedWriteIsRetriedWithTheNextClip() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var outage = new java.util.concurrent.atomic.AtomicBoolean(true);
    var saved = new FavoriteReplays(() -> {
      if (outage.get()) throw new java.io.IOException("Unavailable");
      return root;
    });
    var one = UUID.randomUUID();
    var two = UUID.randomUUID();
    assertThrows(java.io.IOException.class, () -> saved.markViewed(one));
    outage.set(false);
    saved.markViewed(two);
    assertEquals(Set.of(one, two), new FavoriteReplays(() -> root).viewed());
  }

  @Test public void waitingOnAnotherViewerDoesNotUseUpTheWriteRetry() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var attempts = new java.util.concurrent.atomic.AtomicInteger();
    var saved = new FavoriteReplays(() -> {
      int attempt = attempts.incrementAndGet();
      if (attempt <= 3) throw new java.nio.file.FileAlreadyExistsException("Busy");
      if (attempt == 4) throw new java.nio.file.AccessDeniedException("Temporary failure");
      return root;
    });
    var id = UUID.randomUUID();
    var worker = Executors.newSingleThreadScheduledExecutor();
    try {
      saved.markViewed(id, worker).get(3, TimeUnit.SECONDS);
      assertEquals(5, attempts.get());
      assertEquals(Set.of(id), new FavoriteReplays(() -> root).viewed());
    } finally { worker.shutdownNow(); }
  }

  @Test public void overlappingViewersKeepBothHistoriesWhenTheyShareAPluginDirectory() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var started = new CountDownLatch(2);
    var pool = Executors.newFixedThreadPool(2);
    try {
      var jobs = new java.util.ArrayList<java.util.concurrent.Future<Void>>();
      for (int viewer : new int[]{1, 2}) jobs.add(pool.submit(() -> {
        var saved = new FavoriteReplays(() -> root);
        started.countDown();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 16; i++) saved.markViewed(new UUID(viewer, i));
        return null;
      }));
      for (var job : jobs) job.get(10, TimeUnit.SECONDS);
      var persisted = new FavoriteReplays(() -> root).viewed();
      assertEquals(32, persisted.size());
      for (int i = 0; i < 16; i++) {
        assertTrue(persisted.contains(new UUID(1, i)));
        assertTrue(persisted.contains(new UUID(2, i)));
      }
    } finally { pool.shutdownNow(); }
  }

  @Test public void lockLeftBehindByAnInterruptedProcessCanBeReclaimed() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    UUID one = UUID.randomUUID(), two = UUID.randomUUID();
    saved.markViewed(one);
    var marker = folder.getRoot().toPath().resolve("saved-replays").resolve("viewed-v1.lock");
    java.nio.file.Files.createDirectory(marker);
    java.nio.file.Files.setLastModifiedTime(marker, java.nio.file.attribute.FileTime.fromMillis(1));
    saved.markViewed(two);
    assertEquals(Set.of(one, two), saved.viewed());
    assertFalse(java.nio.file.Files.exists(marker));
  }

  @Test public void aBusyWriterCannotBeOverwrittenAndTheQueuedViewSurvives() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    UUID one = UUID.randomUUID(), two = UUID.randomUUID(), three = UUID.randomUUID();
    saved.markViewed(one);
    var marker = root.join("saved-replays", "viewed-v1.lock");
    marker.createDirectory();
    assertThrows(java.io.IOException.class, () -> saved.markViewed(two));
    assertEquals(Set.of(one), saved.viewed());
    marker.delete();
    saved.markViewed(three);
    assertEquals(Set.of(one, two, three), saved.viewed());
    assertFalse(marker.exists());
  }

  @Test public void viewedHistoryEvictsTheOldestIdAtTheLimit() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var saved = new FavoriteReplays(() -> root);
    new ReplayFiles(() -> root).saved().createDirectories();
    var buffer = ByteBuffer.allocate(FavoriteReplays.VIEW_LIMIT * 16);
    for (int i = 1; i <= FavoriteReplays.VIEW_LIMIT; i++) buffer.putLong(0).putLong(i);
    root.join("saved-replays", "viewed-v1.bin").write(buffer.array());
    var latest = UUID.randomUUID();
    saved.markViewed(latest);
    var ids = saved.viewed();
    assertEquals(FavoriteReplays.VIEW_LIMIT, ids.size());
    assertFalse(ids.contains(new UUID(0, 1)));
    assertTrue(ids.contains(new UUID(0, 2)));
    assertTrue(ids.contains(latest));
  }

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
