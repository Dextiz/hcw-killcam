package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.gameval.ItemID;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;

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
            new ReplayCrowd.Observation(25, -1, gear, sample.state.npc.actor, "PK Fighter"),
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
      viewer.setRelayMode(client(stored, uploads, true), endpoint, false, false);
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
    assertFalse(new KillCamConfig() {}.autoPlayDeaths());
    var clips = new LinkedBlockingQueue<ReplayClip>();
    var stored = new AtomicReference<>(ReplayCodec.encodeForRelay(ReplayFixture.clip(243)));
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    try (ReplayEngine viewer = engine(clips)) {
      viewer.setRelayMode(client(stored, new AtomicInteger(), true), endpoint, false, false);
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

  private static void recordDeathEndingAt(ReplayEngine engine, String player, long finishedAt) {
    long deathAt = finishedAt - ReplayClip.AFTER;
    long start = deathAt - ReplayFixture.DEATH;
    for (int time = 0; time <= ReplayFixture.DEATH + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      sample.name = player;
      assertTrue(engine.observe(start + time, sample));
    }
    assertTrue(engine.confirm(finishedAt, deathAt));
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
      viewer.setRelayMode(watcher, endpoint, false, false);
      otherViewer.setRelayMode(watcher, endpoint, false, false);
      shared.setRelayMode(sender, endpoint, true, true);
      long start = KillCamRuntime.now();
      assertFalse(viewer.observe(start, ReplayFixture.sample(0, 243)));
      assertFalse(viewer.confirm(start, start));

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
    return new ReplayEngine(new ReplayEngine.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        clips.add(clip);
      }
      @Override public void open(int id, ReplayClip clip, boolean cached) {}
      @Override public void frame(byte[] frame) {}
      @Override public void end() {}
      @Override public void death() {}
      @Override public void notice(String notice) {}
    });
  }
}
