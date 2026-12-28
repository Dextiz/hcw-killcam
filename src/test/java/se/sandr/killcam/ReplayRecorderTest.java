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
    try (ReplayEngine engine = new ReplayEngine(new PackedFrames.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        ReplayFixture.loadPlayer(assets);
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
      assertEquals("Demo CG", clip.name);
      assertNotNull(frames.poll(5, TimeUnit.SECONDS));

      for (String name : new String[] {"Demo CG", "Demo Doom", "Demo Obor", "Ash Scout", "Demo CG"}) {
        engine.playDemo(null, cacheRevision);
        clip = clips.poll(5, TimeUnit.SECONDS);
        assertNotNull(clip);
        assertEquals(name, clip.name);
        assertEquals(cacheRevision, clip.revision);
        assertTrue(clip.test);
        assertNull(clip.bank);
        assertFalse(ReplayCodec.eligibleForRelay(clip));
        assertEquals(14_000, clip.duration);
        if (clip.demo != ReplayDemo.ENTRANA) {
          assertNull(clip.stats);
          assertNull(clip.pkVictim);
          assertTrue(clip.frames.stream().anyMatch(frame -> frame.state.hp == 0));
          assertEquals(1, clip.sceneChanges.size());
        }
        switch (name) {
          case "Ash Scout":
            assertSame(ReplayDemo.ENTRANA, clip.demo);
            assertEquals("Birch Guard", clip.pkVictim);
            assertEquals(1, clip.frames.get(clip.frameAt(10_000)).state.hp);
            assertTrue(clip.hasRealView());
            break;
          case "Demo CG":
            assertTrue(clip.localMotion);
            assertTrue(clip.frames.stream().anyMatch(frame -> frame.state.npc != null && frame.state.npc.id == 9036));
            assertTrue(clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.floor.isEmpty()));
            assertTrue(clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.tornadoes.isEmpty()));
            assertTrue(clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.props.isEmpty()));
            break;
          case "Demo Doom":
            assertNotNull(clip.origin.chunks);
            assertTrue(clip.localMotion);
            assertTrue(clip.frames.stream().anyMatch(frame -> frame.state.npc != null && frame.state.npc.id == 14707));
            assertTrue(clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.impacts.isEmpty()));
            assertTrue(clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.props.isEmpty()));
            break;
          case "Demo Obor":
            assertEquals(50, clip.frames.size());
            assertEquals(7416, clip.frames.stream().filter(f -> f.state.npc != null).findFirst().get().state.npc.id);
            assertEquals(0, clip.frames.get(clip.frameAt(7020)).state.hp);
            break;
          default:
            fail("Unexpected demo " + name);
        }
        frames.clear();
        assertNotNull(frames.poll(5, TimeUnit.SECONDS));
      }

      assertNull(ReplayDemo.named("goblin"));
      assertNull(ReplayDemo.named("pk"));
      assertNull(ReplayDemo.named("dragon"));
      assertSame(ReplayDemo.GAUNTLET, ReplayDemo.named("cg"));
      assertSame(ReplayDemo.GAUNTLET, ReplayDemo.named("gauntlet"));
      assertSame(ReplayDemo.ENTRANA, ReplayDemo.named("EnTrAnA"));
      engine.playDemo(ReplayDemo.named("DOOM"), cacheRevision);
      clip = clips.poll(5, TimeUnit.SECONDS);
      assertNotNull(clip);
      assertEquals("Demo Doom", clip.name);
      assertEquals(0, clip.frames.get(clip.frameAt(7020)).state.hp);
      assertFalse(engine.hasRecentDeaths());
    }
  }

  @Test public void capturesBothSidesOfAConfirmedDeathAndMovesToTheRespawnScene() throws Exception {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time = 0; time <= death + ReplayClip.AFTER; time += 100) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      if (time >= death + 2500) {
        sample.state.actor.x = 3090 + (time - death - 2500) / 700;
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
    assertEquals(0, clip.frames.get(clip.frameAt(10_000)).state.hp);
    assertEquals(1, clip.sceneChanges.size());
    assertEquals(12_500, clip.sceneChanges.get(0).time);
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
    assertEquals(42, clip.frames.get(clip.frameAt(10_000)).state.hp);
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
