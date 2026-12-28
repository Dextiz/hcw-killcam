package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import net.runelite.client.util.Filepath;
import okhttp3.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayPairHistoryTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private static final String PK = "Mega Hard · PK", DEATH = "Mega_Hard";
  private final long at = System.currentTimeMillis() - 1500;
  private final ReplayArchiveClient.Entry pk = new ReplayArchiveClient.Entry(70, at, "Mega Hard", 243, true, 1700, -1);
  private final ReplayArchiveClient.Entry death = new ReplayArchiveClient.Entry(69, at - 200, DEATH, 243, false, 1700, -1);

  private final class History implements AutoCloseable {
    final Viewer v = new Viewer();
    final Path path = folder.newFolder().toPath();
    final Filepath root = Filepath.Unchecked.getRooted(path);
    final FavoriteReplays favorites = new FavoriteReplays(() -> root);
    final DownloadedReplays cache = new DownloadedReplays(() -> root, System::currentTimeMillis);
    final byte[] pkBytes = packet(recording(true));
    byte[] deathBytes = packet(recording(false));
    final AtomicInteger pages = new AtomicInteger(), downloads = new AtomicInteger();
    final CountDownLatch blocked = new CountDownLatch(1), resume = new CountDownLatch(1);
    volatile boolean delayDeath, delayNearby, failReplay, sendPk;
    volatile String rows = row(pk) + row(death), nextRows = "";
    private final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      var url = request.url();
      var reply = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .message("OK").header(ReplayArchiveClient.HEADER, "1").code(200);
      String before = url.queryParameter("history");
      if (before != null) {
        pages.incrementAndGet();
        if (delayNearby && "90".equals(before)) delay();
        String page = "0".equals(before) ? rows : "90".equals(before) ? row(pk) + row(death)
            : "70".equals(before) ? nextRows : "";
        return reply.body(ResponseBody.create(null, page)).build();
      }
      String id = url.queryParameter("replay");
      if (id == null && sendPk && !"70".equals(url.queryParameter("after"))) {
        sendPk = false;
        return reply.header("HCW-Cursor", "70").header("HCW-Published", Long.toString(pk.at))
            .header("HCW-PK", "1").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
            .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
            .header(ReplayPrecision.HEADER, "1").header(ReplayPrecision.BARS_HEADER, "1")
            .header(RealViewPacket.HEADER, "1").header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT))
            .body(ResponseBody.create(null, pkBytes)).build();
      }
      if (id == null) return reply.code(204).header("HCW-Cursor", "0").body(ResponseBody.create(null, "")).build();
      downloads.incrementAndGet();
      if (failReplay) return reply.code(404).body(ResponseBody.create(null, "")).build();
      if (delayDeath && "69".equals(id)) delay();
      return reply.body(ResponseBody.create(null, "70".equals(id) ? pkBytes : deathBytes)).build();
    }).build();

    private void delay() throws IOException {
      blocked.countDown();
      try {
        if (!resume.await(5, TimeUnit.SECONDS)) throw new IOException("Timeout");
      } catch (InterruptedException stopped) { throw new IOException(stopped); }
    }

    History() throws Exception {
      v.engine.setClientRevision(243);
      v.engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
    }

    void open() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        v.history = new ReplayHistoryPanel(v.engine, favorites, cache, e -> CompletableFuture.completedFuture(true),
            d -> v.engine.playHistoryDeath(d, 243), e -> v.engine.playFavorite(favorites, e, 243),
            demo -> {}, () -> true, hide -> {});
        v.history.onActivate();
      });
      button("Play " + PK);
    }

    AbstractButton button(String label) throws Exception {
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      var result = new AtomicReference<AbstractButton>();
      while (System.nanoTime() < end) {
        SwingUtilities.invokeAndWait(() -> result.set(find(v.history, label)));
        if (result.get() != null) return result.get();
        Thread.sleep(10);
      }
      throw new AssertionError("Missing " + label);
    }

    void click(String label) throws Exception {
      var action = button(label);
      SwingUtilities.invokeAndWait(() -> action.doClick(0));
    }

    public void close() throws Exception {
      resume.countDown();
      if (v.history != null) SwingUtilities.invokeAndWait(v.history::close);
      v.close();
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static AbstractButton find(Container parent, String label) {
    for (Component component : parent.getComponents()) {
      if (!component.isVisible()) continue;
      if (component instanceof AbstractButton && component.isEnabled()
          && label.equals(component.getAccessibleContext().getAccessibleName())) return (AbstractButton) component;
      if (component instanceof Container) {
        var match = find((Container) component, label);
        if (match != null) return match;
      }
    }
    return null;
  }

  private static String row(ReplayArchiveClient.Entry e) {
    return e.id + "\t" + e.at + "\t243\t" + (e.pk ? 1 : 0) + "\t" + e.player + "\t1700\t-1\n";
  }

  @Test public void onlyExplicitArchivePlayCanFetchOneCompanionAndLocalPlaybackReusesIt() throws Exception {
    try (var h = new History()) {
      h.open();
      assertEquals(0, h.downloads.get());
      h.click("Save replay permanently for " + PK);
      h.button("Remove permanent copy for " + PK);
      assertEquals(1, h.downloads.get());
      h.v.engine.playHistoryDeath(pk.open(h.pkBytes, () -> 10000, () -> 7, true), 243);
      int initial = h.v.await(false, 5, -1).id;
      h.v.engine.control(initial, 't', 5000, 0);
      h.v.await(false, 4, 5000);
      assertNull(h.v.paired.poll(200, TimeUnit.MILLISECONDS));
      assertEquals(1, h.downloads.get());
      h.v.engine.control(initial, 'x', 0, 0);
      h.delayDeath = true;
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      int next = h.v.await(false, 5, -1).id;
      assertNotEquals(initial, next);
      h.v.engine.control(next, 't', 10020, 0);
      h.v.await(false, 4, 10020);
      h.resume.countDown();
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      h.v.engine.control(next, 'v', DEATH_CAM, 0);
      assertEquals(0, h.v.await(true, 4, 10020).hp);
      assertEquals(2, h.downloads.get());
      assertEquals(2, h.cache.load().size());
      h.v.engine.setRelayMode(null, null, false, h.favorites);
      h.v.engine.playHistoryDeath(h.cache.open(death.favoriteId(), death), 243);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      assertEquals(2, h.downloads.get());
      assertEquals(1, h.pages.get());
    }
  }

  @Test public void partnerOutsideVisibleSearchResultsIsAvailableOnlyAfterPlay() throws Exception {
    try (var h = new History()) {
      var first = new StringBuilder();
      for (int id = 109; id > 70; id--) first.append(row(new ReplayArchiveClient.Entry(
          id, at, "Mega Bird", 243, false, 1700, -1)));
      h.rows = first.append(row(pk)).toString();
      h.nextRows = row(death);
      h.open();
      SwingUtilities.invokeAndWait(() -> ReplayHistoryRefreshTest.search(h.v.history).setText("mega"));
      h.button("Show more");
      SwingUtilities.invokeAndWait(() -> assertNull(find(h.v.history, "Play " + DEATH)));
      assertEquals(2, h.pages.get());
      assertEquals(0, h.downloads.get());
      h.click("Play " + PK);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      assertEquals(2, h.pages.get());
      assertEquals(2, h.downloads.get());
    }
  }

  @Test public void missingCounterpartOnFullPageGetsOneBoundedNeighbourLookup() throws Exception {
    try (var h = new History()) {
      var rows = new StringBuilder();
      for (int id = 109; id > 70; id--) rows.append(row(new ReplayArchiveClient.Entry(
          id, at, "Other", 243, false, 1700, -1)));
      h.rows = rows.append(row(pk)).toString();
      h.open();
      h.click("Play " + PK);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      assertEquals(2, h.pages.get());
      assertEquals(2, h.downloads.get());
    }
  }

  @Test public void damagedCacheFallsBackToTheSameFavoriteThenToExplicitArchivePlayback() throws Exception {
    for (boolean hasFavorite : new boolean[]{true, false}) {
      try (var h = new History()) {
        var victim = death.open(h.deathBytes, () -> 60_000, () -> 7, true);
        h.cache.save(victim);
        if (hasFavorite) h.favorites.save(victim);
        var file = h.path.resolve("downloaded-replays").resolve(victim.id + ".hcc");
        var data = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(data, data.length - h.deathBytes.length + 1));
        assertEquals(1, h.cache.load().size());
        h.open();
        h.click("Play " + PK);
        assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
        assertEquals(hasFavorite ? 1 : 2, h.downloads.get());
        assertEquals(hasFavorite ? 1 : 2, h.cache.load().size());
      }
    }
  }

  @Test public void archivePlayCanRecoverTheSelectedCameraInEitherDirection() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      for (boolean favorite : new boolean[]{true, false}) {
        try (var h = new History()) {
          var selected = firstPk ? pk : death;
          String label = firstPk ? PK : DEATH;
          var damaged = (firstPk ? h.pkBytes : h.deathBytes).clone();
          damaged[damaged.length - 1] ^= 1;
          var base = selected.open(damaged, () -> 60_000, () -> 7, true);
          assertNull(base.playbackPov());
          if (favorite) {
            h.favorites.save(base);
            h.cache.save(pk.open(h.pkBytes, () -> 60_000, () -> 7, true));
            h.cache.save(death.open(h.deathBytes, () -> 60_000, () -> 7, true));
          } else h.cache.save(base);
          var original = h.cache.load().stream().filter(e -> e.id.equals(base.id)).findFirst().get();
          h.open();
          if (favorite) h.button("Remove permanent copy for " + label);
          h.click("Play " + label);
          assertNotNull(h.v.paired.poll(3, TimeUnit.SECONDS));
          assertEquals(favorite ? 0 : 2, h.downloads.get());
          assertNotNull(h.cache.open(original).playbackPov());
          if (favorite) assertNull(h.favorites.openShared(h.favorites.load().get(0)).playbackPov());
        }
      }
    }
  }

  @Test public void aMissingCameraKeepsTheLocal3dBaseWhenOfflineOrUsing3dOnly() throws Exception {
    for (boolean only3d : new boolean[]{false, true}) {
      try (var h = new History()) {
        var base = RealViewPacket.received(h.pkBytes).base;
        var stored = h.cache.save(pk.open(base, () -> 60_000, () -> 7, true));
        if (only3d) h.v.window.setReplayStyle(KillCamConfig.ReplayStyle.REPLAY_3D_ONLY);
        h.failReplay = true;
        h.open();
        h.click("Play " + PK);
        h.v.await(false, 1, -1);
        assertEquals(only3d ? 0 : 1, h.downloads.get());
        assertArrayEquals(base, h.cache.open(stored).data);
        assertTrue(h.v.paired.isEmpty());
      }
    }
  }

  @Test public void localFavoritesOnlyReuseTheCameraOfAnIdenticalPublicCopy() throws Exception {
    for (int scenario = 0; scenario < 3; scenario++) {
      boolean same = scenario != 2, bothCached = scenario == 0;
      try (var h = new History()) {
        var saved = death.open(RealViewPacket.received(h.deathBytes).base, () -> 60_000, () -> 7, true);
        h.favorites.save(saved);
        var candidate = recording(false);
        if (!same) candidate.killer = null;
        h.cache.save(death.open(packet(candidate), () -> 60_000, () -> 7, true));
        if (bothCached) h.cache.save(pk.open(h.pkBytes, () -> 60_000, () -> 7, true));
        h.open();
        h.click("Local Deaths");
        h.button("Remove permanent copy for " + DEATH);
        h.click("Play " + DEATH);
        h.v.await(false, same ? 5 : 1, -1);
        if (bothCached) assertNotNull(h.v.paired.poll(3, TimeUnit.SECONDS));
        else assertNull(h.v.paired.poll(200, TimeUnit.MILLISECONDS));
        assertEquals(0, h.downloads.get());
        assertNull(h.favorites.openShared(h.favorites.load().get(0)).playbackPov());
      }
    }
  }

  @Test public void explicitLocalFavoritesRemainPlayableAfterTheCachedLevelIsUpdated() throws Exception {
    for (boolean camera : new boolean[]{true, false}) {
      try (var h = new History()) {
        var bytes = camera ? h.pkBytes : RealViewPacket.received(h.pkBytes).base;
        var original = pk.open(bytes, () -> 60_000, () -> 7, true);
        original.filterTotal = 0;
        h.favorites.save(original);
        h.cache.save(pk.open(bytes, () -> 60_000, () -> 7, true));
        h.v.engine.filters(ReplayDetails.HCW, 1000);
        h.open();
        h.click("Local Deaths");
        h.button("Remove permanent copy for " + PK);
        h.click("Play " + PK);
        h.v.await(false, camera ? 5 : 1, -1);
        assertEquals(0, h.downloads.get());
        assertEquals(0, h.favorites.load().get(0).publicTotal);
      }
    }
  }

  @Test public void offlineDownloadsCanUseAnIdenticalFavoriteWithCamera() throws Exception {
    for (boolean same : new boolean[]{true, false}) {
      try (var h = new History()) {
        h.v.engine.setRelayMode(null, null, false, h.favorites);
        var clip = recording(true);
        if (!same) clip.frames.get(0).state.hp = 7;
        var stored = pk.open(packet(clip), () -> 60_000, () -> 7, true);
        assertEquals(same, java.util.Arrays.equals(stored.data, RealViewPacket.received(h.pkBytes).base));
        h.favorites.save(stored);
        var cached = h.cache.save(pk.open(RealViewPacket.received(h.pkBytes).base, () -> 60_000, () -> 7, true));
        h.open();
        h.button("Remove permanent copy for " + PK);
        h.click("Play " + PK);
        h.v.await(false, same ? 5 : 1, -1);
        assertNull(h.cache.open(cached).playbackPov());
        assertEquals(0, h.downloads.get());
      }
    }
  }

  @Test public void aConfirmedBaseOnlyDownloadIsReusedUntilTheNextArchiveListing() throws Exception {
    try (var h = new History()) {
      h.deathBytes = RealViewPacket.received(h.deathBytes).base;
      var client = h.v.engine.archive();
      var first = client.download(death, () -> false).get(5, TimeUnit.SECONDS);
      h.cache.save(first);
      var repeated = h.cache.getOrDownload(death, Runnable::run, true,
          () -> client.download(death, () -> false)).get(5, TimeUnit.SECONDS);
      assertNull(repeated.playbackPov());
      assertEquals(1, h.downloads.get());
      var refreshed = new ReplayArchiveClient.Entry(death.id, death.at, DEATH, 243, false, 1700, -1);
      h.deathBytes = packet(recording(false));
      var updated = h.cache.getOrDownload(refreshed, Runnable::run, true,
          () -> client.download(refreshed, () -> false)).get(5, TimeUnit.SECONDS);
      assertNotNull(updated.playbackPov());
      assertEquals(2, h.downloads.get());
    }
  }

  @Test public void delayedAnnouncementPersistsTheVictimLevelWithoutRenewingThePk() throws Exception {
    try (var h = new History()) {
      h.v.engine.regularWorld(false);
      h.cache.save(death.open(h.deathBytes, () -> 60_000, () -> 7, true));
      h.open();
      h.sendPk = true;
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (h.cache.load().size() < 2 && System.nanoTime() < end) Thread.sleep(10);
      var first = h.cache.load().stream().filter(e -> e.pk).findFirst().get();
      assertEquals(0, first.total);
      byte[] view = h.cache.open(first).playbackPov();
      assertNotNull(view);
      h.v.engine.onBroadcast(new DeathBroadcast.Death("Mega Hard", "HCW Demo", "1700"), 500, null);
      var restarted = new DownloadedReplays(() -> h.root, System::currentTimeMillis);
      end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (restarted.open(first).filterTotal == 0 && System.nanoTime() < end) Thread.sleep(10);
      var updated = restarted.load().stream().filter(e -> e.pk).findFirst().get();
      assertEquals(1700, updated.total);
      assertEquals(first.downloadedAt, updated.downloadedAt);
      assertEquals(first.receivedAt, updated.receivedAt);
      assertArrayEquals(view, restarted.open(updated).playbackPov());
      h.v.engine.clear();
      h.v.engine.setRelayMode(null, null, false, h.favorites);
      h.v.engine.filters(ReplayDetails.HCW, 1000);
      SwingUtilities.invokeAndWait(h.v.history::filtersChanged);
      h.button("Play " + PK);
      h.click("Play " + DEATH);
      assertNotNull(h.v.paired.poll(3, TimeUnit.SECONDS));
      assertEquals(0, h.downloads.get());
    }
  }

  @Test public void selectedCameraRepairRequiresTheOriginalBaseAndCurrentAudience() throws Exception {
    for (boolean changeAudience : new boolean[]{true, false}) {
      try (var h = new History()) {
        var base = RealViewPacket.received(h.deathBytes).base;
        var stored = h.cache.save(death.open(base, () -> 60_000, () -> 7, true));
        if (changeAudience) h.delayDeath = true;
        else {
          var different = recording(false);
          different.killer = null;
          h.deathBytes = packet(different);
          assertFalse(java.util.Arrays.equals(base, RealViewPacket.received(h.deathBytes).base));
        }
        h.open();
        h.click("Play " + DEATH);
        if (changeAudience) {
          assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
          h.v.engine.audience(Set.of());
          h.resume.countDown();
          h.button("Play " + DEATH);
          assertNull(h.v.frames.poll(250, TimeUnit.MILLISECONDS));
        } else h.v.await(false, 1, -1);
        assertEquals(1, h.downloads.get());
        assertArrayEquals(base, h.cache.open(stored).data);
        assertNull(h.cache.open(stored).playbackPov());
        assertTrue(h.v.paired.isEmpty());
      }
    }
  }

  @Test public void onlyTheSameReplayCanSupplyAMissingTotalAndNeverReplaceAnExistingCamera() throws Exception {
    try (var h = new History()) {
      var first = pk.open(h.pkBytes, () -> 60_000, () -> 7, true);
      first.estimatedTime = true;
      first.filterTotal = 0;
      var header = h.cache.save(first);
      var different = recording(true);
      different.name = "Other";
      assertNull(h.cache.save(pk.open(packet(different), () -> 60_000, () -> 7, true)));
      assertEquals(0, h.cache.open(header).filterTotal);
      var update = pk.open(first.data, () -> 60_000, () -> 7, true);
      assertNull(update.playbackPov());
      var enriched = h.cache.save(update);
      assertEquals(1700, enriched.total);
      assertEquals(header.downloadedAt, enriched.downloadedAt);
      assertTrue(enriched.receiptTime);
      assertArrayEquals(first.playbackPov(), h.cache.open(header).playbackPov());
      update.filterTotal = 1900;
      assertNull(h.cache.save(update));
      assertEquals(1700, h.cache.open(enriched).filterTotal);
    }
  }

  @Test public void aNonReciprocalArchiveResponseIsNotCachedAsASecondRecording() throws Exception {
    try (var h = new History()) {
      var unknown = recording(false);
      unknown.killer = null;
      h.deathBytes = packet(unknown);
      h.delayDeath = true;
      h.open();
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      h.resume.countDown();
      assertNull(h.v.paired.poll(300, TimeUnit.MILLISECONDS));
      assertEquals(2, h.downloads.get());
      assertEquals(1, h.cache.load().size());
    }
  }

  @Test public void aDamagedCameraCanBeRecoveredWithoutRenewingTheBaseReplay() throws Exception {
    try (var h = new History()) {
      var victim = death.open(h.deathBytes, () -> 60_000, () -> 7, true);
      var original = h.cache.save(victim);
      var file = h.path.resolve("downloaded-replays").resolve(victim.id + ".hcc");
      var data = Files.readAllBytes(file);
      data[data.length - 1] ^= 1;
      Files.write(file, data);
      var base = h.cache.open(original);
      assertNotNull(base);
      assertNull(base.playbackPov());
      assertArrayEquals(victim.data, base.data);
      h.open();
      h.click("Play " + PK);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      assertEquals(2, h.downloads.get());
      assertArrayEquals(victim.playbackPov(), h.cache.open(original).playbackPov());
      assertTrue(h.cache.load().contains(original));
      h.click("Play " + PK);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      assertEquals(2, h.downloads.get());
    }
  }

  @Test public void estimatedReceiptMayUseTheOriginalArchiveLevelWithoutRenewingRetention() throws Exception {
    try (var h = new History()) {
      var first = pk.open(h.pkBytes, () -> 60_000, () -> 7, true);
      first.estimatedTime = true;
      first.filterTotal = 0;
      h.cache.save(first);
      var stored = h.cache.load().get(0);
      assertTrue(h.cache.open(stored).estimatedTime);
      assertEquals(0, h.cache.open(stored).filterTotal);
      var matched = h.cache.open(pk.favoriteId(), pk);
      assertEquals(1700, matched.filterTotal);
      assertEquals(first.receivedAt, matched.receivedAt);
      assertEquals(stored.downloadedAt, h.cache.load().get(0).downloadedAt);
      var outdated = new ReplayArchiveClient.Entry(pk.id, at - 90_001, pk.player, 243, true, 2000, -1);
      assertNull(h.cache.open(pk.favoriteId(), outdated));
    }
  }

  @Test public void ambiguousRowsAndThreeDimensionalOnlyNeverDownloadAnExtraClip() throws Exception {
    for (boolean ambiguous : new boolean[]{true, false}) {
      try (var h = new History()) {
        if (ambiguous) h.rows += row(new ReplayArchiveClient.Entry(68, at, DEATH, 243, false, 1700, -1));
        else h.v.window.setReplayStyle(KillCamConfig.ReplayStyle.REPLAY_3D_ONLY);
        h.open();
        h.click("Play " + PK);
        h.v.await(false, ambiguous ? 5 : 3, -1);
        assertNull(h.v.paired.poll(200, TimeUnit.MILLISECONDS));
        assertEquals(1, h.downloads.get());
        assertEquals(1, h.pages.get());
      }
    }
  }

  @Test public void restoredFavoritesUseVictimLevelAndRespectAudienceChangesWithoutRequests() throws Exception {
    try (var h = new History()) {
      h.favorites.save(pk.open(h.pkBytes, () -> 60000, () -> 7, true));
      h.favorites.save(death.open(h.deathBytes, () -> 60000, () -> 7, true));
      var savedPk = h.favorites.load().get(0);
      assertTrue(savedPk.pk);
      assertFalse(savedPk.shareable());
      assertEquals(1700, h.favorites.openShared(savedPk).filterTotal);
      h.v.engine.filters(ReplayDetails.HCW, 1);
      h.open();
      h.click("Local Deaths");
      h.click("Play " + DEATH);
      int id = h.v.await(false, 5, -1).id;
      h.v.engine.control(id, 't', 9999, 0);
      h.v.await(false, 4, 9999);
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      h.v.engine.control(id, 'v', PK_CAM, 0);
      h.v.await(true, 4, 9999);
      h.v.engine.audience(Set.of());
      h.v.await(false, 4, 9999);
      h.v.engine.audience(Set.of("mega hard"));
      assertNotNull(h.v.paired.poll(5, TimeUnit.SECONDS));
      h.v.engine.control(id, 'v', PK_CAM, 0);
      h.v.await(true, 4, 9999);
      assertEquals(0, h.downloads.get());
    }
  }

  @Test public void aLateDownloadCannotResurrectAClosedOrReplacedReplay() throws Exception {
    try (var h = new History()) {
      h.delayDeath = true;
      h.open();
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      var current = h.v.current;
      h.v.engine.playHistoryDeath(entry(recording(true), 500), 243);
      h.v.await(false, 5, -1);
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (current.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
      assertFalse(current.getAsBoolean());
      h.resume.countDown();
      assertNull(h.v.paired.poll(200, TimeUnit.MILLISECONDS));
      assertEquals(1, h.cache.load().size());
    }
  }

  @Test public void stillEligibleArchiveCameraSurvivesFilterChangesWithoutAnotherDownload() throws Exception {
    try (var h = new History()) {
      h.delayDeath = true;
      h.open();
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      int id = h.v.await(false, 5, -1).id;
      h.v.engine.filters(ReplayDetails.HCW, 1000);
      h.v.engine.audience(Set.of("mega hard"));
      SwingUtilities.invokeAndWait(h.v.history::filtersChanged);
      h.v.engine.control(id, 't', 10011, 0);
      h.v.await(false, 4, 10011);
      h.resume.countDown();
      assertNotNull(h.v.paired.poll(3, TimeUnit.SECONDS));
      assertEquals(2, h.downloads.get());
      assertEquals(2, h.cache.load().size());
      assertEquals(1, h.v.opens.get());
    }
  }

  @Test public void delayedNearbyPageKeepsTheOriginalRequestWhileThePrimaryIsAllowed() throws Exception {
    try (var h = new History()) {
      var rows = new StringBuilder();
      for (int id = 109; id > 70; id--) rows.append(row(new ReplayArchiveClient.Entry(
          id, at, "Other", 243, false, 1700, -1)));
      h.rows = rows.append(row(pk)).toString();
      h.delayNearby = true;
      h.open();
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      int id = h.v.await(false, 5, -1).id;
      h.v.engine.filters(ReplayDetails.HCW, 1000);
      h.v.engine.control(id, 't', 10011, 0);
      h.v.await(false, 4, 10011);
      h.resume.countDown();
      assertNotNull(h.v.paired.poll(3, TimeUnit.SECONDS));
      assertEquals(2, h.pages.get());
      assertEquals(2, h.downloads.get());
    }
  }

  @Test public void newlyAmbiguousArchivePageDiscardsTheInflightCamera() throws Exception {
    try (var h = new History()) {
      h.delayDeath = true;
      h.open();
      h.click("Play " + PK);
      assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
      h.rows += row(new ReplayArchiveClient.Entry(68, at, "Mega Hard", 243, false, 1700, -1));
      h.v.engine.filters(ReplayDetails.HCW, 1000);
      SwingUtilities.invokeAndWait(h.v.history::filtersChanged);
      h.button("Play Mega Hard");
      h.resume.countDown();
      assertNull(h.v.paired.poll(300, TimeUnit.MILLISECONDS));
      assertEquals(2, h.downloads.get());
      assertEquals(1, h.cache.load().size());
    }
  }

  @Test public void restoringFiltersCannotReviveAnAlreadyExcludedArchiveCamera() throws Exception {
    for (boolean onlyCompanion : new boolean[]{true, false}) {
      try (var h = new History()) {
        if (onlyCompanion) h.rows = row(pk) + row(death).replace("\t1700\t", "\t900\t");
        h.delayDeath = true;
        h.open();
        h.click("Play " + PK);
        assertTrue(h.blocked.await(5, TimeUnit.SECONDS));
        int id = h.v.await(false, 5, -1).id;
        if (onlyCompanion) {
          h.v.engine.filters(ReplayDetails.HCW, 1000);
          h.v.engine.filters(ReplayDetails.HCW, 0);
        } else {
          h.v.engine.audience(Set.of());
          h.v.engine.audience(null);
        }
        h.v.engine.control(id, 't', 10012, 0);
        h.v.await(false, 4, 10012);
        h.resume.countDown();
        assertNull(h.v.paired.poll(300, TimeUnit.MILLISECONDS));
        assertEquals(2, h.downloads.get());
        assertEquals(1, h.cache.load().size());
      }
    }
  }

  @Test public void staleTemporaryCameraCannotRenewItsSevenDayLifetime() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    long now = System.currentTimeMillis();
    var saved = favorites.save(entry(recording(true), now - ReplayNames.WEEK_MS + 8000));
    favorites.setStarred(saved, false, now);
    long expires = favorites.openShared(saved).expiresAt;
    assertTrue(expires - KillCamRuntime.now() <= 8000);
    var old = favorites.save(entry(recording(true), now - ReplayNames.WEEK_MS));
    favorites.setStarred(old, false, now - 1000);
    assertThrows(IOException.class, () -> favorites.openShared(old));
    assertEquals(1, favorites.load().size());
  }
}
