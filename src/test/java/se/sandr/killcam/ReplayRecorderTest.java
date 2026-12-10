package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class ReplayRecorderTest {
  @Test public void bundledDemosOpenAndRenderWithoutARecordedDeath() throws Exception {
    int cacheRevision = 244;
    var clips = new LinkedBlockingQueue<ReplayClip>();
    var frames = new LinkedBlockingQueue<byte[]>();
    try (ReplayEngine engine = new ReplayEngine(new ReplayEngine.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        assets.ready();
      }

      @Override public void open(int id, ReplayClip clip, boolean cached) { clips.add(clip); }
      @Override public void frame(byte[] frame) { frames.offer(frame); }
      @Override public void end() {}
      @Override public void death() { throw new AssertionError("A demo must not trigger a new-death alert"); }
      @Override public void notice(String notice) { throw new AssertionError(notice); }
    })) {
      engine.playLatestDeath("Fresh account", cacheRevision);
      ReplayClip clip = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(clip);
      assertEquals("Obor demo", clip.name);
      assertEquals(cacheRevision, clip.revision);
      assertEquals(14_000, clip.duration);
      assertEquals(50, clip.frames.size());
      assertEquals(7416, clip.frames.stream().filter(f -> f.state.npc != null).findFirst().get().state.npc.id);
      assertTrue(clip.frames.stream().anyMatch(frame -> frame.time == 7000 && frame.state.hp == 0));
      assertEquals(0, clip.frames.get(clip.frameAt(7020)).state.hp);
      assertEquals(1, clip.sceneChanges.size());
      assertTrue(clip.test);
      assertNull(clip.stats);
      assertNotNull(frames.poll(5, TimeUnit.SECONDS));

      for (String name : new String[] {"Obor demo", "Goblin demo", "PK demo", "Dragon demo", "Delve demo", "Obor demo"}) {
        engine.playDemo(null, cacheRevision);
        clip = clips.poll(5, TimeUnit.SECONDS);
        assertNotNull(clip);
        assertEquals(name, clip.name);
        assertEquals(cacheRevision, clip.revision);
        assertNull(clip.bank);
        assertFalse(ReplayCodec.eligibleForRelay(clip));
        if ("Goblin demo".equals(name)) assertFalse(clip.overheads.isEmpty());
        if ("PK demo".equals(name)) {
          assertEquals("Demo Rival", clip.pkVictim);
          assertFalse(clip.crowd.frames.isEmpty());
          assertFalse(clip.crowd.shots.isEmpty());
        }
        if ("Dragon demo".equals(name)) {
          assertEquals(14_000, clip.duration);
          assertTrue(clip.frames.stream().anyMatch(frame -> frame.state.hp == 0));
          assertFalse(clip.sceneChanges.isEmpty());
        }
        if ("Delve demo".equals(name)) {
          assertEquals(14_000, clip.duration);
          assertNotNull(clip.origin.chunks);
          assertTrue(clip.frames.stream().anyMatch(frame -> frame.state.hp == 0));
          assertFalse(clip.sceneChanges.isEmpty());
        }
        frames.clear();
        assertNotNull(frames.poll(5, TimeUnit.SECONDS));
      }

      engine.playDemo(ReplayDemo.named("PK"), cacheRevision);
      clip = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(clip);
      assertEquals("PK demo", clip.name);
      assertFalse(engine.hasRecentDeaths());
    }
  }

  @Test public void capturesBothSidesOfAConfirmedDeathAndMovesToTheRespawnScene() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time = 0; time <= death + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      if (time >= death + 2500) {
        sample.state.actor.x = 3090 + (time - death - 2500) / 1700;
        sample.state.actor.y = 3246;
        sample.state.hp = 50;
      }
      recorder.sample(time, sample);
    }
    assertNull(recorder.finish(death + ReplayClip.AFTER - 1));
    assertNull(recorder.finish(death + ReplayClip.AFTER));
    recorder.confirm(death + ReplayClip.AFTER + 500, death);
    ReplayClip clip = recorder.finish(death + ReplayClip.AFTER + 500);
    assertNotNull(clip);
    byte[] data = ReplayCodec.encode(clip);
    assertTrue(data.length < 1024);
    clip = ReplayCodec.decode(data);
    assertEquals(14_000, clip.duration);
    assertEquals(0, clip.frames.get(0).time);
    assertEquals(0, clip.frames.get(clip.frameAt(7000)).state.hp);
    assertEquals(1, clip.sceneChanges.size());
    assertEquals(9500, clip.sceneChanges.get(0).time);
    assertEquals(50, clip.frames.get(clip.frameAt(13_900)).state.hp);
    assertTrue(clip.frames.get(clip.frameAt(13_900)).state.actor.x > 3090);
    assertNull(recorder.finish(death + ReplayClip.AFTER + 1000));
  }

  @Test public void doesNotReleaseSafeOrOrdinaryWorldDeaths() {
    ReplayRecorder safe = new ReplayRecorder();
    ReplayRecorder ordinary = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time = 0; time <= death + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      safe.sample(time, sample);
      sample = ReplayFixture.sample(time, 243);
      sample.hcw = false;
      ordinary.sample(time, sample);
    }
    assertNull(safe.finish(death + ReplayClip.AFTER));
    assertNull(safe.finish(death + 60_001));
    safe.confirm(death + 60_001, death);
    ordinary.confirm(death + ReplayClip.AFTER, death);
    assertNull(safe.finish(death + 60_002));
    assertNull(ordinary.finish(death + ReplayClip.AFTER));
  }

  @Test public void manuallyMeasuresAnOrdinaryWorldFightWithoutADeathInDevelopment() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int mark = ReplayFixture.DEATH;
    for (int time = 0; time <= mark + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      sample.hcw = false;
      sample.devCapture = true;
      sample.death = false;
      sample.test = time == mark;
      sample.state.hp = 42;
      assertEquals(sample.test, recorder.sample(time, sample));
    }
    assertNull(recorder.finish(mark + ReplayClip.AFTER - 1));
    ReplayClip clip = ReplayCodec.decode(ReplayCodec.encode(recorder.finish(mark + ReplayClip.AFTER)));
    assertTrue(clip.test);
    assertTrue(clip.normalWorld);
    assertEquals(42, clip.frames.get(clip.frameAt(7000)).state.hp);
    assertEquals(14_000, clip.duration);
  }

  @Test public void recentReplayIsAvailableForAtMostOneHour() throws Exception {
    ReplayClip clip = ReplayFixture.clip(243);
    byte[] data = ReplayCodec.encode(clip);
    RecentDeaths recent = new RecentDeaths();
    long expiresAt = 50 + RecentDeaths.RETENTION_MS;
    assertEquals(TimeUnit.HOURS.toMillis(1), RecentDeaths.RETENTION_MS);
    recent.remember(clip, data, 5000, expiresAt);
    RecentDeaths.Death found = recent.latest("HCW Demo", 243, expiresAt - 1);
    assertNotNull(found);
    assertArrayEquals(data, found.data);
    assertNull(recent.latest("Other Player", 243, expiresAt - 1));
    assertNull(recent.get(found.id, expiresAt));
    assertFalse(recent.available());
    recent.remember(clip, data, 5000, expiresAt + 1);
    recent.clear();
    assertFalse(recent.available());
    System.out.printf("Synthetic 14-second replay: %d bytes in memory, zero bytes sent.%n", data.length);
  }
}
