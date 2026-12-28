package se.sandr.killcam;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplayStorageSharedStoreTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void sharedStoreKeepsPublishedExpiryIndependentOfPermanentFavorite() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var now = new AtomicLong(System.currentTimeMillis());
    var files = new ReplayFiles(() -> root);
    var downloads = new DownloadedReplays(files, now::get);
    var favorites = new FavoriteReplays(files);
    var clip = ReplayFixture.clip(243);
    byte[] data = ReplayCodec.encodeForRelay(clip, false);
    clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    var death = new RecentDeaths.Death(new UUID(0, 7), clip, data,
        now.get() - TimeUnit.DAYS.toMillis(6), 0, true);
    var stored = downloads.save(death);
    var star = favorites.save(death);
    assertEquals(stored.id, star.id);
    assertEquals(stored.receivedAt, star.receivedAt);
    var cached = downloads.load().get(0);
    assertTrue(favorites.open(favorites.load().get(0)).fromRelay);
    assertSame(cached, downloads.load().get(0));
    now.addAndGet(TimeUnit.DAYS.toMillis(1));
    assertTrue(downloads.load().isEmpty());
    assertTrue(favorites.open(favorites.load(now.get()).get(0)).fromRelay);
    favorites.setStarred(star, false, now.get());
    assertTrue(favorites.load(now.get()).isEmpty());
  }

  @Test public void warmedSharedStoreNeverReusesFavoriteAuthorityWhenLabelLockedOrMissing() throws Exception {
    org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\');
    var path = folder.getRoot().toPath();
    var files = new ReplayFiles(() -> Filepath.Unchecked.getRooted(path));
    var favorites = new FavoriteReplays(files);
    var clip = ReplayFixture.clip(243);
    clip.localMotion = clip.rich = true;
    var id = UUID.randomUUID();
    var saved = favorites.save(new RecentDeaths.Death(id, clip, ReplayCodec.encode(clip), 100, 0, true, true));
    assertTrue(favorites.load().get(0).shareable());
    var label = path.resolve("saved-replays").resolve("100_" + id + ".meta");
    try (var file = java.nio.channels.FileChannel.open(label, StandardOpenOption.WRITE); var lock = file.lock()) {
      assertFalse(favorites.load().get(0).shareable());
      assertThrows(java.io.IOException.class, () -> favorites.openForSharing(saved));
    }
    assertTrue(favorites.load().get(0).shareable());
    Files.delete(label);
    assertFalse(favorites.load().get(0).shareable());
    assertThrows(java.io.IOException.class, () -> favorites.openForSharing(saved));
    assertEquals(clip.name, favorites.open(saved).name);
  }
}
