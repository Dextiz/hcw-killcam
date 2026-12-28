package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.gameval.ItemID;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import net.runelite.client.util.Filepath;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplaySharingTest {
  @Test public void keepsLegacyReplaysAndUnavailableBankValuesReadable() throws IOException {
    ReplayClip clip = ReplayCodec.decode(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)));
    assertNull(clip.bank);
    assertEquals("null", LocalBankValue.label(clip.bank));
    LocalBankValue.Report estimate = LocalBankValue.estimate("HCW Demo",
        Map.of(ItemID.COINS, 200L, ItemID.PLATINUM, 900L, ItemID.ABYSSAL_WHIP, 2L),
        Map.of()).report;
    assertEquals(900_200, estimate.gp);
    assertTrue(estimate.partial);
    assertTrue(LocalBankValue.label(estimate).startsWith("~"));
  }

  @Test public void excludesTestDeathsAndUnusedAppearancesFromRelayPayloads() throws IOException {
    ReplayClip clip = ReplayFixture.clip(243);
    int playerLooks = clip.looks.size();
    int bystanderLook = clip.looks.size();
    clip.looks.add(clip.looks.get(0));
    clip.crowd.frames.add(new ReplayCrowd.Frame(0, new ReplayCrowd.Member[] {
        new ReplayCrowd.Member(1, -bystanderLook - 1, clip.frames.get(0).state.actor)
    }));
    ReplayClip shared = ReplayCodec.decode(ReplayCodec.encodeForRelay(clip));
    assertTrue(shared.crowd.empty());
    assertFalse(clip.crowd.empty());
    assertEquals(playerLooks, shared.looks.size());
    assertEquals(clip.frames.size(), shared.frames.size());
    for (int i = 0; i < clip.frames.size(); i++) {
      assertArrayEquals(clip.looks.get(clip.frames.get(i).look).slots,
          shared.looks.get(shared.frames.get(i).look).slots);
    }

    clip.test = true;
    assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(clip));
    clip.test = false;
    clip.normalWorld = true;
    assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(clip));
  }

  @Test public void sharesOneAnnouncedOpponentAndOnlyTheirProjectiles() throws IOException {
    ReplayRecorder recorder = new ReplayRecorder();
    long death = ReplayFixture.DEATH;
    for (int time = 0; time <= death + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      CacheRequest.Look gear = ReplayFixture.sample(0, 243).look;
      gear.slots[3] = 2048 + ItemID.ABYSSAL_WHIP;
      if (time <= death) {
        sample.crowd = new ReplayCrowd.Observation[] {
            new ReplayCrowd.Observation(12, -1, sample.look, sample.state.actor),
            new ReplayCrowd.Observation(25, -1, gear, sample.state.npc.actor, "PK Fighter", time),
            new ReplayCrowd.Observation(33, 260, null, sample.state.npc.actor)
        };
        if (time == death - 300)
          sample.crowdShot = new ReplayCrowd.Shot(0, 50, 0, 600, 3225, 3220, 3223, 3218, "PK Fighter");
        if (time == death - 200)
          sample.crowdShot = new ReplayCrowd.Shot(0, 51, 0, 600, 3224, 3220, 3223, 3218, "AnotherFoe");
      } else {
        sample.crowd = new ReplayCrowd.Observation[0];
      }
      recorder.sample(time, sample);
    }
    assertNull(recorder.finish(death + ReplayClip.AFTER));
    String message = "PK Fighter killed HCW Demo(1k) with a 53 damage hit in the Wilderness.";
    recorder.nameKiller(death + ReplayClip.AFTER + 100, DeathBroadcast.player(message), DeathBroadcast.killer(message));
    recorder.confirm(death + ReplayClip.AFTER + 500, death);
    ReplayClip local = recorder.finish(death + ReplayClip.AFTER + 500);
    assertNotNull(local);
    byte[] legacy = ReplayCodec.encodeForRelay(local);
    byte[] extended = ReplayCodec.encodeForRelay(local, true);
    ReplayClip received = ReplayCodec.decode(extended);
    assertTrue(ReplayCodec.validRelayPayload(received));
    assertFalse(ReplayCodec.validRelayPayload(local));
    assertTrue(ReplayCodec.decode(legacy).crowd.empty());
    assertTrue(received.combatants.isEmpty());
    assertNull(received.killer);
    ReplayCrowd.Member opponent = received.crowd.frames.get(0).members[0];
    assertEquals(2048 + ItemID.ABYSSAL_WHIP, received.looks.get(~opponent.model).slots[3]);
    assertEquals(90, opponent.actor.seq);
    assertEquals(1, received.crowd.shots.size());
    assertEquals(50, received.crowd.shots.get(0).effect);
    assertNull(received.crowd.shots.get(0).combatant);
    assertTrue(extended.length <= ReplayCodec.LIMIT);
    System.out.printf("PvP payload: %d bytes without opponent, %d bytes with opponent%n", legacy.length, extended.length);
  }

  @Test public void sharesAtMostTenFightersIncludingTheKiller() throws IOException {
    ReplayClip clip = ReplayFixture.multiPvpClip(243);
    byte[] legacy = ReplayCodec.encodeForRelay(clip);
    byte[] payload = ReplayCodec.encodeForRelay(clip, true);
    ReplayClip shared = ReplayCodec.decode(payload);
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertFalse(ReplayCodec.validRelayPayload(clip));
    assertTrue(ReplayCodec.decode(legacy).crowd.empty());
    assertTrue(payload.length <= ReplayCodec.LIMIT);
    assertTrue(shared.combatants.isEmpty());
    assertNull(shared.killer);
    var actors = new HashSet<Integer>();
    for (ReplayCrowd.Frame frame : shared.crowd.frames)
      for (ReplayCrowd.Member member : frame.members) actors.add(member.key);
    assertEquals(10, actors.size());
    assertEquals(10, shared.crowd.frames.get(0).members.length);
    ReplayCrowd.Member killer = shared.crowd.frames.get(0).members[0];
    assertEquals(2048 + ItemID.ABYSSAL_WHIP, shared.looks.get(~killer.model).slots[3]);
    assertEquals(10, shared.crowd.shots.size());
    assertEquals(59, shared.crowd.shots.get(9).effect);
    System.out.printf("Ten-fighter payload: %d bytes without opponents, %d bytes with opponents%n",
        legacy.length, payload.length);
  }

  @Test public void fitsDenseFightInTheNegotiatedRelayBudget() throws IOException {
    ReplayClip clip = ReplayFixture.densePvpClip(243);
    byte[] full = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT);
    byte[] compatible = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LEGACY_RELAY_LIMIT);
    assertTrue(full.length > ReplayCodec.LEGACY_RELAY_LIMIT);
    assertTrue(full.length <= ReplayCodec.LIMIT);
    assertTrue(compatible.length <= ReplayCodec.LEGACY_RELAY_LIMIT);
    assertEquals(10, ReplayCodec.decode(full).crowd.frames.get(0).members.length);
    assertTrue(ReplayCodec.decode(compatible).crowd.frames.get(0).members.length < 10);
  }

  @Test public void compactsAnOversizedMainTrackAndKeepsKeyEvents() throws IOException {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.frames.clear();
    clip.sceneChanges.clear();
    clip.bank = new LocalBankValue.Report(500, false);
    Random random = new Random(37);
    for (int i = 0; i <= 1000; i++) {
      int time = i == 714 ? ReplayClip.BEFORE : 14 * i;
      var state = ReplayFixture.sample(ReplayFixture.DEATH - 100, 243).state;
      for (var actor : new KillCamRuntime.ActorData[] {state.actor, state.npc.actor}) {
        actor.x = 3200 + random.nextInt(64);
        actor.y = 3200 + random.nextInt(64);
        actor.yaw = random.nextInt(2048);
        actor.seq = random.nextInt(32768);
        actor.frame = random.nextInt(65536);
      }
      state.camera = new int[] {random.nextInt(2048), random.nextInt(2048), 500 + random.nextInt(7000)};
      state.hit = i == 491 ? new int[] {5, 1} : null;
      state.shot = i == 493 ? new KillCamRuntime.ShotData() : null;
      if (state.shot != null) state.shot.duration = 600;
      if (time == ReplayClip.BEFORE) state.hp = 0;
      if (i == 751) clip.sceneChanges.add(new ReplayClip.Location(time, 0, state.actor.x, state.actor.y, null));
      clip.frames.add(new ReplayClip.Frame(time, 0, state));
    }
    assertThrows(IOException.class, () -> ReplayCodec.encode(clip));

    byte[] data = ReplayCodec.encodeForRelay(clip, false);
    assertTrue(data.length <= ReplayCodec.LIMIT);
    ReplayClip shared = ReplayCodec.decode(data);
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertEquals(ReplayClip.LENGTH, shared.duration);
    assertEquals(500, shared.bank.gp);
    assertEquals(0, shared.frames.get(0).time);
    assertEquals(ReplayClip.LENGTH, shared.frames.get(shared.frames.size() - 1).time);
    assertTrue(shared.frames.stream().anyMatch(frame -> frame.time == ReplayClip.BEFORE && frame.state.hp == 0));
    assertTrue(shared.frames.stream().anyMatch(frame -> frame.time == 491 * 14 && frame.state.hit != null));
    assertTrue(shared.frames.stream().anyMatch(frame -> frame.time == 493 * 14 && frame.state.shot != null));
    assertTrue(shared.frames.stream().anyMatch(frame -> frame.time == shared.sceneChanges.get(0).time));
    assertEquals(1001, clip.frames.size());
    assertTrue(shared.frames.size() < clip.frames.size());
    System.out.printf("Compacted dense death to %,d bytes with %,d of %,d samples%n",
        data.length, shared.frames.size(), clip.frames.size());
  }

  @Test public void retriesARejectedUploadWithASmallerReplay() throws Exception {
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    var uploads = new LinkedBlockingQueue<byte[]>();
    var firstSize = new AtomicInteger();
    var accepted = new LinkedBlockingQueue<byte[]>();
    OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .body(ResponseBody.create(null, new byte[0]));
      if ("POST".equals(request.method())) {
        Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        byte[] data = buffer.readByteArray();
        uploads.add(data);
        if (!firstSize.compareAndSet(0, data.length) && data.length <= firstSize.get() / 2) {
          accepted.add(data);
          return response.code(204).message("No Content").build();
        }
        return response.code(413).message("Content Too Large").build();
      }
      return response.code(204).message("No Content").header("HCW-Cursor", "0").build();
    }).build();
    try (ReplayEngine sender = engine(new LinkedBlockingQueue<>())) {
      sender.setRelayMode(http, endpoint, true, null);
      recordDeathEndingAt(sender, "HCW Demo", KillCamRuntime.now());

      byte[] initial = uploads.poll(3, TimeUnit.SECONDS);
      assertNotNull(initial);
      byte[] retry = accepted.poll(3, TimeUnit.SECONDS);
      assertNotNull("Relay should accept the smaller upload", retry);
      assertTrue(initial.length <= ReplayCodec.LIMIT);
      assertTrue(retry.length <= initial.length / 2);
      assertSame(retry, uploads.poll(3, TimeUnit.SECONDS));
      assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(retry)));
      assertNull(uploads.poll(250, TimeUnit.MILLISECONDS));
      System.out.printf("HTTP 413 retry: %,d bytes to %,d bytes%n", initial.length, retry.length);
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static final class DelayedRelay implements AutoCloseable {
    final CountDownLatch handshake = new CountDownLatch(1);
    final CountDownLatch subscribed = new CountDownLatch(2);
    CountDownLatch receipt = new CountDownLatch(0);
    final LinkedBlockingQueue<byte[]> posts = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<String> ids = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<String> totals = new LinkedBlockingQueue<>();
    final OkHttpClient http;
    boolean items, realView;

    DelayedRelay(boolean rich, int... results) {
      AtomicInteger count = new AtomicInteger();
      http = new OkHttpClient.Builder().addInterceptor(chain -> {
        var request = chain.request();
        var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .message("Simulated relay").body(ResponseBody.create(null, new byte[0]));
        if ("POST".equals(request.method())) {
          Buffer buffer = new Buffer();
          request.body().writeTo(buffer);
          ids.add(request.header("HCW-Upload-Id"));
          totals.add(String.valueOf(request.header("HCW-Total-Level")));
          posts.add(buffer.readByteArray());
          int index = count.getAndIncrement();
          try {
            if (!receipt.await(5, TimeUnit.SECONDS)) throw new IOException("No test receipt");
          } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
          }
          return response.code(index < results.length ? results[index] : 204).build();
        }
        try {
          if (!handshake.await(5, TimeUnit.SECONDS)) throw new IOException("No handshake");
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
          throw new IOException(stopped);
        }
        subscribed.countDown();
        if (rich) response.header("HCW-Rich", "1").header("HCW-Max-Payload", "20480");
        if (items && "1".equals(request.header("HCW-Items"))) response.header("HCW-Items", "1");
        if (realView) response.header(ReplayNames.HEADER, ReplayNames.WEEK)
            .header(ReplayDetails.HEADER, "7").header(ReplayPrecision.HEADER, "1")
            .header(ReplayPrecision.BARS_HEADER, "1").header(RealViewPacket.HEADER, "1")
            .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
        if (realView && !new ReplayRelay.Capabilities(response.code(204).build()).realView)
          throw new IOException("test handshake lacks Real View");
        return response.code(204).header("HCW-Cursor", "0").header("HCW-PK", "1").build();
      }).build();
    }

    void connect(ReplayEngine sender, boolean sharing) {
      sender.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), sharing, null);
    }

    @Override public void close() {
      handshake.countDown();
      receipt.countDown();
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static RecentDeaths.Death recordWhileNegotiating(ReplayEngine sender, boolean pk)
      throws InterruptedException {
    long end = KillCamRuntime.now(), start = end - ReplayClip.AFTER - ReplayFixture.DEATH;
    for (int t = pk ? 0 : ReplayFixture.DEATH - 1000; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      var sample = pk ? ReplayFixture.pkSample(t, 243, start + t) : ReplayFixture.sample(t, 243);
      sample.rich = true;
      assertTrue(sender.observe(start + t, sample, pk && t == ReplayFixture.DEATH ? "Mega Hard" : null));
    }
    if (!pk) assertTrue(sender.confirm(end, end - ReplayClip.AFTER));
    awaitCondition(() -> !sender.visibleDeaths().isEmpty() && sender.visibleDeaths().get(0).pk == pk
        && sender.visibleDeaths().get(0).delivery == RecentDeaths.Delivery.SENDING);
    return sender.visibleDeaths().get(0);
  }

  @Test public void delayedHandshakeResumesShortAndPkReplaysOnlyWhenCompatible() throws Exception {
    for (boolean rich : new boolean[] {true, false}) {
      try (var relay = new DelayedRelay(rich); ReplayEngine sender = engine(new LinkedBlockingQueue<>())) {
        relay.connect(sender, true);
        var death = recordWhileNegotiating(sender, false);
        var pk = recordWhileNegotiating(sender, true);
        assertTrue(relay.posts.isEmpty());
        relay.handshake.countDown();
        awaitCondition(() -> pk.delivery == RecentDeaths.Delivery.SENT
            && death.delivery == (rich ? RecentDeaths.Delivery.SENT : RecentDeaths.Delivery.FAILED));
        assertEquals(rich ? 2 : 1, relay.posts.size());
        assertFalse(sender.canRetry(death));
        for (byte[] bytes : relay.posts) {
          ReplayClip clip = ReplayCodec.decode(bytes);
          assertEquals(rich, clip.rich);
          assertTrue(ReplayCodec.validRelayPayload(clip));
          if (clip.pkVictim != null) {
            assertEquals("Mega Hard", clip.pkVictim);
            assertNull(clip.bank);
            assertFalse(clip.crowd.frames.isEmpty());
          } else assertTrue(clip.availableFrom > 0);
        }
      }
    }
  }

  @Test public void pendingNegotiationStopsOnLogoutAndViewerOnly() throws Exception {
    for (boolean logout : new boolean[] {true, false}) {
      try (var relay = new DelayedRelay(true); ReplayEngine sender = engine(new LinkedBlockingQueue<>())) {
        relay.connect(sender, true);
        var death = recordWhileNegotiating(sender, false);
        if (logout) sender.clear();
        else relay.connect(sender, false);
        relay.handshake.countDown();
        assertNull(relay.posts.poll(600, TimeUnit.MILLISECONDS));
        assertFalse(sender.canRetry(death));
        if (logout) assertTrue(sender.visibleDeaths().isEmpty());
        else assertEquals(RecentDeaths.Delivery.PRIVATE, death.delivery);
      }
    }
  }

  @Test public void handshakeDeadlineWinsEvenIfReplyArrivedBetweenWorkerTicks() throws Exception {
    ReplayClip clip = ReplayFixture.pkClip(243);
    clip.rich = clip.localMotion = true;
    var request = new okhttp3.Request.Builder().url("https://relay.example.test/events").build();
    var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(204).message("OK").header("HCW-Rich", "1").header("HCW-PK", "1").build();
    var known = new ReplayRelay.Capabilities(response);
    for (long elapsed : new long[]{29_999, 30_000, 30_001}) {
      ReplayUpload upload = ReplayUpload.prepare(clip, 3, 5, null);
      upload.begin(1000);
      assertEquals(ReplayUpload.Action.WAIT, upload.next(null, 30_900));
      assertEquals(elapsed < 30_000 ? ReplayUpload.Action.SEND : ReplayUpload.Action.FAILED,
          upload.next(known, 1000 + elapsed));
      if (elapsed >= 30_000) {
        upload.begin(32_000);
        assertEquals(ReplayUpload.Action.SEND, upload.next(known, 32_000));
      }
    }
  }

  @Test public void modeChangeRevokesRetryWithoutRewritingFailedStatus() throws Exception {
    AtomicLong clock = new AtomicLong();
    try (var relay = new DelayedRelay(true);
         ReplayEngine sender = new ReplayEngine(listener(new LinkedBlockingQueue<>()), false, clock::get)) {
      relay.connect(sender, true);
      var death = recordWhileNegotiating(sender, false);
      clock.set(30_001);
      awaitCondition(() -> sender.canRetry(death));
      relay.connect(sender, false);
      awaitCondition(() -> death.upload == null);
      relay.handshake.countDown();
      sender.retry(death.id);
      assertNull(relay.posts.poll(350, TimeUnit.MILLISECONDS));
      assertEquals(RecentDeaths.Delivery.FAILED, death.delivery);
      assertFalse(sender.canRetry(death));
    }
  }

  @Test public void uploadRetriesOnlyTransientFailuresAndStopsAfterTwo() throws Exception {
    ReplayUpload upload = ReplayUpload.prepare(ReplayFixture.clip(243), 1, 1, null);
    for (int status : new int[]{0, 408, 429, 500, 502, 599}) {
      upload.begin(0);
      assertEquals(ReplayUpload.Action.RETRY_LATER, upload.response(status));
      assertEquals(ReplayUpload.Action.RETRY_LATER, upload.response(status));
      assertEquals(ReplayUpload.Action.FAILED, upload.response(status));
    }
    upload.begin(0);
    assertEquals(ReplayUpload.Action.REJECTED, upload.response(403));
    assertEquals(ReplayUpload.Action.REJECTED, upload.response(200));
    assertEquals(ReplayUpload.Action.SENT, upload.response(204));
  }

  @Test public void reusingACrowdSampleCannotExtendTheSevenSecondCombatWindow() {
    long death = ReplayFixture.DEATH;
    long start = death - ReplayClip.BEFORE;
    for (long at : new long[]{start - 50, start - 1, start, start + 10}) {
      ReplayRecorder recorder = new ReplayRecorder();
      var first = ReplayFixture.pkSample(0, 243, at);
      recorder.sample(at, first);
      var reused = ReplayFixture.sample(0, 243);
      reused.crowd = first.crowd;
      recorder.sample(start + 20, reused);
      var announcement = ReplayFixture.sample(0, 243);
      assertEquals(at >= start, recorder.forkForPk(death, announcement, "Mega Hard") != null);
    }
  }

  @Test public void staleFighterCannotUnlockPlayerTracksForTheVictim() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      var sample = ReplayFixture.sample(t, 243);
      sample.rich = true;
      if (t == 600) sample.crowd = ReplayFixture.pkSample(t, 243, 550).crowd;
      recorder.sample(t, sample);
    }
    recorder.nameKiller(ReplayFixture.DEATH, "HCW Demo", "Mega Hard");
    recorder.confirm(ReplayFixture.DEATH, ReplayFixture.DEATH);
    ReplayClip local = recorder.finish(ReplayFixture.DEATH + ReplayClip.AFTER);
    assertFalse(local.crowd.empty());
    assertTrue(local.combatants.isEmpty());
    assertTrue(ReplayCodec.decode(ReplayCodec.encodeForRelay(local, true, 20480, true)).crowd.empty());
  }

  @Test public void handshakeTimeoutAllowsManualRetryButNoAutomaticLatePost() throws Exception {
    AtomicLong clock = new AtomicLong();
    try (var relay = new DelayedRelay(true);
         ReplayEngine sender = new ReplayEngine(listener(new LinkedBlockingQueue<>()), false, clock::get)) {
      relay.connect(sender, true);
      var death = recordWhileNegotiating(sender, false);
      clock.set(30_001);
      awaitCondition(() -> sender.canRetry(death));
      relay.handshake.countDown();
      assertNull(relay.posts.poll(500, TimeUnit.MILLISECONDS));
      sender.retry(death.id);
      awaitCondition(() -> death.delivery == RecentDeaths.Delivery.SENT);
      assertEquals(1, relay.posts.size());
    }
  }

  @Test public void unexpectedSuccessfulHttpPageIsNotAnUploadReceipt() throws Exception {
    try (var relay = new DelayedRelay(true, 200); ReplayEngine sender = engine(new LinkedBlockingQueue<>())) {
      relay.connect(sender, true);
      var death = recordWhileNegotiating(sender, false);
      relay.handshake.countDown();
      awaitCondition(() -> death.delivery == RecentDeaths.Delivery.FAILED);
      assertEquals(1, relay.posts.size());
    }
  }

  @Test public void reducesFilteredUploadAfterNetworkAndManualRetries() throws Exception {
    for (boolean manual : new boolean[] {false, true}) {
      int[] statuses = manual ? new int[] {502, 502, 502, 413, 204} : new int[] {502, 413, 204};
      try (var relay = new DelayedRelay(true, statuses); ReplayEngine sender = engine(new LinkedBlockingQueue<>())) {
        relay.connect(sender, true);
        var death = recordWhileNegotiating(sender, true);
        relay.handshake.countDown();
        byte[] first = relay.posts.poll(3, TimeUnit.SECONDS);
        assertNotNull(first);
        assertArrayEquals(first, relay.posts.poll(7, TimeUnit.SECONDS));
        if (manual) {
          assertArrayEquals(first, relay.posts.poll(7, TimeUnit.SECONDS));
          awaitCondition(() -> sender.canRetry(death));
          sender.retry(death.id);
          assertArrayEquals(first, relay.posts.poll(3, TimeUnit.SECONDS));
        }
        awaitCondition(() -> death.delivery == RecentDeaths.Delivery.SENT);
        byte[] reduced = relay.posts.remove();
        assertTrue(reduced.length <= first.length / 2);
        var clip = ReplayCodec.decode(reduced);
        assertTrue(clip.rich && ReplayCodec.validRelayPayload(clip));
        assertEquals("Mega Hard", clip.pkVictim);
        assertNull(clip.bank);
        assertEquals(statuses.length, relay.ids.size());
        assertEquals(1, new HashSet<>(relay.ids).size());
      }
    }
  }

  @Test public void negotiatesPayloadLimitWithTheRelay() throws Exception {
    var advertised = new AtomicReference<String>("20480");
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      assertEquals("20480", request.header(ReplayRelay.MAX_PAYLOAD));
      assertEquals("80000", request.header(ReplayCodec.BATTLE_HEADER));
      var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
          .code(204).message("No Content").header("HCW-Cursor", "0").body(ResponseBody.create(null, new byte[0]));
      String limit = advertised.get();
      if (limit != null) response.header(ReplayRelay.MAX_PAYLOAD, limit);
      return response.build();
    }).build();
    try (ReplayRelay relay = new ReplayRelay(http, endpoint)) {
      assertEquals(ReplayCodec.LEGACY_RELAY_LIMIT, relay.payloadLimit());
      waitForPayloadLimit(relay, ReplayCodec.STANDARD_LIMIT);
      advertised.set(null);
      waitForPayloadLimit(relay, ReplayCodec.LEGACY_RELAY_LIMIT);
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static void connectViewer(ReplayEngine viewer, DelayedRelay relay, FavoriteReplays store) {
    viewer.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), false, store);
    viewer.setClientRevision(243);
    viewer.localPlayerName("hcw_demo");
  }

  private static RecentDeaths.Death recordPrivateDeath(ReplayEngine viewer) throws Exception {
    var death = recordOwnDeath(viewer, null);
    assertEquals(RecentDeaths.Delivery.PRIVATE, death.delivery);
    return death;
  }

  private static RecentDeaths.Death recordOwnDeath(ReplayEngine viewer, LocalBankValue.Report bank) throws Exception {
    int before = viewer.visibleDeaths().size();
    long end = KillCamRuntime.now(), start = end - ReplayClip.AFTER - ReplayFixture.DEATH;
    for (int t = ReplayFixture.DEATH - 1000; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      var sample = ReplayFixture.sample(t, 243);
      sample.rich = true;
      if (sample.death) {
        sample.stats = new ReplayStats(1678, 99, null, null, 0, 0);
        sample.bank = bank;
        var pack = new ReplayItems.Stack[ReplayItems.CAPACITY];
        pack[24] = new ReplayItems.Stack(995, 12345);
        sample.items = new ReplayItems(pack, null);
      }
      assertTrue(viewer.observe(start + t, sample));
    }
    assertTrue(viewer.confirm(end, end - ReplayClip.AFTER));
    awaitCondition(() -> viewer.visibleDeaths().size() == before + 1);
    return viewer.visibleDeaths().get(0);
  }

  private static FavoriteReplays.Entry savedDeath(FavoriteReplays store, RecentDeaths.Death death)
      throws Exception {
    var saved = new AtomicReference<FavoriteReplays.Entry>();
    awaitCondition(() -> {
      try {
        for (var entry : store.load()) if (entry.id.equals(death.id)) saved.set(entry);
      } catch (IOException e) {
        throw new AssertionError(e);
      }
      return saved.get() != null;
    });
    return saved.get();
  }

  @Test public void localModeSavesWithoutARelayAndNeverUploadsOldDeathsOnOptIn() throws Exception {
    TemporaryFolder folder = new TemporaryFolder();
    folder.create();
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    try (var relay = new DelayedRelay(true); var engine = engine(new LinkedBlockingQueue<>())) {
      engine.setRelayMode(relay.http, null, false, store);
      var saved = savedDeath(store, recordPrivateDeath(engine));
      assertEquals("Local only", engine.uploadMode());
      assertNull(engine.offerShare(saved));
      engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), true, store);
      engine.setClientRevision(243);
      engine.localPlayerName("HCW Demo");
      assertTrue(engine.canShare(saved));
      assertTrue(relay.posts.isEmpty());
      var next = recordOwnDeath(engine, new LocalBankValue.Report(500, false));
      assertEquals(RecentDeaths.Delivery.SENDING, next.delivery);
      var pending = savedDeath(store, next);
      assertFalse(engine.canShare(pending));
      relay.handshake.countDown();
      assertNotNull(relay.posts.poll(3, TimeUnit.SECONDS));
      assertEquals(next.id.toString(), relay.ids.remove());
      awaitCondition(() -> next.delivery == RecentDeaths.Delivery.SENT);
      awaitCondition(() -> {
        try {
          return store.load().stream().anyMatch(e -> e.id.equals(next.id) && e.delivery == RecentDeaths.Delivery.SENT);
        } catch (IOException e) {
          throw new AssertionError(e);
        }
      });
      assertEquals(2, store.load().size());
      assertTrue(store.openForSharing(saved).isOwnDeath());
      assertTrue(relay.posts.isEmpty());
    } finally {
      folder.delete();
    }
  }

  @Test public void automaticFailureSurvivesRestartAndRetryRespectsCurrentMode() throws Exception {
    for (boolean sharing : new boolean[] {true, false}) {
      TemporaryFolder folder = new TemporaryFolder();
      folder.create();
      Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
      var store = new FavoriteReplays(() -> root);
      try (var relay = new DelayedRelay(true, 400, 204)) {
        var endpoint = HttpUrl.get("https://relay.example.test/events");
        relay.handshake.countDown();
        try (var engine = engine(new LinkedBlockingQueue<>())) {
          engine.setRelayMode(relay.http, endpoint, true, store);
          engine.setClientRevision(243);
          engine.localPlayerName("HCW Demo");
          var death = recordOwnDeath(engine, new LocalBankValue.Report(500, false));
          var sent = relay.posts.poll(3, TimeUnit.SECONDS);
          assertNotNull(sent);
          assertEquals(500, ReplayCodec.decode(sent).bank.gp);
          awaitCondition(() -> death.delivery == RecentDeaths.Delivery.FAILED);
          assertTrue(engine.canShare(savedDeath(store, death)));
        }
        var reopened = new FavoriteReplays(() -> root);
        var saved = reopened.load().get(0);
        assertEquals(RecentDeaths.Delivery.FAILED, saved.delivery);
        assertEquals(500, reopened.open(saved).bank.gp);
        try (var engine = engine(new LinkedBlockingQueue<>())) {
          engine.setRelayMode(relay.http, endpoint, sharing, reopened);
          engine.setClientRevision(243);
          engine.localPlayerName("HCW Demo");
          assertTrue(engine.visibleDeaths().isEmpty());
          engine.offerShare(saved).answer(false);
          assertTrue(relay.posts.isEmpty());
          var offer = engine.offerShare(saved);
          assertEquals(sharing, offer.sharingEnabled);
          offer.answer(true);
          byte[] bytes = relay.posts.poll(3, TimeUnit.SECONDS);
          assertNotNull(bytes);
          var retry = ReplayCodec.decode(bytes);
          assertEquals(sharing, retry.bank != null);
          assertEquals(relay.ids.remove(), relay.ids.remove());
          awaitCondition(() -> !engine.sharing(saved.id));
          var sent = reopened.load().get(0);
          assertEquals(RecentDeaths.Delivery.SENT, sent.delivery);
          assertEquals(500, reopened.open(sent).bank.gp);
          assertFalse(engine.canShare(sent));
          assertTrue(relay.posts.isEmpty());
        }
      } finally {
        folder.delete();
      }
    }
  }

  private static void recordViewerPk(ReplayEngine viewer, boolean duplicate) {
    var announcement = DeathBroadcast.parse("HCW Demo killed Test Hero(1812) with a 4 damage hit in the Wilderness.");
    assertTrue(announcement.killedBy("hcw_demo"));
    long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
    for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      var sample = ReplayFixture.pkSample(t, 243, start + t);
      sample.rich = true;
      sample.pkVictimTotalLevel = announcement.totalLevel;
      if (t == ReplayFixture.DEATH - 600)
        sample.crowdShot = new ReplayCrowd.Shot(0, 55, 0, 500, 3225, 3220, 3222, 3218, "Test Hero");
      if (t == ReplayFixture.DEATH - 500)
        sample.crowdShot = new ReplayCrowd.Shot(0, 56, 0, 500, 3225, 3220, 3222, 3218, "Bystander");
      if (sample.crowd != null) {
        var opponent = sample.crowd[0];
        sample.crowd[0] = new ReplayCrowd.Observation(opponent.key, -1, opponent.look, opponent.actor,
            "Test Hero", start + t);
      }
      assertTrue(viewer.observe(start + t, sample, t == ReplayFixture.DEATH ? announcement.player : null));
      if (duplicate && t == ReplayFixture.DEATH) assertTrue(viewer.observe(start + t, sample, "test_hero"));
    }
  }

  @Test public void viewerKeepsOwnPkAcrossRestartWithoutSharingIt() throws Exception {
    var folder = new TemporaryFolder();
    folder.create();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var relay = new DelayedRelay(true)) {
      relay.handshake.countDown();
      var store = new FavoriteReplays(() -> root);
      try (var viewer = engine(new LinkedBlockingQueue<>())) {
        connectViewer(viewer, relay, store);
        recordViewerPk(viewer, true);
        awaitCondition(() -> !viewer.visibleDeaths().isEmpty());
        var pk = viewer.visibleDeaths().get(0);
        assertTrue(pk.pk);
        assertEquals(RecentDeaths.Delivery.PRIVATE, pk.delivery);
        var entry = savedDeath(store, pk);
        viewer.clear();
        viewer.localPlayerName("HCW Demo");
        awaitCondition(() -> viewer.canShare(entry));
      }
      var reopened = new FavoriteReplays(() -> root);
      assertEquals(1, reopened.load().size());
      var entry = reopened.load().get(0);
      assertTrue(entry.pk);
      assertEquals("Test Hero", entry.displayName);
      var clip = reopened.open(entry);
      assertEquals("HCW Demo", clip.name);
      assertEquals("Test Hero", clip.pkVictim);
      assertNull(clip.bank);
      assertTrue(relay.posts.isEmpty());
    } finally {
      folder.delete();
    }
  }

  @Test public void oldRelayReceivesTheSameGearAndShotsRegardlessOfHandshakeTiming() throws Exception {
    var clip = ReplayFixture.pkClip(243);
    clip.rich = clip.localMotion = true;
    clip.crowd.shots.add(new ReplayCrowd.Shot(9600, 55, 0, 500, 3225, 3220, 3222, 3218, clip.pkVictim));
    byte[] original = ReplayCodec.encodePrivate(clip);
    var current = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.STANDARD_LIMIT, true);
    var trimmed = ReplayCodec.previousTrack(current);
    var view = ReplayCodec.decode(trimmed);
    assertEquals(2, view.looks.size());
    assertEquals(2048 + 4587, view.looks.get(view.frames.get(0).look).slots[3]);
    var victim = view.crowd.frames.get(0).members[0];
    assertEquals(2048 + ItemID.ABYSSAL_WHIP, view.looks.get(~victim.model).slots[3]);
    assertEquals(1, view.crowd.shots.size());
    assertEquals(55, view.crowd.shots.get(0).effect);
    assertArrayEquals(ReplayCodec.encodeForRelay(ReplayCodec.previousWindow(clip), true,
        ReplayCodec.STANDARD_LIMIT, true), trimmed);
    assertArrayEquals(original, ReplayCodec.encodePrivate(clip));
  }

  @Test public void changingPlayerRevokesBothModalAndNegotiatingShareInEitherMode() throws Exception {
    for (boolean sending : new boolean[]{false, true}) {
      var folder = new TemporaryFolder();
      folder.create();
      var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
      var store = new FavoriteReplays(() -> root);
      try (var relay = new DelayedRelay(true); var viewer = new ReplayPairPlaybackTest.Viewer()) {
        var engine = viewer.engine;
        var clip = ReplayPrecisionTest.measured(3);
        var death = new RecentDeaths.Death(java.util.UUID.randomUUID(), clip, ReplayCodec.encodePrivate(clip),
            System.currentTimeMillis(), 0, true, true);
        var saved = store.save(death);
        engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), sending, store);
        engine.setClientRevision(243);
        engine.localPlayerName(clip.name);
        var oldDialog = engine.offerShare(saved);
        engine.offerShare(saved).answer(true);
        engine.playHistoryDeath(ReplayPairTest.entry(ReplayPairTest.recording(true), 3000), 243);
        assertNotNull(viewer.requests.poll(5, TimeUnit.SECONDS));
        assertTrue(engine.sharing(saved.id));
        engine.localPlayerName("Observer");
        assertFalse(engine.sharing(saved.id));
        assertNull(engine.offerShare(saved));
        engine.localPlayerName(clip.name);
        oldDialog.answer(true);
        assertFalse(engine.sharing(saved.id));
        relay.handshake.countDown();
        assertNull(relay.posts.poll(ReplayUpload.POLL_MS * 3, TimeUnit.MILLISECONDS));
        engine.offerShare(saved).answer(true);
        assertNotNull(relay.posts.poll(5, TimeUnit.SECONDS));
        awaitCondition(() -> !engine.sharing(saved.id));
        assertTrue(relay.posts.isEmpty());
        assertEquals(RecentDeaths.Delivery.SENT, store.load().get(0).delivery);
      } finally {
        folder.delete();
      }
    }
  }

  @Test public void mapLoadPreservesConfirmedDeliveryButCannotAuthorizeAnotherPost() throws Exception {
    for (boolean sending : new boolean[]{true, false}) {
      var folder = new TemporaryFolder();
      folder.create();
      var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
      var store = new FavoriteReplays(() -> root);
      try (var relay = new DelayedRelay(true); var engine = engine(new LinkedBlockingQueue<>())) {
        relay.receipt = new CountDownLatch(1);
        relay.handshake.countDown();
        var clip = ReplayPrecisionTest.measured(3);
        var saved = store.save(new RecentDeaths.Death(java.util.UUID.randomUUID(), clip,
            ReplayCodec.encodePrivate(clip), System.currentTimeMillis(), 0, true, true));
        engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), sending, store);
        engine.setClientRevision(243);
        engine.localPlayerName(clip.name);
        engine.offerShare(saved).answer(true);
        assertNotNull(relay.posts.poll(5, TimeUnit.SECONDS));
        engine.setClientRevision(0);
        engine.setClientRevision(243);
        engine.localPlayerName(clip.name);
        assertNull("Receipt still pending", engine.offerShare(saved));
        relay.receipt.countDown();
        awaitCondition(() -> {
          try { return store.load().get(0).delivery == RecentDeaths.Delivery.SENT; }
          catch (IOException e) { throw new AssertionError(e); }
        });
        assertNull(engine.offerShare(store.load().get(0)));
        assertTrue(relay.posts.isEmpty());
      } finally {
        folder.delete();
      }
    }
  }

  @Test public void ownerChangeWithdrawsQueuedShareAndKeepsTheAutomaticUpload() throws Exception {
    var folder = new TemporaryFolder();
    folder.create();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var opened = new LinkedBlockingQueue<ReplayClip>();
    try (var relay = new DelayedRelay(true); var engine = engine(opened)) {
      relay.receipt = new CountDownLatch(1);
      relay.handshake.countDown();
      var clip = ReplayPrecisionTest.measured(3);
      var saved = store.save(new RecentDeaths.Death(java.util.UUID.randomUUID(), clip,
          ReplayCodec.encodePrivate(clip), System.currentTimeMillis(), 0, true, true));
      engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), true, store);
      engine.setClientRevision(243);
      engine.localPlayerName(clip.name);
      var auto = recordOwnDeath(engine, null);
      assertNotNull(relay.posts.poll(5, TimeUnit.SECONDS));
      engine.offerShare(saved).answer(true);
      engine.playHistoryDeath(ReplayPairTest.entry(ReplayPairTest.recording(true), 3000), 243);
      assertNotNull(opened.poll(5, TimeUnit.SECONDS));
      assertTrue(engine.sharing(saved.id));
      engine.localPlayerName("Observer");
      engine.localPlayerName(clip.name);
      assertNotNull(engine.offerShare(saved));
      relay.receipt.countDown();
      awaitCondition(() -> auto.delivery == RecentDeaths.Delivery.SENT);
      assertNull(relay.posts.poll(300, TimeUnit.MILLISECONDS));
      assertEquals(RecentDeaths.Delivery.PRIVATE, store.load().stream()
          .filter(e -> saved.id.equals(e.id)).findFirst().orElseThrow().delivery);
    } finally {
      folder.delete();
    }
  }

  @Test public void losingPlayerIdentityCancelsDelayedRetryEvenIfTheSamePlayerReturns() throws Exception {
    var folder = new TemporaryFolder();
    folder.create();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    try (var relay = new DelayedRelay(true, 503, 204); var viewer = engine(new LinkedBlockingQueue<>())) {
      connectViewer(viewer, relay, store);
      relay.handshake.countDown();
      var saved = savedDeath(store, recordPrivateDeath(viewer));
      viewer.offerShare(saved).answer(true);
      assertNotNull(relay.posts.poll(5, TimeUnit.SECONDS));
      assertTrue(viewer.sharing(saved.id));
      viewer.setClientRevision(0);
      assertFalse(viewer.sharing(saved.id));
      assertNull(viewer.offerShare(saved));
      viewer.setClientRevision(243);
      viewer.localPlayerName("HCW Demo");
      assertNull(relay.posts.poll(ReplayUpload.RETRY_MS + 500, TimeUnit.MILLISECONDS));
      assertNotNull(viewer.offerShare(saved));
      assertEquals(RecentDeaths.Delivery.PRIVATE, store.load().get(0).delivery);
    } finally {
      folder.delete();
    }
  }

  @Test public void viewerSharesOwnPkOnlyAfterConfirmationAndRetriesAfterRestart() throws Exception {
    var folder = new TemporaryFolder();
    folder.create();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var relay = new DelayedRelay(true, 400, 204)) {
      relay.handshake.countDown();
      var store = new FavoriteReplays(() -> root);
      byte[] first;
      try (var viewer = engine(new LinkedBlockingQueue<>())) {
        connectViewer(viewer, relay, store);
        recordViewerPk(viewer, false);
        awaitCondition(() -> !viewer.visibleDeaths().isEmpty());
        var pk = viewer.visibleDeaths().get(0);
        var entry = savedDeath(store, pk);
        viewer.localPlayerName("Test Hero");
        assertNull(viewer.offerShare(entry));
        viewer.localPlayerName("HCW Demo");
        viewer.offerShare(entry).answer(false);
        assertTrue(relay.posts.isEmpty());
        viewer.offerShare(entry).answer(true);
        first = relay.posts.poll(3, TimeUnit.SECONDS);
        assertNotNull(first);
        awaitCondition(() -> !viewer.sharing(entry.id));
        assertEquals(RecentDeaths.Delivery.FAILED, pk.delivery);
        assertFalse(viewer.canRetry(pk));
      }
      var reopened = new FavoriteReplays(() -> root);
      try (var viewer = engine(new LinkedBlockingQueue<>())) {
        connectViewer(viewer, relay, reopened);
        var failed = reopened.load().get(0);
        assertTrue(failed.pk);
        assertEquals(RecentDeaths.Delivery.FAILED, failed.delivery);
        viewer.offerShare(failed).answer(false);
        assertTrue(relay.posts.isEmpty());
        viewer.offerShare(failed).answer(true);
        assertArrayEquals(first, relay.posts.poll(3, TimeUnit.SECONDS));
        awaitCondition(() -> !viewer.sharing(failed.id));
        assertEquals(relay.ids.remove(), relay.ids.remove());
        assertEquals("1812", relay.totals.remove());
        assertEquals("1812", relay.totals.remove());
        var sent = reopened.load().get(0);
        assertTrue(sent.pk);
        assertEquals(RecentDeaths.Delivery.SENT, sent.delivery);
        assertNull(viewer.offerShare(sent));
        assertEquals("Viewer only", viewer.uploadMode());
        assertTrue(relay.posts.isEmpty());
        assertEquals(2, reopened.open(sent).crowd.shots.size());
        var shared = ReplayCodec.decode(first);
        assertTrue(ReplayCodec.validRelayPayload(shared));
        assertEquals("HCW Demo", shared.name);
        assertEquals("Test Hero", shared.pkVictim);
        assertNull(shared.bank);
        assertFalse("PK victim missing", shared.crowd.frames.isEmpty());
        var victim = shared.crowd.frames.get(0).members[0];
        assertEquals(2048 + ItemID.ABYSSAL_WHIP, shared.looks.get(~victim.model).slots[3]);
        assertEquals(1, shared.crowd.shots.size());
        assertEquals(55, shared.crowd.shots.get(0).effect);
      }
    } finally {
      folder.delete();
    }
  }

  @Test public void automaticSharingNegotiatesTheItemSnapshotWithoutLosingTheDeath() throws Exception {
    for (boolean supported : new boolean[]{true, false}) {
      try (var relay = new DelayedRelay(true); var sender = engine(new LinkedBlockingQueue<>())) {
        relay.items = supported;
        relay.connect(sender, true);
        sender.setClientRevision(243);
        var death = recordOwnDeath(sender, null);
        assertEquals(12345, ReplayCodec.decode(death.data).items.inventory[24].quantity);
        relay.handshake.countDown();
        byte[] upload = relay.posts.poll(3, TimeUnit.SECONDS);
        assertNotNull(upload);
        var shared = ReplayCodec.decode(upload);
        assertTrue(ReplayCodec.validRelayPayload(shared));
        if (supported) assertEquals(12345, shared.items.inventory[24].quantity);
        else assertNull(shared.items);
      }
    }
  }

  @Test public void manualUploadUsesTheCurrentModeEvenWhenAnOlderFileHasRealViewAndBank() throws Exception {
    for (boolean sharing : new boolean[]{true, false}) {
      var folder = new TemporaryFolder();
      folder.create();
      Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
      try (var relay = new DelayedRelay(true); var engine = engine(new LinkedBlockingQueue<>())) {
        relay.items = relay.realView = true;
        var store = new FavoriteReplays(() -> root);
        var original = ReplayPrecisionTest.measured(3);
        original.bank = new LocalBankValue.Report(300000, false);
        byte[] base = ReplayCodec.encodePrivate(original);
        var local = new RecentDeaths.Death(java.util.UUID.randomUUID(), original, base,
            System.currentTimeMillis(), 0, true, true);
        local.localPov = RealViewPacketTest.view().encode(base);
        var saved = store.save(local);
        assertTrue(saved.shareable());
        assertNotNull(store.open(saved).pov);
        assertNotNull(store.open(saved).bank);
        assertEquals(sharing,store.openForSharing(saved,sharing).pov!=null);
        engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), !sharing, store);
        engine.setClientRevision(243);
        engine.localPlayerName(original.name);
        var expired = engine.offerShare(saved);
        assertNotNull(expired);
        engine.setRelayMode(relay.http, HttpUrl.get("https://relay.example.test/events"), sharing, store);
        engine.localPlayerName(original.name);
        expired.answer(true);
        assertTrue(relay.posts.isEmpty());
        var current = engine.offerShare(saved);
        assertNotNull(current);
        assertEquals(sharing, current.sharingEnabled);
        String notice = ReplayHistoryPanel.shareWarning(saved, sharing);
        assertTrue(notice.contains("59 × 59") && notice.contains("all four planes"));
        assertTrue(notice.contains(sharing ? "Real View may include" : "Only the 3D replay"));
        assertEquals(sharing,notice.contains("Split Screen"));
        current.answer(true);
        relay.handshake.countDown();
        byte[] bytes = relay.posts.poll(4, TimeUnit.SECONDS);
        assertNotNull(bytes);
        var sent = RealViewPacket.forUpload(bytes, true);
        assertEquals("mode "+sharing+" bytes="+bytes.length+" base="+sent.base.length
            +" version="+(bytes[0]&255)+" details="+ReplayDetails.week(sent.base),sharing, sent.companion != null);
        assertEquals(sharing, ReplayCodec.decode(sent.base).bank != null);
        assertEquals(sharing, RealViewPacket.received(bytes).companion != null);
        if (sharing) {
          assertTrue(ReplayDetails.week(sent.base));
          assertThrows(IOException.class, () -> RealViewPacket.forUpload(bytes, false));
          assertEquals(0, PovTrack.playable(sent.companion, sent.base).total(PovTrack.DOTS));
        }
        assertNotNull(store.open(saved).pov);
        assertNotNull(store.open(saved).bank);
        assertTrue(relay.posts.isEmpty());
      } finally {
        folder.delete();
      }
    }
  }

  @Test public void viewerAutomaticallySavesAndCanShareOneDeathAfterRestart() throws Exception {
    TemporaryFolder folder = new TemporaryFolder();
    folder.create();
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    try (var relay = new DelayedRelay(true)) {
      relay.items = true;
      FavoriteReplays store = new FavoriteReplays(() -> root);
      try (var viewer = engine(new LinkedBlockingQueue<>())) {
        connectViewer(viewer, relay, store);
        var death = recordPrivateDeath(viewer);
        var saved = savedDeath(store, death);
        assertTrue(saved.shareable());
        assertTrue(viewer.canShare(saved));
        assertNull(store.open(saved).bank);
        var canceled = viewer.offerShare(saved);
        canceled.answer(false);
        canceled.answer(true);
        assertNull(death.upload);
        assertFalse(viewer.canRetry(death));
        var loggedOut = viewer.offerShare(saved);
        viewer.clear();
        loggedOut.answer(true);
        assertTrue(viewer.visibleDeaths().isEmpty());
      }
      assertTrue(relay.posts.isEmpty());
      var reopened = new FavoriteReplays(() -> root);
      var entry = reopened.load().get(0);
      try (var viewer = engine(new LinkedBlockingQueue<>())) {
        connectViewer(viewer, relay, reopened);
        viewer.localPlayerName("Someone else");
        assertNull(viewer.offerShare(entry));
        viewer.localPlayerName("HCW Demo");
        var oldDialog = viewer.offerShare(entry);
        connectViewer(viewer, relay, reopened);
        oldDialog.answer(true);
        assertTrue(relay.posts.isEmpty());
        var confirmed = viewer.offerShare(entry);
        var duplicate = viewer.offerShare(entry);
        confirmed.answer(true);
        confirmed.answer(true);
        duplicate.answer(true);
        assertNull(viewer.offerShare(entry));
        awaitCondition(() -> viewer.sharing(entry.id));
        relay.handshake.countDown();
        byte[] bytes = relay.posts.poll(3, TimeUnit.SECONDS);
        assertNotNull(bytes);
        var shared = ReplayCodec.decode(bytes);
        assertEquals("HCW Demo", shared.name);
        assertEquals(12345, shared.items.inventory[24].quantity);
        assertTrue(ReplayCodec.validRelayPayload(shared));
        assertTrue(shared.publicTrack);
        assertNull(shared.bank);
        assertEquals("1678", relay.totals.poll());
        awaitCondition(() -> !viewer.sharing(entry.id));
        assertEquals("Viewer only", viewer.uploadMode());
        var sent = reopened.load().get(0);
        assertEquals(RecentDeaths.Delivery.SENT, sent.delivery);
        assertNull(viewer.offerShare(sent));
        assertThrows(IOException.class, () -> reopened.openForSharing(entry));
        assertFalse(reopened.open(sent).publicTrack);
        reopened.remove(sent);
        assertTrue(store.load().isEmpty());
        savedDeath(reopened, recordPrivateDeath(viewer));
        assertTrue(relay.posts.isEmpty());
      }
    } finally {
      folder.delete();
    }
  }

  @Test public void incompatibleRelayLeavesPrivateDeathAvailableForRetryWithoutPosting() throws Exception {
    TemporaryFolder folder = new TemporaryFolder();
    folder.create();
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    try (var relay = new DelayedRelay(false); var viewer = engine(new LinkedBlockingQueue<>())) {
      connectViewer(viewer, relay, store);
      relay.handshake.countDown();
      assertTrue(relay.subscribed.await(3, TimeUnit.SECONDS));
      var death = recordPrivateDeath(viewer);
      var entry = savedDeath(store, death);
      assertTrue(store.open(entry).availableFrom > 0);
      viewer.offerShare(entry).answer(true);
      awaitCondition(() -> !viewer.sharing(entry.id));
      assertTrue(relay.posts.isEmpty());
      var failed = store.load().get(0);
      assertEquals(RecentDeaths.Delivery.FAILED, failed.delivery);
      assertTrue(viewer.canShare(failed));
      assertEquals(entry.displayName, store.open(failed).name);
    } finally {
      folder.delete();
    }
  }

  @Test public void viewerMustConfirmAgainAfterRefusalAndLogoutCancelsPendingShare() throws Exception {
    TemporaryFolder folder = new TemporaryFolder();
    folder.create();
    Filepath root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    try (var relay = new DelayedRelay(true, 400, 204); var viewer = engine(new LinkedBlockingQueue<>())) {
      connectViewer(viewer, relay, store);
      var death = recordPrivateDeath(viewer);
      var entry = savedDeath(store, death);
      viewer.offerShare(entry).answer(true);
      awaitCondition(() -> viewer.sharing(entry.id));
      viewer.clear();
      relay.handshake.countDown();
      assertFalse(viewer.sharing(entry.id));
      assertTrue(relay.posts.isEmpty());
      assertTrue(store.load().get(0).shareable());
      connectViewer(viewer, relay, store);
      awaitCondition(() -> viewer.canShare(entry));
      viewer.offerShare(entry).answer(true);
      assertNotNull(relay.posts.poll(3, TimeUnit.SECONDS));
      awaitCondition(() -> !viewer.sharing(entry.id));
      var failed = store.load().get(0);
      assertEquals(RecentDeaths.Delivery.FAILED, failed.delivery);
      assertFalse(viewer.canRetry(death));
      viewer.retry(death.id);
      viewer.offerShare(failed).answer(false);
      assertTrue(relay.posts.isEmpty());
      viewer.offerShare(failed).answer(true);
      assertNotNull(relay.posts.poll(3, TimeUnit.SECONDS));
      awaitCondition(() -> !viewer.sharing(entry.id));
      assertEquals(RecentDeaths.Delivery.SENT, store.load().get(0).delivery);
      assertEquals(relay.ids.remove(), relay.ids.remove());
      assertTrue(relay.posts.isEmpty());
    } finally {
      folder.delete();
    }
  }

  private static void waitForPayloadLimit(ReplayRelay relay, int limit) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (relay.payloadLimit() != limit && System.nanoTime() < deadline) {
      relay.poll(KillCamRuntime.now());
      Thread.sleep(10);
    }
    assertEquals(limit, relay.payloadLimit());
  }

  @Test public void recordsPkFromTheKillerWithoutSharingTheirBank() throws IOException {
    ReplayClip local = ReplayFixture.pkClip(243);
    byte[] data = ReplayCodec.encodeForRelay(local, true);
    ReplayClip clip = ReplayCodec.decode(data);
    assertTrue(ReplayCodec.validRelayPayload(clip));
    assertEquals("HCW Demo", clip.name);
    assertEquals("Mega Hard", clip.deceased());
    assertEquals(14_000, clip.duration);
    assertNull(clip.bank);
    assertTrue(clip.frames.stream().allMatch(frame -> frame.state.hp == 42));
    var opponent = clip.crowd.frames.get(0).members[0];
    assertEquals(2048 + ItemID.ABYSSAL_WHIP, clip.looks.get(~opponent.model).slots[3]);
    var ordinaryWorld = ReplayFixture.pkSample(ReplayFixture.DEATH, 243);
    ordinaryWorld.hcw = false;
    ReplayRecorder recorder = new ReplayRecorder();
    for (int t = 0; t < ReplayFixture.DEATH; t += 100) recorder.sample(t, ReplayFixture.pkSample(t, 243));
    assertNull(recorder.forkForPk(ReplayFixture.DEATH, ordinaryWorld, "Mega Hard"));
    assertNull(recorder.forkForPk(ReplayFixture.DEATH, ReplayFixture.pkSample(ReplayFixture.DEATH, 243), "Other Player"));
    System.out.printf("PK payload: %d bytes%n", data.length);
  }

  @Test public void viewerQueuesVerifiedPkWhilePausedAndOpensItOnResume() throws Exception {
    var stored = new AtomicReference<>(ReplayCodec.encodeForRelay(ReplayFixture.pkClip(243), true));
    var uploads = new AtomicInteger();
    var watchedClips = new LinkedBlockingQueue<ReplayClip>();
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    try (ReplayEngine viewer = engine(watchedClips)) {
      viewer.setAutomaticEnabled(true);
      viewer.setAutomaticPaused(true);
      viewer.setRelayMode(client(stored, uploads, true), endpoint, false, null);
      assertNull(watchedClips.poll(250, TimeUnit.MILLISECONDS));
      assertFalse(viewer.hasRecentDeaths());
      viewer.onBroadcast(new ChatMessage(null, ChatMessageType.BROADCAST, "",
          "HCW Demo killed Mega Hard(1712) with a 4 damage hit in the Wilderness.", "", 101));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (!viewer.hasRecentDeaths() && System.nanoTime() < deadline) Thread.sleep(10);
      assertTrue(viewer.hasRecentDeaths());
      assertNull(watchedClips.poll(250, TimeUnit.MILLISECONDS));
      viewer.setAutomaticPaused(false);
      ReplayClip incoming = watchedClips.poll(5, TimeUnit.SECONDS);
      assertNotNull(incoming);
      assertEquals("Mega Hard", incoming.deceased());
      assertEquals(0, uploads.get());
    }
  }

  @Test public void deathChatMenuStillFindsTheVictimsClipWhenBothPerspectivesArrive() throws IOException {
    ReplayClip pk = ReplayFixture.pkClip(243);
    ReplayClip victim = ReplayFixture.clip(243);
    victim.name = pk.deceased();
    var recent = new RecentDeaths();
    recent.remember(pk, ReplayCodec.encodeForRelay(pk, true), 10_000, RecentDeaths.RETENTION_MS);
    assertTrue(recent.find(victim.name, 2_000, 243, 15_000).pk);
    recent.remember(victim, ReplayCodec.encodeForRelay(victim), 11_000, RecentDeaths.RETENTION_MS);
    var found = recent.find(victim.name, 2_000, 243, 15_000);
    assertNotNull(found);
    assertFalse(found.pk);
    assertEquals(victim.name, ReplayCodec.decode(found.data).name);
  }

  @Test public void autoplayRequiresOptInAndReplaysRemainAvailableForManualPlayback() throws Exception {
    assertEquals(KillCamConfig.Display.CAMERA, new KillCamConfig() {}.display());
    var clips = new LinkedBlockingQueue<ReplayClip>();
    var stored = new AtomicReference<>(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)));
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    try (ReplayEngine viewer = engine(clips)) {
      viewer.setRelayMode(client(stored, new AtomicInteger(), true), endpoint, false, null);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (!viewer.hasRecentDeaths() && System.nanoTime() < deadline) Thread.sleep(10);
      assertTrue(viewer.hasRecentDeaths());
      assertTrue(viewer.visibleDeaths().isEmpty());

      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "HCW Demo"));
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (viewer.visibleDeaths().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
      assertEquals(1, viewer.visibleDeaths().size());
      assertNull(clips.poll(250, TimeUnit.MILLISECONDS));
      viewer.setAutomaticEnabled(true);
      assertNull(clips.poll(250, TimeUnit.MILLISECONDS));

      viewer.setAutomaticEnabled(false);
      viewer.playHistoryDeath(viewer.visibleDeaths().get(0), 244);
      ReplayClip opened = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(opened);
      assertEquals("HCW Demo", opened.name);
      assertEquals(244, opened.revision);
    }
  }

  @Test public void disablingAutoplayDuringLoadingPreventsThePopupAndStillAllowsManualPlay() throws Exception {
    var loading = new LinkedBlockingQueue<ReplayEngine.Assets>();
    var opened = new LinkedBlockingQueue<ReplayClip>();
    var sounds = new AtomicInteger();
    try (var viewer = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        loading.add(assets);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) { opened.add(clip); }
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() { sounds.incrementAndGet(); }
      @Override public void notice(String notice) {}
    })) {
      viewer.setAutomaticEnabled(true);
      recordDeathEndingAt(viewer, "Loading", KillCamRuntime.now());
      var first = loading.poll(3, TimeUnit.SECONDS);
      assertNotNull(first);
      viewer.setAutomaticEnabled(false);
      assertTrue(first.ready());

      viewer.playHistoryDeath(viewer.visibleDeaths().get(0), 243);
      var manual = loading.poll(3, TimeUnit.SECONDS);
      assertNotNull(manual);
      assertTrue("The cancelled automatic replay opened", opened.isEmpty());
      ReplayFixture.loadPlayer(manual);
      assertTrue(manual.ready());
      var clip = opened.poll(3, TimeUnit.SECONDS);
      assertNotNull(clip);
      assertEquals("Loading", clip.name);
      assertEquals(0, sounds.get());
    }
  }

  @Test public void automaticQueueResumesAfterTwoHoursAndDropsClipsOlderThanThreeHours() throws Exception {
    var clips = new LinkedBlockingQueue<ReplayClip>();
    try (ReplayEngine viewer = engine(clips)) {
      viewer.setAutomaticEnabled(true);
      viewer.setAutomaticPaused(true);
      long now = KillCamRuntime.now();
      recordDeathEndingAt(viewer, "Expired", now - TimeUnit.HOURS.toMillis(4));
      recordDeathEndingAt(viewer, "Still queued", now - TimeUnit.HOURS.toMillis(2));
      assertNull(clips.poll(250, TimeUnit.MILLISECONDS));
      viewer.setAutomaticPaused(false);
      ReplayClip replay = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(replay);
      assertEquals("Still queued", replay.name);
      assertNull(viewer.findDeath(replay.name, System.currentTimeMillis(), replay.revision));
    }
  }

  @Test public void pausedReplaySurvivesMemoryDipAndStillPlaysManually() throws Exception {
    var clock = new AtomicLong();
    var played = new LinkedBlockingQueue<ReplayClip>();
    try (var engine = new ReplayEngine(listener(played), false, clock::get)) {
      engine.setAutomaticEnabled(true);
      engine.setAutomaticPaused(true);
      recordDeathEndingAt(engine, "Dextiz", KillCamRuntime.now());
      awaitCondition(() -> !engine.visibleDeaths().isEmpty());
      var entry = engine.visibleDeaths().get(0);
      engine.allocationFailed();
      clock.set(4999);
      assertTrue(engine.lowOnMemory());
      engine.setAutomaticPaused(false);
      assertNull(played.poll(100, TimeUnit.MILLISECONDS));
      clock.set(5000);
      assertFalse(engine.lowOnMemory());
      assertEquals("Dextiz", played.poll(3, TimeUnit.SECONDS).name);
      engine.playRecentDeath(entry.id);
      assertEquals("Dextiz", played.poll(3, TimeUnit.SECONDS).name);
      assertEquals(1, engine.visibleDeaths().size());
    }
  }

  @Test public void discardsClearedBuffersAndRetriesWithoutReusingOldAssets() throws Exception {
    var clock = new AtomicLong();
    var loading = new LinkedBlockingQueue<ReplayEngine.Assets>();
    var opened = new LinkedBlockingQueue<String>();
    var notices = new LinkedBlockingQueue<String>();
    try (var engine = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        loading.add(assets);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) { opened.add(clip.name); }
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) { notices.add(notice); }
    }, false, clock::get)) {
      engine.setAutomaticEnabled(true);
      recordDeathEndingAt(engine, "Low memory", KillCamRuntime.now());
      var first = loading.poll(3, TimeUnit.SECONDS);
      assertNotNull(first);
      first.exhausted();
      assertFalse(first.active());
      assertEquals(ReplayEngine.LOW_MEMORY_NOTICE, notices.poll(3, TimeUnit.SECONDS));
      assertTrue(opened.isEmpty());
      assertEquals(1, engine.visibleDeaths().size());
      clock.set(5001);
      var retry = loading.poll(3, TimeUnit.SECONDS);
      assertNotNull(retry);
      first.exhausted();
      assertTrue(first.ready());
      assertTrue(retry.canLoad());
      ReplayFixture.loadPlayer(retry);
      assertTrue(retry.ready());
      assertEquals("Low memory", opened.poll(3, TimeUnit.SECONDS));
      assertTrue(notices.isEmpty());
      assertEquals(1, engine.visibleDeaths().size());
    }
  }

  @Test public void retriesTheCompressedReplayAfterAssetAllocationFails() throws Exception {
    var clock = new AtomicLong();
    var attempts = new AtomicInteger();
    var notices = new LinkedBlockingQueue<String>();
    var played = new LinkedBlockingQueue<String>();
    var listener = new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        if (attempts.incrementAndGet() == 1) throw new OutOfMemoryError("Simulated allocation failure");
        played.add(clip.name);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) {}
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) { notices.add(notice); }
    };
    try (var engine = new ReplayEngine(listener, false, clock::get)) {
      engine.setAutomaticEnabled(true);
      recordDeathEndingAt(engine, "Dextiz", KillCamRuntime.now());
      assertEquals(ReplayEngine.LOW_MEMORY_NOTICE, notices.poll(3, TimeUnit.SECONDS));
      clock.set(4999);
      assertNull(played.poll(100, TimeUnit.MILLISECONDS));
      assertEquals(1, engine.visibleDeaths().size());
      clock.set(5000);
      assertEquals("Dextiz", played.poll(3, TimeUnit.SECONDS));
      assertEquals(2, attempts.get());
    }
  }

  @Test public void viewerMatchesBothArrivalOrdersAfterMemoryRecovers() throws Exception {
    for (boolean broadcastFirst : new boolean[]{true, false}) {
      var clock = new AtomicLong();
      var watched = new LinkedBlockingQueue<ReplayClip>();
      var served = new CountDownLatch(1);
      var advanced = new CountDownLatch(1);
      var data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243));
      var http = new OkHttpClient.Builder().addInterceptor(chain -> {
        var req = chain.request();
        String after = req.url().queryParameter("after");
        if ("1".equals(after)) advanced.countDown();
        boolean send = "0".equals(after) && served.getCount() == 0;
        return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
            .code(send ? 200 : 204).message("OK")
            .header("HCW-Cursor", send || "1".equals(after) ? "1" : "0")
            .body(ResponseBody.create(null, send ? data : new byte[0])).build();
      }).build();
      try (var viewer = new ReplayEngine(listener(watched), false, clock::get)) {
        viewer.allocationFailed();
        viewer.setAutomaticEnabled(true);
        viewer.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, null);
        if (broadcastFirst) viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "HCW Demo"));
        served.countDown();
        assertTrue(advanced.await(4, TimeUnit.SECONDS));
        if (!broadcastFirst) viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "HCW Demo"));
        assertTrue(viewer.visibleDeaths().isEmpty());
        assertTrue(watched.isEmpty());
        clock.set(5000);
        var clip = watched.poll(3, TimeUnit.SECONDS);
        assertNotNull(clip);
        assertEquals("HCW Demo", clip.name);
        assertEquals(1, viewer.visibleDeaths().size());
        assertNull(watched.poll(100, TimeUnit.MILLISECONDS));
      } finally {
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
      }
    }
  }

  @Test public void logoutClearsPausedQueueEvenWhenWorkerIsFullAndNextLoginCanPlay() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var played = new LinkedBlockingQueue<String>();
    try (var engine = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        if (!clip.test) { played.add(clip.name); return; }
        started.countDown();
        try { release.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) {}
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) {}
    })) {
      engine.setAutomaticEnabled(true);
      engine.setAutomaticPaused(true);
      recordDeathEndingAt(engine, "Old account", KillCamRuntime.now());
      awaitCondition(() -> !engine.visibleDeaths().isEmpty());
      var old = engine.visibleDeaths().get(0);
      engine.playDemo(ReplayDemo.OBOR, 243);
      assertTrue(started.await(3, TimeUnit.SECONDS));
      engine.playRecentDeath(old.id);
      var sample = ReplayFixture.sample(0, 243);
      var captureBlocked = new CountDownLatch(1);
      var captureRelease = new CountDownLatch(1);
      var consumer = CaptureIsolationTest.captureExecutor(engine);
      consumer.execute(() -> {
        captureBlocked.countDown();
        try { captureRelease.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
      });
      assertTrue(captureBlocked.await(3, TimeUnit.SECONDS));
      try {
        int admitted = 0;
        while (admitted < 300 && engine.observe(KillCamRuntime.now(), sample)) admitted++;
        assertEquals(256, admitted);
        engine.setClientRevision(0);
        engine.clear();
      } finally { captureRelease.countDown(); }
      assertTrue(engine.visibleDeaths().isEmpty());
      assertFalse(engine.hasRecentDeaths());
      engine.setClientRevision(243);
      engine.setAutomaticPaused(false);
      release.countDown();
      recordDeathEndingAt(engine, "New account", KillCamRuntime.now());
      assertEquals("New account", played.poll(5, TimeUnit.SECONDS));
      assertEquals(1, engine.visibleDeaths().size());
      assertNull(engine.findDeath("Old account", old.receivedAt, 243));
      assertNull(played.poll(100, TimeUnit.MILLISECONDS));
    } finally { release.countDown(); }
  }

  @Test public void logoutDiscardsUndecodedViewerPacketsAndOldBroadcasts() throws Exception {
    var clock = new AtomicLong();
    var oldDelivered = new CountDownLatch(1);
    var nextAccount = new AtomicBoolean();
    var replay = ReplayFixture.clip(243);
    byte[] data = ReplayCodec.encodeForRelay(replay);
    var played = new LinkedBlockingQueue<ReplayClip>();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      String after = req.url().queryParameter("after");
      boolean send = "0".equals(after);
      if ("1".equals(after) && !nextAccount.get()) oldDelivered.countDown();
      return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
          .code(send ? 200 : 204).message("OK")
          .header("HCW-Cursor", "-1".equals(after) ? "0" : "1")
          .body(ResponseBody.create(null, send ? data : new byte[0])).build();
    }).build();
    try (var viewer = new ReplayEngine(listener(played), false, clock::get)) {
      viewer.allocationFailed();
      viewer.setAutomaticEnabled(true);
      viewer.setRelayMode(http, HttpUrl.get("https://relay.example.test/events"), false, null);
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, replay.name));
      assertTrue(oldDelivered.await(3, TimeUnit.SECONDS));
      viewer.setClientRevision(0);
      viewer.clear();
      nextAccount.set(true);
      clock.set(5000);
      viewer.setClientRevision(replay.revision);
      awaitCondition(viewer::hasRecentDeaths);
      assertTrue(viewer.visibleDeaths().isEmpty());
      assertNull(played.poll(150, TimeUnit.MILLISECONDS));
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, replay.name));
      assertNotNull(played.poll(3, TimeUnit.SECONDS));
      assertEquals(1, viewer.visibleDeaths().size());
      assertNotNull(viewer.findDeath(replay.name, System.currentTimeMillis(), replay.revision));
    } finally {
      http.dispatcher().executorService().shutdown();
      http.connectionPool().evictAll();
    }
  }

  @Test public void archiveChecksMemoryBeforeRequestAndAgainBeforeDecode() throws Exception {
    var low = new AtomicBoolean(true);
    var requests = new AtomicInteger();
    byte[] data = ReplayCodec.encodeForRelay(ReplayFixture.clip(243));
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      if (requests.incrementAndGet() == 1) low.set(true);
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").header(ReplayArchiveClient.HEADER, "1")
          .body(ResponseBody.create(null, data)).build();
    }).build();
    var entry = new ReplayArchiveClient.Entry(1, System.currentTimeMillis(), "HCW Demo", 243, false, 0, 0);
    try (var archive = new ReplayArchiveClient(http, HttpUrl.get("https://relay.example.test/events"))) {
      for (int expectedRequests = 0; expectedRequests < 2; expectedRequests++) {
        low.set(expectedRequests == 0);
        ExecutionException error = assertThrows(ExecutionException.class,
            () -> archive.download(entry, low::get).get(3, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof ReplayArchiveClient.LowMemoryException);
        assertEquals(expectedRequests, requests.get());
      }
      low.set(false);
      assertEquals("HCW Demo", archive.download(entry, low::get).get(3, TimeUnit.SECONDS).displayName);
    } finally {
      http.dispatcher().executorService().shutdown();
      http.connectionPool().evictAll();
    }
  }

  @Test public void skipsEmptyPlayerSceneAndOpensTheSameReplayAfterModelLoads() throws Exception {
    var attempts = new AtomicInteger();
    var opened = new LinkedBlockingQueue<String>();
    var notices = new LinkedBlockingQueue<String>();
    try (var engine = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        if (attempts.incrementAndGet() > 1) ReplayFixture.loadPlayer(assets);
        assets.ready();
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) { opened.add(clip.name); }
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) { notices.add(notice); }
    })) {
      engine.playDemo(ReplayDemo.GAUNTLET, 243);
      assertTrue(notices.poll(3, TimeUnit.SECONDS).contains("player model"));
      assertTrue(opened.isEmpty());
      engine.playDemo(ReplayDemo.GAUNTLET, 243);
      assertEquals("Demo CG", opened.poll(3, TimeUnit.SECONDS));
      assertTrue(notices.isEmpty());
    }
  }

  private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
    assertTrue(condition.getAsBoolean());
  }

  private static void recordDeathEndingAt(ReplayEngine engine, String player, long finishedAt)
      throws InterruptedException {
    long deathAt = finishedAt - ReplayClip.AFTER;
    long start = deathAt - ReplayFixture.DEATH;
    for (int time = 0; time <= ReplayFixture.DEATH + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      sample.name = player;
      long sampleAt = start + time;
      submitRecordedEvent(() -> engine.observe(sampleAt, sample));
    }
    submitRecordedEvent(() -> engine.confirm(finishedAt, deathAt));
  }

  @Test public void capturesTheConfirmedDeathAndRespawnUnderMemoryPressure() throws Exception {
    var clock = new AtomicLong();
    var clips = new LinkedBlockingQueue<ReplayClip>();
    try (ReplayEngine engine = new ReplayEngine(listener(clips), false, clock::get)) {
      engine.allocationFailed();
      long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
      long death = start + ReplayFixture.DEATH;
      int accepted = 0;
      for (int time = 0; time <= ReplayFixture.DEATH + ReplayClip.AFTER; time += 100) {
        KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
        if (time >= ReplayFixture.DEATH + 1500) {
          sample.state.actor.x = 3255;
          sample.state.hp = 42;
        }
        boolean queued = engine.observe(start + time, sample);
        if (time == ReplayFixture.DEATH) assertTrue("Death marker was throttled", queued);
        if (sample.state.hit != null || sample.state.shot != null) assertTrue("Combat event was throttled", queued);
        if (queued) accepted++;
      }
      assertTrue("Expected game-tick sampling under pressure", accepted < 40 && accepted > 20);
      assertTrue(engine.confirm(death + ReplayClip.AFTER, death));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (engine.visibleDeaths().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
      assertEquals(1, engine.visibleDeaths().size());
      assertTrue(clips.isEmpty());
      clock.set(5000);
      engine.playHistoryDeath(engine.visibleDeaths().get(0), 243);
      ReplayClip replay = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(replay);
      assertEquals(0, replay.frames.get(0).time);
      assertTrue(replay.frames.get(0).state.hp > 0);
      assertEquals(0, replay.frames.get(replay.frameAt(ReplayClip.BEFORE)).state.hp);
      assertEquals(3255, replay.frames.get(replay.frames.size() - 1).state.actor.x);
      assertEquals(ReplayClip.LENGTH, replay.frames.get(replay.frames.size() - 1).time);
    }
  }

  private static void submitRecordedEvent(BooleanSupplier submit) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (!submit.getAsBoolean()) {
      assertTrue("Replay worker did not drain its queue", System.nanoTime() < deadline);
      Thread.sleep(1);
    }
  }

  @Test public void earlyChoiceAndDuplicateDeathSaveOnceAndLateRawAnnouncementPlaysOnce() throws Exception {
    var folder = new TemporaryFolder();
    folder.create();
    var root = Filepath.Unchecked.getRooted(folder.getRoot().toPath());
    var store = new FavoriteReplays(() -> root);
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    var stored = new AtomicReference<byte[]>();
    var uploads = new AtomicInteger();
    var viewerUploads = new AtomicInteger();
    var sender = client(stored, uploads, false);
    var receiver = client(stored, viewerUploads, true);
    var watched = new LinkedBlockingQueue<ReplayClip>();
    try (var shared = engine(new LinkedBlockingQueue<>()); var viewer = engine(watched)) {
      viewer.setAutomaticEnabled(true);
      viewer.setRelayMode(receiver, endpoint, false, null);
      shared.setRelayMode(sender, endpoint, true, store);
      var loss = new DeathConfirmation();
      long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
      long fatal = start + ReplayFixture.DEATH;
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
        var sample = ReplayFixture.sample(t, 243);
        sample.name = "Test Hero";
        sample.rich = true;
        long time = start + t;
        if (time == fatal - 100) loss.signal(sample.name, sample.world, DeathConfirmation.Signal.CHOICE, time);
        if (sample.death) {
          loss.signal(sample.name, sample.world, DeathConfirmation.Signal.DEATH, time);
          assertTrue(loss.needsMarker(time));
          sample.stats = new ReplayStats(1835, 99, null, null, 0, 0);
        }
        assertTrue(shared.observe(time, sample));
        if (sample.death) loss.marked(time);
        if (time == fatal + 100) {
          loss.signal(sample.name, sample.world, DeathConfirmation.Signal.DEATH, time);
          assertFalse(loss.needsMarker(time));
          assertEquals(fatal, loss.ready(time));
          assertTrue(shared.confirm(time, loss.ready(time)));
          loss.confirmed();
        }
      }
      awaitCondition(viewer::hasRecentDeaths);
      assertTrue(viewer.visibleDeaths().isEmpty());
      var event = new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", DeathBroadcastTest.RAW_LOSS, "",
          (int) (System.currentTimeMillis() / 1000));
      viewer.onBroadcast(event);
      viewer.onBroadcast(event);
      var incoming = watched.poll(4, TimeUnit.SECONDS);
      assertNotNull(incoming);
      assertTrue(incoming.fromRelay);
      assertEquals("Test Hero", incoming.name);
      assertEquals(ReplayClip.LENGTH, incoming.duration);
      assertEquals(1, viewer.visibleDeaths().size());
      assertEquals(1, uploads.get());
      assertEquals(0, viewerUploads.get());
      var reopened = new FavoriteReplays(() -> root);
      assertEquals(1, reopened.load().size());
      assertEquals("Test Hero", reopened.open(reopened.load().get(0)).name);
    } finally {
      sender.dispatcher().executorService().shutdown();
      receiver.dispatcher().executorService().shutdown();
      folder.delete();
    }
  }

  @Test public void sharesTheSameBankValueWithBothViewersAndKeepsTestsLocal() throws Exception {
    HttpUrl endpoint = HttpUrl.get("https://relay.example.test/events");
    AtomicReference<byte[]> stored = new AtomicReference<>();
    AtomicInteger senderUploads = new AtomicInteger();
    AtomicInteger viewerUploads = new AtomicInteger();
    OkHttpClient sender = client(stored, senderUploads, false);
    OkHttpClient watcher = client(stored, viewerUploads, true);
    var senderClips = new LinkedBlockingQueue<ReplayClip>();
    var watchedClips = new LinkedBlockingQueue<ReplayClip>();
    var otherWatchedClips = new LinkedBlockingQueue<ReplayClip>();
    try (ReplayEngine shared = engine(senderClips);
         ReplayEngine viewer = engine(watchedClips);
         ReplayEngine otherViewer = engine(otherWatchedClips)) {
      shared.setAutomaticEnabled(true);
      viewer.setAutomaticEnabled(true);
      otherViewer.setAutomaticEnabled(true);
      viewer.setRelayMode(watcher, endpoint, false, null);
      otherViewer.setRelayMode(watcher, endpoint, false, null);
      shared.setRelayMode(sender, endpoint, true, null);
      long start = KillCamRuntime.now();
      assertTrue(viewer.observe(start, ReplayFixture.sample(0, 243)));
      assertTrue(viewer.confirm(start, start));

      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
        KillCamRuntime.Sample sample = ReplayFixture.sample(t, 243);
        sample.hcw = false;
        sample.devCapture = true;
        sample.test = sample.death;
        sample.death = false;
        if (sample.test) sample.bank = new LocalBankValue.Report(500, false);
        assertTrue(shared.observe(start + t, sample));
      }
      ReplayClip testClip = senderClips.poll(5, TimeUnit.SECONDS);
      assertNotNull(testClip);
      assertTrue(testClip.test && testClip.normalWorld);
      assertEquals(500, testClip.bank.gp);
      assertEquals(0, senderUploads.get());

      long bankAtDeath = 8_100_000_123L;
      otherViewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "HCW Demo"));
      start += 2 * ReplayClip.LENGTH;
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
        KillCamRuntime.Sample sample = ReplayFixture.sample(t, 243);
        sample.bank = t == ReplayFixture.DEATH ? new LocalBankValue.Report(bankAtDeath, true)
            : new LocalBankValue.Report(400, false);
        assertTrue(shared.observe(start + t, sample));
      }
      assertTrue(shared.confirm(start + ReplayFixture.DEATH + ReplayClip.AFTER, start + ReplayFixture.DEATH));
      ReplayClip otherIncoming = otherWatchedClips.poll(5, TimeUnit.SECONDS);
      assertNotNull(otherIncoming);
      assertEquals(bankAtDeath, otherIncoming.bank.gp);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (!viewer.hasRecentDeaths() && System.nanoTime() < deadline) Thread.sleep(10);
      assertTrue(viewer.hasRecentDeaths());
      assertNull(watchedClips.poll(250, TimeUnit.MILLISECONDS));
      viewer.onBroadcast(broadcast(ChatMessageType.PUBLICCHAT, "HCW Demo"));
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "Other Player"));
      assertNull(watchedClips.poll(250, TimeUnit.MILLISECONDS));

      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, "HCW Demo"));
      ReplayClip incoming = watchedClips.poll(5, TimeUnit.SECONDS);
      assertNotNull(incoming);
      assertEquals("HCW Demo", incoming.name);
      assertEquals(14_000, incoming.duration);
      assertEquals(bankAtDeath, incoming.bank.gp);
      assertTrue(incoming.bank.partial);
      assertEquals(LocalBankValue.label(incoming.bank), LocalBankValue.label(otherIncoming.bank));
      assertTrue(viewer.hasRecentDeaths());
      viewer.playLatestDeath(null, 243);
      ReplayClip replayed = watchedClips.poll(5, TimeUnit.SECONDS);
      assertNotNull(replayed);
      assertEquals(bankAtDeath, replayed.bank.gp);
      assertEquals(1, senderUploads.get());
      assertEquals(0, viewerUploads.get());
    }
  }

  private static ChatMessage broadcast(ChatMessageType type, String name) {
    return new ChatMessage(null, type, "", name + "(1.3k) was killed by a 68 damage hit in Varlamore.", "", 100);
  }

  @Test public void incomingHcwCanBeStoredBeforeAnnouncementWithoutStartingPlayback() throws Exception {
    var clip = ReplayFixture.clip(243);
    var stored = new AtomicReference<>(ReplayCodec.encodeForRelay(clip,true));
    var arrivals = new LinkedBlockingQueue<RecentDeaths.Death>();
    var opened = new LinkedBlockingQueue<ReplayClip>();
    var uploads = new AtomicInteger();
    try (var viewer = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void received(RecentDeaths.Death entry) { arrivals.add(entry); }
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip c) { opened.add(c); }
      @Override public void open(int id, ReplayClip c, boolean cached) {}
      @Override public void frame(byte[] bytes) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) {}
    })) {
      viewer.display(KillCamConfig.Display.POPUP);
      viewer.setClientRevision(243);
      viewer.setRelayMode(client(stored,uploads,true), HttpUrl.get("https://relay.example.test/events"),false,null);
      var entry = arrivals.poll(5,TimeUnit.SECONDS);
      assertNotNull(entry);
      assertEquals(new java.util.UUID(0,1),entry.id);
      assertArrayEquals(stored.get(),entry.data);
      assertTrue(viewer.visibleDeaths().isEmpty());
      assertNull(opened.poll(200,TimeUnit.MILLISECONDS));
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST,clip.name));
      assertNotNull(opened.poll(5,TimeUnit.SECONDS));
      assertTrue(arrivals.isEmpty());
      assertEquals(0,uploads.get());
    }
  }

  @Test public void cameraSoundsOnceForConfirmedLocalAndRemoteDeathsWithoutReplayingOnClick() throws Exception {
    var clip = ReplayFixture.clip(243);
    var stored = new AtomicReference<>(ReplayCodec.encodeForRelay(clip, true));
    var uploads = new AtomicInteger();
    var arrivals = new LinkedBlockingQueue<RecentDeaths.Death>();
    var frames = new CountDownLatch(1);
    var alerts = new AtomicInteger();
    try (var viewer = new ReplayEngine(new PackedFrames.Listener() {
      public void newDeath(RecentDeaths.Death entry) { arrivals.offer(entry); }
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip replay) {
        ReplayFixture.loadPlayer(assets);
        assets.ready();
      }
      public void open(int id, ReplayClip replay, boolean cached) {}
      public void frame(byte[] frame) { frames.countDown(); }
      public void end() {}
      public void death() { alerts.incrementAndGet(); }
      public void notice(String notice) {}
    })) {
      viewer.display(KillCamConfig.Display.CAMERA);
      viewer.setClientRevision(243);
      viewer.setRelayMode(client(stored, uploads, true), HttpUrl.get("https://relay.example.test/events"), false, null);
      recordDeathEndingAt(viewer, "Local", KillCamRuntime.now());
      var mine = arrivals.poll(5, TimeUnit.SECONDS);
      assertNotNull(mine);
      assertFalse(mine.fromRelay);
      assertEquals(1, alerts.get());
      assertEquals(1, viewer.inbox.count());
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, clip.name));
      var other = arrivals.poll(5, TimeUnit.SECONDS);
      assertNotNull(other);
      assertTrue(other.fromRelay);
      assertEquals(2, alerts.get());
      assertEquals(2, viewer.inbox.count());
      assertEquals(1, frames.getCount());
      viewer.onBroadcast(broadcast(ChatMessageType.BROADCAST, clip.name));
      viewer.playRecentDeath(other.id);
      assertTrue(frames.await(5, TimeUnit.SECONDS));
      assertNull(arrivals.poll(150, TimeUnit.MILLISECONDS));
      assertEquals(2, alerts.get());
      assertEquals(0, uploads.get());
    }
  }

  @Test public void optedInIronmanPlayersOpenWithoutAnHcwAnnouncementAndUseRecordedStats() throws Exception {
    for (int kind : new int[]{ReplayDetails.HCIM, ReplayDetails.HCGIM}) {
      var clip = ReplayFixture.clip(243);
      clip.kind = kind;
      clip.rich = clip.localMotion = clip.normalWorld = true;
      clip.levels.observe(0, Replay12Test.stats(50,90,1920));
      clip.stats = new ReplayStats(1920,80,net.runelite.client.hiscore.HiscoreSkill.MAGIC,
          net.runelite.client.hiscore.HiscoreSkill.OBOR,173,81);
      byte[] track = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT, true);
      byte[] named = ReplayNames.fighters(clip).share(track, ReplayCodec.LIMIT);
      var stored = new AtomicReference<>(new ReplayDetails(clip).wrap(named, true, ReplayCodec.LIMIT));
      var uploads = new AtomicInteger();
      var opened = new LinkedBlockingQueue<ReplayClip>();
      try (var viewer = engine(opened)) {
        viewer.filters(kind, 1920);
        viewer.display(KillCamConfig.Display.POPUP);
        viewer.setClientRevision(243);
        viewer.setRelayMode(client(stored, uploads, true), HttpUrl.get("https://relay.example.test/events"), false, null);
        var replay = opened.poll(6, TimeUnit.SECONDS);
        assertNotNull(replay);
        assertEquals(kind, replay.kind);
        assertEquals(1920, replay.stats.total);
        assertEquals(81, replay.stats.rank);
        assertEquals(0, viewer.inbox.count());
        assertEquals(0, uploads.get());
      }
    }
  }

  private static OkHttpClient client(AtomicReference<byte[]> stored, AtomicInteger uploads, boolean watch) {
    return new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1);
      String after = request.url().queryParameter("after");
      byte[] clip = null;
      if ("POST".equals(request.method())) {
        Buffer payload = new Buffer();
        request.body().writeTo(payload);
        uploads.incrementAndGet();
        stored.set(payload.readByteArray());
      } else if (watch && "0".equals(after)) {
        clip = stored.get();
      }
      if (clip != null) {
        return response.code(200).message("OK").header("HCW-Cursor", "1")
            .body(ResponseBody.create(null, clip)).build();
      }
      return response.code(204).message("No Content")
          .header("HCW-Cursor", after == null || "-1".equals(after) ? "0" : after)
          .body(ResponseBody.create(null, new byte[0])).build();
    }).build();
  }

  private static ReplayEngine engine(LinkedBlockingQueue<ReplayClip> clips) {
    return new ReplayEngine(listener(clips));
  }

  private static ReplayEngine.Listener listener(LinkedBlockingQueue<ReplayClip> clips) {
    return new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        clips.add(clip);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) {}
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) {}
    };
  }
}
