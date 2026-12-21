package se.sandr.killcam;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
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

  private RecentDeaths.Death death(long id, long at) throws Exception {
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    return new RecentDeaths.Death(new UUID(0, id), clip, data, at, 0, true);
  }

  private Path path(long id) {
    return folder.getRoot().toPath().resolve("downloaded-replays").resolve(new UUID(0, id) + ".hcc");
  }

  @Test public void scansReuseOnlyUnchangedHeadersAndRecheckHiddenReplacements() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var now = new AtomicLong(System.currentTimeMillis());
    var cache = new DownloadedReplays(() -> root, now::get);
    var other = new DownloadedReplays(() -> root, now::get);
    other.save(death(1, now.get()));
    var first = cache.load().get(0);
    other.save(death(2, now.get()));
    assertSame(first, cache.load().get(0));
    Files.delete(path(2));
    assertEquals(1, cache.load().size());

    var stamp = Files.getLastModifiedTime(path(1));
    Files.delete(path(1));
    other.save(death(1, now.get() - 10));
    Files.setLastModifiedTime(path(1), stamp);
    assertSame(first, cache.load().get(0));
    now.addAndGet(TimeUnit.MINUTES.toMillis(30));
    var replaced = cache.load().get(0);
    assertEquals(first.receivedAt - 10, replaced.receivedAt);
    assertNull(cache.open(first));
    assertNotNull(cache.open(replaced));
    Files.write(path(1), new byte[]{1, 2});
    assertTrue(cache.load().isEmpty());
    assertFalse(Files.exists(path(1)));
  }

  @Test public void expirationRechecksDiskBeforeRemovingAnIndexedFile() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var now = new AtomicLong(System.currentTimeMillis());
    var cache = new DownloadedReplays(() -> root, now::get);
    var other = new DownloadedReplays(() -> root, now::get);
    cache.save(death(1, now.get() - DownloadedReplays.RETENTION_MS + 10));
    var old = cache.load().get(0);
    var stamp = Files.getLastModifiedTime(path(1));
    Files.delete(path(1));
    other.save(death(1, now.get()));
    Files.setLastModifiedTime(path(1), stamp);
    now.addAndGet(10);
    assertFalse(old.available(now.get()));
    var current = cache.load().get(0);
    assertNotEquals(old, current);
    assertNotNull(cache.open(current));
    now.addAndGet(DownloadedReplays.RETENTION_MS - 10);
    assertTrue(cache.load().isEmpty());
    assertFalse(Files.exists(path(1)));
  }

  @Test public void lockedDownloadDoesNotBlockOtherFilesOrPermanentlyDisappear() throws Exception {
    // Windows enforces mandatory byte-range locks. POSIX advisory locks do not prevent reads.
    org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\');
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var now = new AtomicLong(System.currentTimeMillis());
    var cache = new DownloadedReplays(() -> root, now::get);
    cache.save(death(1, now.get()));
    cache.save(death(2, now.get()));
    cache.save(death(3, now.get() - DownloadedReplays.RETENTION_MS + 10));
    now.addAndGet(10);
    try (var file = java.nio.channels.FileChannel.open(path(1), StandardOpenOption.WRITE);
         var lock = file.lock()) {
      var available = cache.load();
      assertEquals(1, available.size());
      assertEquals(new UUID(0, 2), available.get(0).id);
      assertTrue(Files.exists(path(1)));
      assertFalse(Files.exists(path(3)));
    }
    assertEquals(2, cache.load().size());
  }

  @Test public void archiveRequestUsesSameReplayLimitsWithoutLiveOrUploadHeaders() {
    var url = HttpUrl.get("https://relay.example.test/events?history=0");
    var request = ReplayRelay.request(url, ReplayDetails.HCIM).build();
    assertEquals(url, request.url());
    assertEquals("no-store", request.header("Cache-Control"));
    assertEquals(Integer.toString(ReplayDetails.HCIM), request.header(ReplayDetails.HEADER));
    assertEquals("1", request.header(ReplayPrecision.HEADER));
    assertEquals("1", request.header(ReplayRelay.RICH));
    assertEquals("1", request.header(ReplayRelay.ITEMS));
    assertEquals(ReplayNames.WEEK, request.header(ReplayNames.HEADER));
    assertEquals(Integer.toString(ReplayCodec.STANDARD_LIMIT), request.header(ReplayRelay.MAX_PAYLOAD));
    assertEquals(Integer.toString(ReplayCodec.LIMIT), request.header(ReplayCodec.BATTLE_HEADER));
    assertNull(request.header("HCW-PvP"));
    assertNull(request.header("HCW-PK"));
    assertNull(request.header("HCW-Upload-Id"));
    assertNull(request.header(ReplayArchiveClient.HEADER));
    assertNull(request.header("Connection"));
    assertEquals("close", ReplayRelay.request(HttpUrl.get("http://127.0.0.1/events"), 7).build().header("Connection"));
  }

  @Test public void downloadsOnceAndReplaysAcrossRestartsUntilSevenDaysAfterPublication() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    AtomicLong now = new AtomicLong(System.currentTimeMillis());
    final long downloadedAt = now.get();
    AtomicInteger requests = new AtomicInteger();
    byte[] bytes = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    // A late download must not extend local retention.
    var entry = new ReplayArchiveClient.Entry(42,
        downloadedAt - TimeUnit.DAYS.toMillis(6),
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

      now.set(entry.at + DownloadedReplays.RETENTION_MS);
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
