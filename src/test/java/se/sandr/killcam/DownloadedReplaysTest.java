package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import net.runelite.client.util.Filepath;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DownloadedReplaysTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  @Test public void downloadsOnceAndReplaysAcrossRestartsAfterTheServerCopyExpires() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    AtomicLong now = new AtomicLong(System.currentTimeMillis());
    final long downloadedAt = now.get();
    AtomicInteger requests = new AtomicInteger();
    byte[] bytes = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    // The server copy has one minute left, but the local copy should get a full day.
    var entry = new ReplayArchiveClient.Entry(42,
        downloadedAt - ReplayArchiveClient.RETENTION_MS + TimeUnit.MINUTES.toMillis(1),
        "HCW Demo", 243, false, 0, -1);
    OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
      assertEquals("42", chain.request().url().queryParameter("replay"));
      requests.incrementAndGet();
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").header(ReplayArchiveClient.HEADER, "1")
          .body(ResponseBody.create(null, bytes)).build();
    }).build();
    var first = new DownloadedReplays(() -> root, now::get);
    try (var client = new ReplayArchiveClient(http, HttpUrl.get("https://relay.example.test/events"))) {
      var played = first.getOrDownload(entry, Runnable::run, () -> client.download(entry, () -> false))
          .get(5, TimeUnit.SECONDS);
      assertArrayEquals(bytes, played.data);
      assertEquals(1, requests.get());
      assertEquals(1, first.load().size());
      assertArrayEquals(bytes, first.getOrDownload(entry, Runnable::run, () -> {
        throw new AssertionError("A second Play must not contact the relay");
      }).get(5, TimeUnit.SECONDS).data);

      var favorites = new FavoriteReplays(() -> root);
      assertTrue(favorites.load().isEmpty());
      var star = favorites.save(played);
      now.addAndGet(TimeUnit.HOURS.toMillis(23));
      var restarted = new DownloadedReplays(() -> root, now::get);
      var local = restarted.open(entry.favoriteId(), null);
      assertTrue(local.fromRelay);
      assertNull(local.delivery);
      assertArrayEquals(bytes, local.data);
      assertEquals(downloadedAt, restarted.load().get(0).downloadedAt);
      assertEquals(1, requests.get());
      assertArrayEquals(bytes, restarted.getOrDownload(entry, Runnable::run, () -> {
        throw new AssertionError("The server no longer has this replay");
      }).get(5, TimeUnit.SECONDS).data);

      now.set(downloadedAt + DownloadedReplays.RETENTION_MS);
      assertNull(restarted.open(entry.favoriteId(), null));
      assertTrue(restarted.load().isEmpty());
      assertFalse(root.join("downloaded-replays", entry.favoriteId() + ".hcc").exists());
      assertTrue(favorites.open(star).fromRelay);
    }
  }

  @Test public void corruptCacheFilesAreRemovedAndCanBeFetchedAgain() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    AtomicLong now = new AtomicLong(System.currentTimeMillis());
    var cache = new DownloadedReplays(() -> root, now::get);
    var entry = new ReplayArchiveClient.Entry(2, now.get(), "HCW Demo", 243, false, 0, -1);
    Filepath directory = root.joinSegment("downloaded-replays");
    directory.createDirectories();
    Filepath file = directory.joinSegment(entry.favoriteId() + ".hcc");
    file.write(new byte[] {1, 2, 3});
    assertTrue(cache.load().isEmpty());
    assertFalse(file.exists());
    file.write(new byte[] {4});
    ReplayClip clip = ReplayCodec.decode(ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true));
    clip.fromRelay = true;
    var clipBytes = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    var expected = new RecentDeaths.Death(entry.favoriteId(), clip, clipBytes, entry.at, 0, true);
    var result = cache.getOrDownload(entry, Runnable::run,
        () -> java.util.concurrent.CompletableFuture.completedFuture(expected)).get(5, TimeUnit.SECONDS);
    assertSame(expected, result);
    assertArrayEquals(clipBytes, cache.open(entry.favoriteId(), entry).data);
    var different = new ReplayArchiveClient.Entry(entry.id, entry.at + 1, entry.player,
        entry.revision, entry.pk, 0, -1);
    assertNull(cache.open(entry.favoriteId(), different));
  }
}
