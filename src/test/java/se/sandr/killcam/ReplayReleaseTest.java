package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class ReplayReleaseTest {
  private static ReplayClip detailed(ReplayClip clip) {
    clip.rich = clip.localMotion = true;
    for (ReplayClip.Frame f : clip.frames) {
      f.state.actor.motion = new KillCamRuntime.MotionData(f.time % 128, 10, 819, 2, true);
      f.state.npc.crowdKey = 11;
      f.state.npc.actor.motion = new KillCamRuntime.MotionData(13, 65, -1, 0, true);
    }
    return clip;
  }

  @Test public void partialHistoryNeedsAConfirmedLossAndSeeksToFirstObservation() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    recorder.sample(death - 1300, ReplayFixture.sample(death - 1300, 243));
    assertTrue(recorder.sample(death, ReplayFixture.sample(death, 243)));
    assertNull(recorder.finish(death + ReplayClip.AFTER));
    recorder.confirm(death + ReplayClip.AFTER, death);
    ReplayClip clip = recorder.finish(death + ReplayClip.AFTER);
    byte[] data = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    ReplayClip copy = ReplayCodec.decode(data);
    assertEquals(8700, copy.availableFrom);
    assertEquals(8700, copy.frames.get(0).time);
    assertEquals(10_000, copy.frames.get(1).time);
    ReplayPlayback playback = new ReplayPlayback(copy, 0);
    playback.control('t', 0, 0, null, 90);
    assertEquals(8700, playback.time(90));
    assertNull(ReplayCodec.legacyCopy(copy, 20480));
    assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(clip, true));
    System.out.println("Partial pre-roll 1300 ms: " + data.length + " bytes");
  }

  @Test public void denseRecordingSurvivesHistoryPressure() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int i = 0; i <= 14600; i += 10) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(i, 243);
      sample.rich = true;
      recorder.sample(i, sample);
    }
    recorder.confirm(14600, ReplayFixture.DEATH);
    ReplayClip clip = recorder.finish(14600);
    assertNotNull(clip);
    assertTrue(clip.frames.size() <= ReplayClip.MAX_FRAMES);
    assertTrue(clip.frames.stream().anyMatch(f -> f.time == 10_000 && f.state.hp == 0));
    assertTrue(clip.frames.stream().anyMatch(f -> f.state.shot != null));
    assertTrue(ReplayCodec.encodeForRelay(clip, true, 20480, true).length <= 20480);
  }

  @Test public void cameraIsOmittedAndLegacyAndRichRemainReadable() throws Exception {
    ReplayClip clip = detailed(ReplayFixture.clip(243));
    byte[] rich = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    clip.frames.get(0).state.camera = new int[] {1500, 411, 3990};
    assertArrayEquals(rich, ReplayCodec.encodeForRelay(clip, true, 20480, true));
    ReplayClip copy = ReplayCodec.decode(rich);
    assertTrue(ReplayCodec.validRelayPayload(copy));
    assertFalse(ReplayCodec.validRelayPayload(ReplayCodec.decode(ReplayCodec.encode(clip))));
    assertArrayEquals(rich, ReplayCodec.encode(copy));
    assertEquals(819, copy.frames.get(0).state.actor.motion.movement);
    assertArrayEquals(ReplayClip.standardCamera(), copy.frames.get(0).state.camera);
    assertFalse(ReplayCodec.decode(ReplayCodec.legacyCopy(copy, 8192)).rich);
    assertTrue(ReplayCodec.encodeForRelay(clip, true, 8192, false)[0] <= 11);
    assertFalse(ReplayCodec.decode(rich).fromRelay);
    for (ReplayDemo demo : ReplayDemo.values()) {
      ReplayClip local = demo.load(243);
      assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(local, true, 20480, true));
      if (demo == ReplayDemo.ENTRANA) {
        assertThrows(IOException.class, () -> ReplayCodec.encode(local));
        ReplayClip death = ReplayDemo.deathCam(local);
        assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(death, true, 20480, true));
      } else assertTrue(ReplayCodec.encode(local).length > 0);
    }
  }

  @Test public void relaySupportAloneDoesNotShareUnmatchedPlayers() throws Exception {
    for (String killer : new String[]{null, "not observed"}) {
      ReplayClip clip = detailed(ReplayFixture.multiPvpClip(243));
      clip.killer = killer;
      ReplayClip copy = ReplayCodec.decode(ReplayCodec.encodeForRelay(clip, true, 20480, true));
      assertTrue(ReplayCodec.validRelayPayload(copy));
      assertTrue(copy.crowd.frames.stream().flatMap(frame -> Arrays.stream(frame.members))
          .allMatch(actor -> actor.model >= 0));
      assertTrue(copy.crowd.shots.isEmpty());
      assertEquals(ReplayFixture.clip(243).looks.size(), copy.looks.size());
    }
  }

  @Test public void multiKeepsTenNpcsAndTenFightersButNoBystanderLooksOrShots() throws Exception {
    ReplayClip clip = detailed(ReplayFixture.multiPvpClip(243));
    for (int i = 1; i < clip.crowd.frames.size() - 1; i++) {
      ReplayCrowd.Frame old = clip.crowd.frames.get(i);
      ReplayCrowd.Member[] next = Arrays.copyOf(old.members, 20);
      for (int k = 10; k < 20; k++)
        next[k] = new ReplayCrowd.Member(k + 1, 260 + k, clip.frames.get(i).state.npc.actor);
      clip.crowd.frames.set(i, new ReplayCrowd.Frame(old.time, next));
    }
    clip.crowd.shots.add(new ReplayCrowd.Shot(6600, 123, 0, 400, 3223, 3220, 3224, 3218, null, true));
    byte[] data = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    ReplayClip copy = ReplayCodec.decode(data);
    assertTrue(ReplayCodec.validRelayPayload(copy));
    assertTrue(copy.combatants.isEmpty());
    assertEquals(19, copy.crowd.frames.get(copy.crowd.frameAt(3000)).members.length);
    assertEquals(10, Arrays.stream(copy.crowd.frames.get(copy.crowd.frameAt(3000)).members)
        .filter(m -> m.model < 0).count());
    assertEquals(11, copy.crowd.shots.size());
    assertFalse(copy.crowd.shots.stream().anyMatch(s -> s.effect == 89));
    assertTrue(copy.crowd.shots.stream().anyMatch(s -> s.effect == 123));
    System.out.println("10 NPC + 10 players: " + data.length + " bytes. Legacy: "
        + ReplayCodec.legacyCopy(copy, 20480).length + " bytes");
    ReplayClip dense = detailed(ReplayFixture.densePvpClip(243));
    byte[] reduced = ReplayCodec.encodeForRelay(dense, true, 20480, true);
    assertTrue(reduced.length <= 20480);
    assertTrue(ReplayCodec.decode(reduced).frames.stream().anyMatch(f -> f.time == 10_000 && f.state.hp == 0));
    System.out.println("Random high entropy: " + reduced.length + " bytes");
  }

  @Test public void postDeathInteractionAndUnmatchedPacketsStayPrivate() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int i = 0; i <= 14600; i += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(i, 243);
      sample.rich = true;
      sample.crowd = new ReplayCrowd.Observation[] {
        new ReplayCrowd.Observation(17, -1, sample.look, sample.state.actor, i > ReplayFixture.DEATH ? "Someone" : null, i)
      };
      recorder.sample(i, sample);
    }
    recorder.confirm(14600, ReplayFixture.DEATH);
    ReplayClip clip = recorder.finish(14600);
    assertTrue(clip.combatants.isEmpty());
    byte[] data = ReplayCodec.encodeForRelay(clip, true, 20480, true);
    assertTrue(ReplayCodec.decode(data).crowd.empty());
    RecentDeaths recent = new RecentDeaths();
    RecentDeaths.Death entry = recent.remember(clip, data, 5000, 99000, false);
    assertNull(recent.find(clip.name, 5000, 243, 5000));
    assertNull(recent.latest(null, 243, 5000));
    assertNull(recent.get(entry.id, 5000));
    assertEquals(List.of(), recent.visibleDeaths(5000));
  }

  @Test public void compactTracksKeepOneDisappearanceAndTheNextArrival() throws Exception {
    ReplayClip rich = ReplayCodec.decode(ReplayCodec.encodeForRelay(
        detailed(ReplayFixture.multiPvpClip(243)), true, 20480, true));
    ReplayCrowd.Member player = rich.crowd.frames.stream().flatMap(f -> Arrays.stream(f.members))
        .filter(m -> m.model < 0).findFirst().orElseThrow();
    ReplayCrowd.Member npc = new ReplayCrowd.Member(30, 260, player.actor);
    rich.crowd.frames.clear();
    for (int i = 0; i < 10; i++) {
      ReplayCrowd.Member actor = i == 2 || i == 6 ? player : npc;
      rich.crowd.frames.add(new ReplayCrowd.Frame(3000 + i * 100, new ReplayCrowd.Member[]{actor}));
    }
    ReplayClip compact = ReplayCodec.decode(ReplayCodec.legacyCopy(rich, 8192));
    assertArrayEquals(new int[]{200, 300, 600, 700},
        compact.crowd.frames.stream().mapToInt(f -> f.time).toArray());
    assertEquals(0, compact.crowd.frames.get(compact.crowd.frameAt(550)).members.length);
    assertEquals(1, compact.crowd.frames.get(compact.crowd.frameAt(600)).members.length);
    assertEquals(0, compact.crowd.frames.get(compact.crowd.frameAt(900)).members.length);
  }

  @Test public void oversizedLocalDeathRetainsItsClipWhenFirstFrameRunsOutOfMemory() throws Exception {
    AtomicLong clock = new AtomicLong();
    var loading = new LinkedBlockingQueue<ReplayEngine.Assets>();
    var opened = new LinkedBlockingQueue<String>();
    var attempts = new AtomicInteger();
    var raw = new LinkedBlockingQueue<ReplayClip>();
    var notices = new LinkedBlockingQueue<String>();
    var listener = new Listener() {
      @Override public void notice(String notice) { notices.add(notice); }
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        attempts.incrementAndGet();
        raw.add(clip);
        loading.add(assets);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) { opened.add(clip.name); }
    };
    try (var engine = new ReplayEngine(listener, false, clock::get)) {
      engine.setAutomaticEnabled(true);
      var random = new java.util.Random(117);
      long end = KillCamRuntime.now(), death = end - ReplayClip.AFTER;
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
        var sample = ReplayFixture.sample(t, 243);
        sample.rich = true;
        var props = new java.util.ArrayList<ReplayArena.Prop>();
        for (int i = 0; i < ReplayArena.MAX_PROPS; i++) {
          int x = 3216 + i % 16, y = 3217 + i / 16;
          var key = new ReplayArena.PropKey(x, y, 1000 + i, 10);
          props.add(new ReplayArena.Prop(key, 1000 + i, x * 128 + random.nextInt(128),
              y * 128 + random.nextInt(128), random.nextInt(1024), random.nextInt(2048),
              random.nextInt(1024), random.nextInt(128)));
        }
        sample.arena = new ReplayArena.Snapshot(List.of(), List.of(), List.of(), props);
        assertTrue(engine.observe(death - ReplayFixture.DEATH + t, sample));
      }
      assertTrue(engine.confirm(end, death));
      var first = loading.poll(5, TimeUnit.SECONDS);
      assertNotNull(first);
      var original = raw.remove();
      assertTrue(assertThrows(IOException.class, () -> ReplayCodec.encode(original))
          .getMessage().contains("size limit"));
      assertTrue(engine.visibleDeaths().isEmpty());
      first.exhausted();
      assertEquals(ReplayEngine.LOW_MEMORY_NOTICE, notices.poll(3, TimeUnit.SECONDS));
      clock.set(4999);
      assertNull(loading.poll(100, TimeUnit.MILLISECONDS));
      clock.set(5000);
      var second = loading.poll(3, TimeUnit.SECONDS);
      assertNotNull(second);
      assertSame(original, raw.remove());
      ReplayFixture.loadPlayer(second);
      assertTrue(second.ready());
      assertEquals("HCW Demo", opened.poll(3, TimeUnit.SECONDS));
      assertEquals(2, attempts.get());
    }
  }

  @Test public void richPkPreservesSubjectWithNoBank() throws Exception {
    ReplayClip pk = detailed(ReplayFixture.pkClip(243));
    pk.bank = new LocalBankValue.Report(500, false);
    ReplayClip copy = ReplayCodec.decode(ReplayCodec.encodeForRelay(pk, true, 20480, true));
    assertEquals("Mega Hard", copy.pkVictim);
    assertNull(copy.bank);
    assertEquals(11, ReplayCodec.legacyCopy(copy, 20480)[0]);
  }

  private static class Listener implements PackedFrames.Listener {
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
      ReplayFixture.loadPlayer(assets);
      assets.ready();
    }
    public void open(int id, ReplayClip replay, boolean cached) {}
    public void frame(byte[] frame) {}
    public void end() {}
    public void death() {}
    public void notice(String message) {}
  }

  private static void waitFor(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
    while (!condition.getAsBoolean()) {
      assertTrue("Timed out", System.nanoTime() < deadline);
      Thread.sleep(10);
    }
  }

  private static void record(ReplayEngine engine) {
    long start = KillCamRuntime.now() - 14600;
    for (int i = 0; i <= 14600; i += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(i, 243);
      sample.rich = true;
      assertTrue(engine.observe(start + i, sample));
    }
    assertTrue(engine.confirm(start + 14600, start + ReplayFixture.DEATH));
  }

  @Test public void firstFrameIsRetriedBeforeSound() throws Exception {
    AtomicInteger frames = new AtomicInteger(), sounds = new AtomicInteger();
    AtomicLong clock = new AtomicLong();
    try (ReplayEngine engine = new ReplayEngine(new Listener() {
      public void frame(byte[] frame) {
        if (frames.incrementAndGet() == 1) throw new OutOfMemoryError("synthetic first frame");
      }
      public void death() { sounds.incrementAndGet(); }
    }, false, clock::get)) {
      engine.setAutomaticEnabled(true);
      record(engine);
      waitFor(engine::lowOnMemory);
      assertEquals(0, sounds.get());
      clock.set(5001);
      waitFor(() -> sounds.get() > 0);
      assertEquals(1, sounds.get());
      assertTrue(frames.get() >= 2);
    }
  }

  private static Component visibleText(Container parent, String text) {
    for (Component component : parent.getComponents()) {
      if (!component.isVisible()) continue;
      if (component instanceof JLabel && ((JLabel) component).getText().endsWith(text)) return component;
      if (component instanceof javax.swing.AbstractButton
          && text.equals(((javax.swing.AbstractButton) component).getText())) return component;
      if (component instanceof Container) {
        Component match = visibleText((Container) component, text);
        if (match != null) return match;
      }
    }
    return null;
  }

  @Test public void sidebarOffersShareOnlyForTheCurrentViewersPrivateDeath() throws Exception {
    checkPrivateReplayButtons(detailed(ReplayFixture.clip(243)));
  }

  @Test public void sidebarShowsBothNamesAndConfirmsPkSharingAndRetries() throws Exception {
    checkPrivateReplayButtons(detailed(ReplayFixture.pkClip(243)));
  }

  private void checkPrivateReplayButtons(ReplayClip clip) throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    AtomicInteger posts = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      if ("POST".equals(request.method())) posts.incrementAndGet();
      return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .code(204).header("HCW-Cursor", "0").message("OK").body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      engine.setClientRevision(243);
      var death = new RecentDeaths.Death(java.util.UUID.randomUUID(), clip, ReplayCodec.encode(clip),
          123456, Long.MAX_VALUE, true, true);
      var entry = favorites.save(death);
      var failed = favorites.updateOwnDelivery(entry, RecentDeaths.Delivery.FAILED);
      var sent = favorites.updateOwnDelivery(failed, RecentDeaths.Delivery.SENT);
      SwingUtilities.invokeAndWait(() -> {
        ReplayHistoryPanel panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, null, null,
            demo -> {}, () -> false, hidden -> {});
        try {
          engine.localPlayerName(entry.pk ? entry.displayName : "Other");
          panel.ownDeathSaved(entry);
          assertNull(visibleText(panel, "Share"));
          engine.localPlayerName(clip.name);
          panel.ownDeathSaved(entry);
          assertNotNull(visibleText(panel, "Uploads · Viewer only"));
          assertNotNull(visibleText(panel, "★"));
          assertNotNull(visibleText(panel, " · Local only"));
          assertNotNull(visibleText(panel, "Share"));
          assertNull(visibleText(panel, "Try again"));
          String warning = ReplayHistoryPanel.shareWarning(entry, false);
          for (String phrase : List.of(clip.name, "character name", "IP address", "7 days",
              "recorded player names", "names of other combat participants", "Viewer only"))
            assertTrue(warning.contains(phrase));
          assertTrue(ReplayHistoryPanel.shareWarning(entry, true).contains("names of other combat participants"));
          if (entry.pk) {
            assertNotNull(visibleText(panel, clip.pkVictim + " · PK"));
            assertTrue(warning.contains(clip.pkVictim));
            assertTrue(warning.contains("PK"));
            assertTrue(warning.contains("bank value is excluded"));
            assertTrue(ReplayHistoryPanel.shareWarning(entry, true).contains("bank value is excluded"));
          }
          panel.ownDeathSaved(failed);
          assertNotNull(visibleText(panel, " · Failed"));
          assertNotNull(visibleText(panel, "Try again"));
          assertNull(visibleText(panel, "Share"));
          panel.ownDeathSaved(sent);
          assertNull(visibleText(panel, "Try again"));
          assertNull(visibleText(panel, "Share"));
          assertNotNull(visibleText(panel, " · Shared"));
          assertEquals(0, posts.get());
        } finally {
          panel.close();
        }
      });
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
      folder.delete();
    }
  }

  @Test public void savedDeathDuringFailedFavoritesLoadStillAppearsWithoutReopening() throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var accesses = new AtomicInteger();
    var favorites = new FavoriteReplays(() -> {
      if (accesses.incrementAndGet() == 4) throw new java.io.IOException("Transient list failure");
      return root;
    });
    try (var engine = new ReplayEngine(new Listener())) {
      var clip = ReplayFixture.clip(243);
      var entry = new FavoriteReplays(() -> root).save(new RecentDeaths.Death(java.util.UUID.randomUUID(),
          clip, ReplayCodec.encode(clip), System.currentTimeMillis(), Long.MAX_VALUE, true, true));
      var played = new LinkedBlockingQueue<FavoriteReplays.Entry>();
      var ref = new java.util.concurrent.atomic.AtomicReference<ReplayHistoryPanel>();
      SwingUtilities.invokeAndWait(() -> {
        var panel = new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, System::currentTimeMillis),
            null, null, played::add, demo -> {}, () -> true, hidden -> {});
        ref.set(panel);
        panel.onActivate();
        panel.ownDeathSaved(entry);
        ((javax.swing.AbstractButton) visibleText(panel, "Local Deaths")).doClick(0);
      });
      try {
        clickReplayButton(ref.get(), entry.displayName, "Play");
        assertEquals(entry.id, java.util.Objects.requireNonNull(played.poll(2, TimeUnit.SECONDS)).id);
        assertEquals(5, accesses.get());
      } finally {
        SwingUtilities.invokeAndWait(ref.get()::close);
      }
    } finally { folder.delete(); }
  }

  @Test public void restartedSidebarCanPlayADownloadedReplayWithoutTheRelay() throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    var played = new LinkedBlockingQueue<RecentDeaths.Death>();
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    long now = System.currentTimeMillis();
    var id = new java.util.UUID(0, 42);
    new DownloadedReplays(() -> root, () -> now).save(new RecentDeaths.Death(id, clip, data,
        now - ReplayArchiveClient.RETENTION_MS + 60000, 0, true));
    try (var engine = new ReplayEngine(new Listener())) {
      assertNull(engine.archive());
      var panel = new java.util.concurrent.atomic.AtomicReference<ReplayHistoryPanel>();
      SwingUtilities.invokeAndWait(() -> {
        panel.set(new ReplayHistoryPanel(engine, favorites, new DownloadedReplays(() -> root, () -> now),
            null, played::add, entry -> {}, demo -> {}, () -> false, hidden -> {}));
        panel.get().onActivate();
      });
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        var clicked = new java.util.concurrent.atomic.AtomicBoolean();
        while (!clicked.get() && System.nanoTime() < deadline) {
          SwingUtilities.invokeAndWait(() -> {
            Component label = visibleText(panel.get(), "Downloaded");
            if (label == null) return;
            assertNotNull(visibleText(panel.get(), "Saved on this device"));
            var button = (JButton) visibleText(label.getParent().getParent(), "Play");
            assertNotNull(button);
            if (!button.isEnabled()) return;
            button.doClick(0);
            clicked.set(true);
          });
          if (!clicked.get()) Thread.sleep(25);
        }
        assertTrue("Downloaded replay was not shown in the sidebar", clicked.get());
        var result = played.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(id, result.id);
        assertArrayEquals(data, result.data);
        assertNull(engine.archive());
      } finally {
        SwingUtilities.invokeAndWait(panel.get()::close);
      }
    } finally {
      folder.delete();
    }
  }

  @Test public void historyFailureDoesNotLabelTheWholePluginOfflineAndRefreshRestoresTheList() throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var downloads = new DownloadedReplays(() -> root, System::currentTimeMillis);
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    ReplayClip clip = ReplayCodec.decode(data);
    clip.fromRelay = true;
    downloads.save(new RecentDeaths.Death(new java.util.UUID(0, 42), clip, data,
        System.currentTimeMillis() - 1000, 0, true));
    var attempts = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      boolean history = request.url().queryParameter("history") != null;
      int code = history ? (attempts.incrementAndGet() <= 2 ? 503 : 200) : 204;
      return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .code(code).message("Mock").header("HCW-Cursor", "1").header(ReplayArchiveClient.HEADER, "1")
          .body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    try (var engine = new ReplayEngine(new Listener())) {
      var favorites = new FavoriteReplays(() -> root);
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      var ref = new java.util.concurrent.atomic.AtomicReference<ReplayHistoryPanel>();
      SwingUtilities.invokeAndWait(() -> {
        ref.set(new ReplayHistoryPanel(engine, favorites, downloads,
            entry -> java.util.concurrent.CompletableFuture.completedFuture(true),
            death -> {}, entry -> {}, demo -> {}, () -> true, hidden -> {}));
        ref.get().onActivate();
      });
      try {
        var panel = ref.get();
        for (String expected : List.of("History unavailable · local copies", "No matching shared replays")) {
          long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
          var shown = new java.util.concurrent.atomic.AtomicBoolean();
          while (!shown.get() && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> {
              if (visibleText(panel, expected) == null) return;
              shown.set(true);
              if (attempts.get() == 2) {
                assertNotNull(visibleText(panel, "Downloaded"));
                ((JButton)visibleText(panel, "Refresh")).doClick(0);
              }
            });
            if (!shown.get()) TimeUnit.MILLISECONDS.sleep(20);
          }
          assertTrue(expected, shown.get());
        }
        assertEquals(3, attempts.get());
      } finally {
        SwingUtilities.invokeAndWait(ref.get()::close);
      }
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
      folder.delete();
    }
  }

  @Test public void starringAnArchiveReplayKeepsItPlayableAfterCacheExpiryAndRestart() throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var favorites = new FavoriteReplays(() -> root);
    long at = System.currentTimeMillis() - 1000;
    var now = new AtomicLong(at + 1000);
    var downloads = new DownloadedReplays(() -> root, now::get);
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243), true);
    var expected = ReplayCodec.decode(data);
    var id = new java.util.UUID(0, 42);
    var fetches = new AtomicInteger();
    var played = new LinkedBlockingQueue<RecentDeaths.Death>();
    var saved = new LinkedBlockingQueue<FavoriteReplays.Entry>();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      byte[] payload = new byte[0];
      if (request.url().queryParameter("history") != null) {
        payload = ("42\t" + at + "\t243\t0\t" + expected.deceased() + "\t0\t-1\n")
            .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
      } else if (request.url().queryParameter("replay") != null) {
        fetches.incrementAndGet();
        payload = data;
      }
      return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").header(ReplayArchiveClient.HEADER, "1")
          .body(ResponseBody.create(null, payload)).build();
    }).build();
    try (var engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, favorites);
      var panel = new java.util.concurrent.atomic.AtomicReference<ReplayHistoryPanel>();
      SwingUtilities.invokeAndWait(() -> {
        panel.set(new ReplayHistoryPanel(engine, favorites, downloads,
            entry -> java.util.concurrent.CompletableFuture.completedFuture(true),
            played::add, saved::add, demo -> {}, () -> true, hidden -> {}));
        panel.get().onActivate();
        var recentTab = (javax.swing.AbstractButton) visibleText(panel.get(), "Recent Deaths");
        assertTrue(recentTab.isSelected());
        ((javax.swing.AbstractButton) visibleText(panel.get(), "Local Deaths")).doClick(0);
        assertFalse(recentTab.isSelected());
        panel.get().onDeactivate();
        panel.get().onActivate();
        assertTrue(recentTab.isSelected());
      });
      try {
        clickReplayButton(panel.get(), expected.deceased(), "Play");
        assertArrayEquals(data, java.util.Objects.requireNonNull(played.poll(5, TimeUnit.SECONDS)).data);
        clickReplayButton(panel.get(), expected.deceased(), "\u2606");
        clickReplayButton(panel.get(), expected.deceased(), "Play", "\u2605");
        assertEquals(id, java.util.Objects.requireNonNull(saved.poll(5, TimeUnit.SECONDS)).id);
        assertEquals("Starring and playing a favorite must not fetch again", 1, fetches.get());
      } finally {
        SwingUtilities.invokeAndWait(panel.get()::close);
      }
    }
    try (var engine = new ReplayEngine(new Listener())) {
      now.addAndGet(DownloadedReplays.RETENTION_MS);
      var reopened = new FavoriteReplays(() -> root);
      assertTrue(downloads.load().isEmpty());
      var panel = new java.util.concurrent.atomic.AtomicReference<ReplayHistoryPanel>();
      SwingUtilities.invokeAndWait(() -> {
        panel.set(new ReplayHistoryPanel(engine, reopened, downloads, null, played::add,
            saved::add, demo -> {}, () -> true, hidden -> {}));
        panel.get().onActivate();
        ((javax.swing.AbstractButton) visibleText(panel.get(), "Local Deaths")).doClick(0);
      });
      try {
        assertNull(engine.archive());
        clickReplayButton(panel.get(), expected.deceased(), "Play");
        var entry = java.util.Objects.requireNonNull(saved.poll(5, TimeUnit.SECONDS));
        assertEquals(id, entry.id);
        assertEquals(expected.deceased(), reopened.open(entry).deceased());
        assertTrue(reopened.open(entry).fromRelay);
        assertEquals(1, fetches.get());
      } finally {
        SwingUtilities.invokeAndWait(panel.get()::close);
      }
    } finally {
      folder.delete();
    }
  }

  private static void clickReplayButton(ReplayHistoryPanel panel, String label, String button) throws Exception {
    clickReplayButton(panel, label, button, null);
  }

  private static void clickReplayButton(ReplayHistoryPanel panel, String label, String button,
      String requiredButton) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
    var clicked = new java.util.concurrent.atomic.AtomicBoolean();
    while (!clicked.get() && System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> {
        Component title = visibleText(panel, label);
        if (title == null) return;
        var row = title.getParent().getParent();
        if (requiredButton != null && visibleText(row, requiredButton) == null) return;
        var action = (JButton) visibleText(row, button);
        if (action == null || !action.isEnabled()) return;
        action.doClick(0);
        clicked.set(true);
      });
      if (!clicked.get()) Thread.sleep(25);
    }
    assertTrue("Could not click " + button + " for " + label, clicked.get());
  }

  @Test public void disconnectedRecentTabOffersBothModesAndLeavesLocalDemosAlone() throws Exception {
    var folder = new org.junit.rules.TemporaryFolder();
    folder.create();
    var root = net.runelite.client.util.Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var engine = new ReplayEngine(new Listener())) {
      AtomicInteger share = new AtomicInteger(), view = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        var panel = new ReplayHistoryPanel(engine, new FavoriteReplays(() -> root),
            new DownloadedReplays(() -> root, System::currentTimeMillis), null, null, null,
            demo -> {}, () -> false, hidden -> {});
        try {
          panel.offerModes(share::incrementAndGet, view::incrementAndGet);
          panel.onActivate();
          assertNotNull(visibleText(panel, "Sharing and viewing are off"));
          assertNotNull(visibleText(panel, "which sees your IP address."));
          assertNull(visibleText(panel, "Refresh"));
          assertNull(visibleText(panel, "Next page"));
          assertNull(visibleText(panel, "No recent downloads"));
          assertNull(engine.archive());
          JButton accept = (JButton)visibleText(panel, "Accept sharing");
          JButton viewer = (JButton)visibleText(panel, "Viewer only");
          assertEquals(new java.awt.Color(0xe8b863), accept.getBackground());
          assertEquals(new java.awt.Color(0xd2d2d2), viewer.getBackground());
          assertEquals(new java.awt.Color(0x202020), viewer.getForeground());
          accept.doClick(0);
          assertEquals(1,share.get());
          assertEquals(0,view.get());
          assertNull(engine.archive());
          ((javax.swing.AbstractButton)visibleText(panel, "Local Deaths")).doClick(0);
          assertNull(visibleText(panel, "Viewer only"));
          assertNotNull(visibleText(panel, "Demo CG"));
          ((javax.swing.AbstractButton)visibleText(panel, "Recent Deaths")).doClick(0);
          ((JButton)visibleText(panel, "Viewer only")).doClick(0);
          assertEquals(1,view.get());
          assertEquals(1,share.get());
        } finally { panel.close(); }
      });
    } finally { folder.delete(); }
  }

  @Test public void devPreviewNeverQueuesAReplayOrRevivesAnUpload() throws Exception {
    try (ReplayEngine engine = new ReplayEngine(new Listener())) {
      SwingUtilities.invokeAndWait(() -> {
        ReplayHistoryPanel panel = new ReplayHistoryPanel(engine, null,
            new DownloadedReplays(() -> { throw new java.io.IOException("No test storage"); },
                System::currentTimeMillis), null, null, null,
            demo -> {}, () -> false, hidden -> {});
        try {
          assertNotNull(visibleText(panel, "Uploads · Local only"));
          assertNull(visibleText(panel, "Try again"));
          DevHistory.addUploadPreview(panel, () -> {});
          for (RecentDeaths.Delivery state : RecentDeaths.Delivery.values())
            assertNotNull(visibleText(panel, " · " + state.label));
          ((JButton) visibleText(panel, "Try again")).doClick(0);
          assertNull(visibleText(panel, "Try again"));
          assertNull(visibleText(panel, " · Failed"));
          assertTrue(engine.visibleDeaths().isEmpty());
          assertNull(engine.archive());
        } finally {
          panel.close();
        }
      });
    }
  }

  @Test public void retriesTransientFailuresAndManualRetryUsesSameUploadId() throws Exception {
    var posts = new LinkedBlockingQueue<String>();
    AtomicInteger count = new AtomicInteger();
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      int status = 204;
      if (req.method().equals("POST")) {
        posts.add(req.header("HCW-Upload-Id"));
        status = count.incrementAndGet() <= 3 ? 502 : 204;
      }
      return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
          .header("HCW-Rich", "1").header("HCW-Max-Payload", "20480").header("HCW-Cursor", "1")
          .code(status).message("Mock").body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    try (ReplayEngine engine = new ReplayEngine(new Listener())) {
      engine.setRelayMode(client, HttpUrl.get("https://relay.example.test/events"), true, null);
      assertEquals("Sharing on", engine.uploadMode());
      record(engine);
      String id = posts.poll(4, TimeUnit.SECONDS);
      assertNotNull(id);
      assertEquals(id, posts.poll(7, TimeUnit.SECONDS));
      assertEquals(id, posts.poll(7, TimeUnit.SECONDS));
      RecentDeaths.Death entry = engine.visibleDeaths().get(0);
      waitFor(() -> engine.canRetry(entry));
      engine.retry(entry.id);
      assertEquals(id, posts.poll(3, TimeUnit.SECONDS));
      waitFor(() -> entry.delivery == RecentDeaths.Delivery.SENT);
      assertFalse(engine.canRetry(entry));
      assertEquals(4, count.get());
    }
  }
}
