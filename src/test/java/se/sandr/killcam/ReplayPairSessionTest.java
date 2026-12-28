package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayPlayback.*;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import net.runelite.client.util.Filepath;
import okhttp3.*;
import okio.Buffer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import se.sandr.killcam.KillCamConfig.Display;
import se.sandr.killcam.RecentDeaths.Delivery;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;

public class ReplayPairSessionTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private static final DeathBroadcast.Death KILL = new DeathBroadcast.Death("Mega Hard", "HCW Demo", "1700");

  private static final class Feed implements AutoCloseable {
    final LinkedBlockingQueue<byte[]> packets = new LinkedBlockingQueue<>(), uploads = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<Integer> statuses = new LinkedBlockingQueue<>();
    final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      var reply = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK");
      if ("POST".equals(request.method())) {
        var buffer = new Buffer();
        request.body().writeTo(buffer);
        uploads.add(buffer.readByteArray());
        var status = statuses.poll();
        return reply.code(status == null ? 204 : status).body(ResponseBody.create(null, "")).build();
      }
      long cursor = Long.parseLong(request.url().queryParameter("after"));
      byte[] bytes = cursor < 0 ? null : packets.poll();
      if (bytes != null && bytes.length > 10 && bytes[10] == '\n' && bytes[0] == '1')
        reply.header("Content-Type", HcwNotice.TYPE);
      return reply.code(bytes == null ? 204 : 200)
          .header("HCW-Cursor", Long.toString(cursor < 0 ? 0 : bytes == null ? cursor : cursor + 1))
          .header("HCW-PK", "1").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
          .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
          .header(ReplayPrecision.HEADER, "1").header(ReplayPrecision.BARS_HEADER, "1")
          .header(RealViewPacket.HEADER, "1")
          .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT))
          .body(ResponseBody.create(null, bytes == null ? new byte[0] : bytes)).build();
    }).build();

    void connect(Viewer v, Display display, boolean regular, FavoriteReplays store) {
      v.engine.setClientRevision(243);
      v.engine.display(display);
      v.engine.regularWorld(regular);
      v.engine.notices(regular);
      v.engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), store != null, store);
    }

    public void close() {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static void waitFor(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + SECONDS.toNanos(5);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
    assertTrue(condition.getAsBoolean());
  }

  private static int paused(Viewer v) throws Exception {
    int id = v.await(false, 5, -1).id;
    v.engine.control(id, 't', 10020, 0);
    v.await(false, 4, 10020);
    return id;
  }

  @Test public void aLateSecondUploadPairsInPlaceAndNeverQueuesASecondPopup() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      try (var feed = new Feed(); var v = new Viewer()) {
        feed.connect(v, Display.POPUP, false, null);
        v.engine.onBroadcast(KILL, 500, null);
        feed.packets.add(packet(recording(firstPk)));
        int id = paused(v);
        feed.packets.add(packet(recording(!firstPk)));
        assertNotNull(v.paired.poll(5, SECONDS));
        assertEquals(2, v.engine.visibleDeaths().size());
        v.engine.control(id, 'v', firstPk ? DEATH_CAM : PK_CAM, 10020);
        assertEquals(firstPk ? 0 : 42, v.await(true, 4, 10020).hp);
        v.engine.control(id, 'x', 0, 0);
        assertNull(v.frames.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertEquals(1, v.alerts.get());
        assertEquals(1, v.opens.get());
        assertEquals(1, v.links.get());
        assertTrue(feed.uploads.isEmpty());
      }
    }
  }

  @Test public void aContradictoryLatePublicNoticeDropsAnAlreadySelectedCamera() throws Exception {
    try (var feed = new Feed(); var v = new Viewer()) {
      var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
      var cache = new DownloadedReplays(() -> root, System::currentTimeMillis);
      var saved = new FavoriteReplays(() -> root);
      SwingUtilities.invokeAndWait(() -> v.history = new ReplayHistoryPanel(v.engine, saved, cache,
          e -> CompletableFuture.completedFuture(true), d -> v.engine.playHistoryDeath(d, 243),
          e -> v.engine.playFavorite(saved, e, 243), demo -> {}, () -> true, hide -> {}));
      feed.connect(v, Display.CAMERA, true, null);
      feed.packets.add(packet(recording(true)));
      feed.packets.add(packet(recording(false)));
      waitFor(() -> v.engine.visibleDeaths().size() == 2);
      v.engine.playRecentDeath(v.engine.visibleDeaths().get(1).id);
      int id = paused(v);
      assertNotNull(v.paired.poll(5, SECONDS));
      v.engine.control(id, 'v', DEATH_CAM, 0);
      assertEquals(0, v.await(true, 4, 10020).hp);
      long end = System.nanoTime() + SECONDS.toNanos(5);
      while (cache.load().size() != 2 && System.nanoTime() < end) Thread.sleep(5);
      var stored = cache.load();
      assertEquals(2, stored.size());
      SwingUtilities.invokeAndWait(() -> {});
      feed.packets.add(HcwNotice.parse("Someone killed Mega Hard (1700) with a 10 damage hit in Lumbridge.",
          (int) (System.currentTimeMillis() / 1000)).bytes());
      assertEquals(42, v.await(false, 4, 10020).hp);
      v.engine.control(id, 'v', DEATH_CAM, 0);
      v.engine.control(id, 't', 10021, 0);
      v.await(false, 4, 10021);
      assertTrue(v.paired.isEmpty());
      for (var entry : stored) {
        assertTrue(entry.id.getLeastSignificantBits() > 0);
        v.engine.playHistoryDeath(cache.open(entry), 243);
        int next = paused(v);
        assertNull(v.paired.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS));
        v.engine.control(next, 'v', entry.pk ? DEATH_CAM : PK_CAM, 0);
        v.engine.control(next, 't', 10021, 0);
        assertEquals(entry.pk ? 42 : 0, v.await(false, 4, 10021).hp);
      }
      SwingUtilities.invokeAndWait(v.history::close);
    }
  }

  @Test public void viewingTheOtherRowConsumesItsPreviouslyPendingIconOrPopup() throws Exception {
    for (Display display : new Display[]{Display.CAMERA, Display.POPUP}) {
      try (var feed = new Feed(); var v = new Viewer()) {
        v.engine.setAutomaticPaused(true);
        feed.connect(v, display, false, null);
        v.engine.onBroadcast(KILL, 500, null);
        feed.packets.add(packet(recording(true)));
        feed.packets.add(packet(recording(false)));
        waitFor(() -> v.engine.visibleDeaths().size() == 2);
        if (display == Display.CAMERA) assertEquals(1, v.engine.inbox.count());
        v.engine.playRecentDeath(v.engine.visibleDeaths().get(0).id);
        int id = paused(v);
        assertNotNull(v.paired.poll(5, SECONDS));
        v.engine.control(id, 'v', PK_CAM, 0);
        assertEquals(42, v.await(true, 4, 10020).hp);
        waitFor(() -> v.engine.inbox.count() == 0);
        v.engine.control(id, 'x', 0, 0);
        v.engine.setAutomaticPaused(false);
        assertNull(v.frames.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertEquals(1, v.opens.get());
      }
    }
  }

  @Test public void delayedHistoryCannotRestoreAnAmbiguousCamera() throws Exception {
    try (var feed = new Feed(); var v = new Viewer()) {
      feed.connect(v, Display.CAMERA, true, null);
      long at = System.currentTimeMillis();
      v.engine.playHistoryDeath(entry(recording(true), at), 243);
      int id = paused(v);
      var callback = v.requests.poll(5, SECONDS);
      assertNotNull(callback);
      var current = v.current;
      assertTrue(current.getAsBoolean());
      feed.packets.add(packet(recording(false)));
      assertNotNull(v.paired.poll(5, SECONDS));
      var first = v.engine.visibleDeaths().get(0);
      v.engine.control(id, 'v', DEATH_CAM, 0);
      v.await(true, 4, 10020);
      assertFalse(current.getAsBoolean());
      feed.packets.add(packet(recording(false)));
      v.await(false, 4, 10020);
      assertEquals(2, v.engine.visibleDeaths().size());
      assertFalse(current.getAsBoolean());
      callback.accept(first);
      v.engine.control(id, 'v', DEATH_CAM, 0);
      v.engine.control(id, 't', 10021, 0);
      assertEquals(42, v.await(false, 4, 10021).hp);
      assertTrue(v.paired.isEmpty());
    }
  }

  @Test public void latestSkipsFilteredNewerClips() throws Exception {
    try (var feed = new Feed(); var v = new Viewer()) {
      feed.connect(v, Display.CAMERA, true, null);
      feed.packets.add(packet(recording(true)));
      var later = recording(false);
      later.name = "Other";
      feed.packets.add(packet(later));
      waitFor(() -> v.engine.visibleDeaths().size() == 2);
      v.engine.audience(Set.of("mega hard"));
      v.engine.playLatestDeath(null, 243);
      int id = paused(v);
      v.engine.control(id, 't', 10021, 0);
      assertEquals(42, v.await(false, 4, 10021).hp);
    }
  }

  private static void recordLoss(Viewer v, boolean announced, int elapsed) {
    v.engine.localPlayerName(KILL.player);
    long start = KillCamRuntime.now() - ReplayFixture.DEATH - elapsed;
    var view = new PovTrack.Buffer();
    view.put(PovTrack.CAM, start, PovFixedTest.eye().clone());
    view.put(PovTrack.DOTS, start, 21, 4);
    for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      var sample = ReplayFixture.sample(t, 243);
      sample.name = KILL.player;
      sample.rich = true;
      sample.pov = view;
      sample.stats = new ReplayStats(1700, 98, null, null, 0, 0);
      if (t <= ReplayFixture.DEATH) sample.crowd = new ReplayCrowd.Observation[]{
        new ReplayCrowd.Observation(25, -1, sample.look, sample.state.npc.actor,
            KILL.killer, start + t, KILL.killer, 99)
      };
      if (announced && t == ReplayFixture.DEATH) v.engine.onBroadcast(KILL, 500, KILL.player);
      assertTrue(v.engine.observe(start + t, sample));
      if (t == ReplayFixture.DEATH + 100) assertTrue(v.engine.confirm(start + t, start + ReplayFixture.DEATH));
    }
  }

  @Test public void lateKillerCanIdentifyOnlyAFreshAlreadySharedLossWithoutAnotherUpload() throws Exception {
    for (boolean fresh : new boolean[]{true, false}) {
      var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
      try (var feed = new Feed(); var v = new Viewer()) {
        feed.connect(v, Display.CAMERA, false, new FavoriteReplays(() -> root));
        recordLoss(v, false, fresh ? 5000 : 16000);
        waitFor(() -> !v.engine.visibleDeaths().isEmpty() && v.engine.visibleDeaths().get(0).delivery == Delivery.SENT);
        var own = v.engine.visibleDeaths().get(0);
        assertNull(ReplayPair.shared(own));
        v.engine.playRecentDeath(own.id);
        int id = paused(v);
        feed.packets.add(packet(recording(true)));
        v.engine.onBroadcast(KILL, 500, KILL.player);
        waitFor(() -> v.engine.visibleDeaths().size() == 2);
        if (fresh) {
          assertNotNull(v.paired.poll(5, SECONDS));
          assertNotNull(ReplayPair.shared(own));
          v.engine.control(id, 'v', PK_CAM, 0);
          assertEquals(42, v.await(true, 4, 10020).hp);
        } else {
          assertNull(v.paired.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS));
          assertNull(ReplayPair.shared(own));
        }
        assertEquals(1, feed.uploads.size());
      }
    }
  }

  @Test public void aRelaySizeFallbackTo3dNeverExposesTheLocalCamera() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
    try (var feed = new Feed(); var v = new Viewer()) {
      feed.statuses.add(413);
      feed.connect(v, Display.CAMERA, false, new FavoriteReplays(() -> root));
      recordLoss(v, true, ReplayClip.AFTER);
      waitFor(() -> !v.engine.visibleDeaths().isEmpty() && v.engine.visibleDeaths().get(0).delivery == Delivery.SENT);
      var own = v.engine.visibleDeaths().get(0);
      assertNotNull(own.localPov);
      assertEquals(2, feed.uploads.size());
      assertNotNull(RealViewPacket.received(feed.uploads.remove()).companion);
      assertNull(RealViewPacket.received(feed.uploads.remove()).companion);
      feed.packets.add(packet(recording(true)));
      waitFor(() -> v.engine.visibleDeaths().size() == 2);
      v.engine.playRecentDeath(v.engine.visibleDeaths().get(0).id);
      paused(v);
      assertNull(v.paired.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS));
      assertNull(ReplayPair.shared(own));
    }
  }

  @Test public void aConfirmedRetryRestoresOnlyTheAcknowledgedFilteredCamera() throws Exception {
    assertConfirmedRetry(true);
    assertConfirmedRetry(false);
  }

  @Test public void previouslySavedPublicCameraAndConfirmedCopyShareOneViewedState() throws Exception {
    for (boolean playArchive : new boolean[]{true, false}) {
      var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
      var saved = new FavoriteReplays(() -> root);
      var cache = new DownloadedReplays(() -> root, System::currentTimeMillis);
      try (var feed = new Feed(); var v = new Viewer()) {
        feed.connect(v, Display.CAMERA, false, saved);
        recordLoss(v, true, ReplayClip.AFTER);
        waitFor(() -> !v.engine.visibleDeaths().isEmpty() && v.engine.visibleDeaths().get(0).shared != null);
        var own = v.engine.visibleDeaths().get(0);
        var packet = RealViewPacket.received(feed.uploads.remove());
        var remote = packet.entry(new java.util.UUID(0, 101), ReplayArchiveClient.decodePublic(packet),
            own.receivedAt + 1, own.expiresAt, true);
        var favorite = saved.save(remote);
        assertTrue(saved.viewed().isEmpty());
        SwingUtilities.invokeAndWait(() -> {
          v.history = new ReplayHistoryPanel(v.engine, saved, cache, null,
              d -> {}, entry -> {}, demo -> {}, () -> true, b -> {});
          v.history.ownDeathSaved(favorite);
          v.history.viewed(playArchive ? remote.id : own.id);
        });
        try {
          long deadline = System.nanoTime() + SECONDS.toNanos(5);
          while (saved.viewed().size() < 2 && System.nanoTime() < deadline) Thread.sleep(5);
          assertEquals(Set.of(own.id, remote.id), saved.viewed());
        } finally { SwingUtilities.invokeAndWait(v.history::close); }
      }
    }
  }

  private void assertConfirmedRetry(boolean announced) throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
    var store = new FavoriteReplays(() -> root);
    try (var feed = new Feed(); var v = new Viewer()) {
      feed.statuses.add(400);
      feed.connect(v, Display.CAMERA, false, store);
      recordLoss(v, announced, 5000);
      assertTrue(v.notices.poll(5, SECONDS).contains("upload failed"));
      var saved = store.load().get(0);
      assertEquals(Delivery.FAILED, saved.delivery);
      var own = v.engine.visibleDeaths().get(0);
      assertNull(ReplayPair.shared(own));
      if (!announced) v.engine.onBroadcast(KILL, 500, KILL.player);
      feed.packets.add(packet(recording(true)));
      waitFor(() -> v.engine.visibleDeaths().size() == 2);
      v.engine.playRecentDeath(v.engine.visibleDeaths().get(0).id);
      int id = paused(v);
      assertTrue(v.paired.isEmpty());
      v.engine.offerShare(saved).answer(true);
      var alt = v.paired.poll(5, SECONDS);
      assertNotNull(alt);
      assertTrue(alt.fromRelay && alt.publicTrack);
      assertEquals(0, alt.pov.total(PovTrack.DOTS));
      assertEquals(Delivery.SENT, own.delivery);
      assertEquals(2, feed.uploads.size());
      v.engine.control(id, 'v', DEATH_CAM, 0);
      assertEquals(0, v.await(true, 4, 10020).hp);
    }
  }
}
