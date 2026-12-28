package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class CaptureIsolationTest {
  private static ScheduledThreadPoolExecutor executor(ReplayEngine engine, String name) throws Exception {
    var field = ReplayEngine.class.getDeclaredField(name);
    field.setAccessible(true);
    return (ScheduledThreadPoolExecutor) field.get(engine);
  }

  static ScheduledThreadPoolExecutor captureExecutor(ReplayEngine engine) throws Exception {
    var field = ReplayEngine.class.getDeclaredField("capture");
    field.setAccessible(true);
    var queue = field.get(engine);
    var executor = CaptureQueue.class.getDeclaredField("executor");
    executor.setAccessible(true);
    return (ScheduledThreadPoolExecutor) executor.get(queue);
  }

  static void drain(ScheduledThreadPoolExecutor executor) throws Exception {
    executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
  }

  @Test public void rendererStallCaptureStress() throws Exception { stress(false); }

  @Test public void fixedCadenceCaptureStress() throws Exception { stress(true); }

  private void stress(boolean fixed) throws Exception {
    var drawn = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var listener = new ReplayEngine.Listener() {
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        ReplayFixture.loadPlayer(assets);
        assets.ready();
      }
      public void open(int id, ReplayClip clip, boolean cached) {}
      public void frame(ReplayRaster pixels) {
        drawn.countDown();
        try { resume.await(30, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
      }
      public void end() {}
      public void notice(String notice) {}
      public void death() {}
    };
    try (var engine = new ReplayEngine(listener)) {
      engine.playDemo(ReplayDemo.GAUNTLET, 243);
      assertTrue(drawn.await(5, TimeUnit.SECONDS));
      long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
      var pov = PovTrackTest.trace(1, start + ReplayFixture.DEATH - ReplayClip.BEFORE);
      long begin = System.nanoTime();
      int accepted = 0, rejected = 0, rejectedCombat = 0;
      boolean confirmed = false;
      long[] callbacks = new long[731];
      int i = 0;
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 20) {
        if (fixed) {
          long remaining;
          while ((remaining = begin + TimeUnit.MILLISECONDS.toNanos(t) - System.nanoTime()) > 0)
            java.util.concurrent.locks.LockSupport.parkNanos(remaining);
        }
        var s = ReplayFixture.sample(t, 243);
        s.rich = true;
        if (s.death) s.pov = pov;
        long callbackStart = System.nanoTime();
        if (engine.observe(start + t, s)) accepted++;
        else {
          rejected++;
          if (s.state.hit != null || s.state.shot != null) rejectedCombat++;
        }
        if (s.death) confirmed = engine.confirm(start + t, start + t);
        callbacks[i++] = System.nanoTime() - callbackStart;
        if (!fixed) Thread.sleep(1);
      }
      long feedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
      drain(captureExecutor(engine));
      var metrics = engine.captureMetrics();
      assertEquals(1, metrics.marked);
      assertEquals(1, metrics.confirmed);
      assertEquals(0, metrics.depth);
      assertEquals(0, metrics.oldestWaitingNanos);
      assertEquals(0, metrics.failed);
      assertEquals(4, metrics.combatStored);
      assertEquals(0, metrics.combatDropped);
      assertTrue(engine.visibleDeaths().isEmpty());
      var expectedTape = pov.take(start + ReplayFixture.DEATH - ReplayClip.BEFORE, 0);
      pov.close();
      resume.countDown();
      drain(executor(engine, "worker"));
      engine.pulse(start + ReplayFixture.DEATH + ReplayClip.AFTER + 100);
      drain(executor(engine, "worker"));
      var entries = engine.visibleDeaths();
      ReplayClip clip = entries.isEmpty() ? null : ReplayCodec.decode(entries.get(0).data);
      System.out.println("renderer-stall: accepted=" + accepted + " rejected=" + rejected
          + " rejectedCombat=" + rejectedCombat + " confirmed=" + confirmed + " feedMs=" + feedMillis
          + " frames=" + (clip == null ? 0 : clip.frames.size())
          + " availableFrom=" + (clip == null ? -1 : clip.availableFrom)
          + " preDeathProjectile=" + (clip != null && clip.frames.stream()
              .anyMatch(f -> f.time < clip.eventTime() && f.state.shot != null)));
      java.util.Arrays.sort(callbacks);
      System.out.println("fixed=" + fixed + " callbackP99Us=" + TimeUnit.NANOSECONDS.toMicros(callbacks[723])
          + " maxUs=" + TimeUnit.NANOSECONDS.toMicros(callbacks[730]));
      System.out.println("capture: peak=" + metrics.peak + " maxWaitMs="
          + TimeUnit.NANOSECONDS.toMillis(metrics.maxWaitNanos) + " actualMarks=" + metrics.marked
          + " actualConfirms=" + metrics.confirmed);
      assertEquals(731, accepted);
      assertEquals(0, rejected);
      assertEquals(0, rejectedCombat);
      assertTrue(confirmed);
      assertNotNull(clip);
      assertEquals(0, clip.availableFrom);
      assertTrue(clip.frames.stream().anyMatch(f -> f.time < clip.eventTime() && f.state.shot != null));
      var expected = new ReplayRecorder();
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 20) {
        var s = ReplayFixture.sample(t, 243);
        s.rich = true;
        expected.sample(start + t, s);
        if (s.death) expected.confirm(start + t, start + t);
      }
      var expectedClip = expected.finish(start + ReplayFixture.DEATH + ReplayClip.AFTER);
      assertArrayEquals(ReplayCodec.encodePrivate(expectedClip), entries.get(0).data);
      assertNotNull(entries.get(0).playbackPov());
      assertArrayEquals(expectedTape.encode(entries.get(0).data), entries.get(0).playbackPov());
      assertTrue(PovTrack.playable(entries.get(0).playbackPov(), entries.get(0).data).hasCamera());
    } finally { resume.countDown(); }
  }

  @Test public void deathReserveRetainsRealMarkerUnderCaptureSaturation() throws Exception {
    var listener = (ReplayEngine.Listener) java.lang.reflect.Proxy.newProxyInstance(
        ReplayEngine.Listener.class.getClassLoader(), new Class<?>[]{ReplayEngine.Listener.class}, (p,m,a) -> null);
    var release = new CountDownLatch(1);
    try (var engine = new ReplayEngine(listener)) {
      var consumer = captureExecutor(engine);
      long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
      long death = start + ReplayFixture.DEATH;
      for (int t = 0; t < ReplayFixture.DEATH; t += 20) {
        var sample = ReplayFixture.sample(t, 243);
        sample.rich = true;
        assertTrue(engine.observe(start + t, sample));
        if (t % 1000 == 0) drain(consumer);
      }
      drain(consumer);
      var blocked = new CountDownLatch(1);
      consumer.execute(() -> {
        blocked.countDown();
        try { release.await(10, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
      });
      assertTrue(blocked.await(5, TimeUnit.SECONDS));
      for (int i = 0; i < 256; i++) engine.pulse(death - 20);
      var hit = ReplayFixture.sample(ReplayFixture.DEATH - 10, 243);
      hit.rich = true;
      hit.state.hit = new int[]{0, 1};
      for (int i = 256; i < 768; i++) assertTrue(engine.observe(death - 10, hit));
      var ack = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
      var marker = ReplayFixture.sample(ReplayFixture.DEATH, 243);
      marker.rich = true;
      assertTrue(engine.observe(death, marker, null, ack::add));
      assertTrue(engine.confirm(death, death, ack::add));
      assertEquals(770, engine.captureMetrics().depth);
      release.countDown();
      drain(consumer);
      assertEquals(Boolean.TRUE, ack.poll(5, TimeUnit.SECONDS));
      assertEquals(Boolean.TRUE, ack.poll(5, TimeUnit.SECONDS));
      assertEquals(0, engine.captureMetrics().depth);
      for (int t = ReplayFixture.DEATH + 20; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 20) {
        var sample = ReplayFixture.sample(t, 243);
        sample.rich = true;
        assertTrue(engine.observe(start + t, sample));
        if (t % 1000 == 0) drain(consumer);
      }
      drain(consumer);
      drain(executor(engine, "worker"));
      var entries = engine.visibleDeaths();
      assertEquals(1, entries.size());
      var clip = ReplayCodec.decode(entries.get(0).data);
      assertTrue(clip.frames.stream().anyMatch(f -> f.time < clip.eventTime() && f.state.shot != null));
    } finally { release.countDown(); }
  }

  @Test public void pendingFinalizerCannotPublishAcrossLogout() throws Exception {
    var listener = (ReplayEngine.Listener) java.lang.reflect.Proxy.newProxyInstance(
        ReplayEngine.Listener.class.getClassLoader(), new Class<?>[]{ReplayEngine.Listener.class}, (p,m,a) -> null);
    var release = new CountDownLatch(1);
    try (var engine = new ReplayEngine(listener)) {
      var worker = executor(engine, "worker");
      var blocked = new CountDownLatch(1);
      worker.execute(() -> {
        blocked.countDown();
        try { release.await(10, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
      });
      assertTrue(blocked.await(5, TimeUnit.SECONDS));
      var consumer = captureExecutor(engine);
      long start = KillCamRuntime.now() - ReplayFixture.DEATH - ReplayClip.AFTER;
      for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
        var sample = ReplayFixture.sample(t, 243);
        sample.rich = true;
        assertTrue(engine.observe(start + t, sample));
        if (sample.death) assertTrue(engine.confirm(start + t, start + t));
      }
      drain(consumer);
      assertEquals(1, engine.captureMetrics().confirmed);
      assertTrue(engine.visibleDeaths().isEmpty());
      engine.clear();
      release.countDown();
      drain(worker);
      drain(consumer);
      assertTrue(engine.visibleDeaths().isEmpty());
      assertTrue(engine.captureMetrics().stale > 0);
    } finally { release.countDown(); }
  }

  @Test public void recorderSeparatesStoredCombatFromCapDrop() {
    var recorder = new ReplayRecorder();
    var hit = ReplayFixture.sample(0, 243);
    hit.state.hit = new int[]{0, 1};
    for (int i = 0; i < ReplayClip.MAX_FRAMES - 1; i++)
      assertTrue(recorder.append(hit.at(i)).stored);
    assertFalse(recorder.append(hit.at(ReplayClip.MAX_FRAMES)).stored);
  }

  @Test public void actualRecorderAckCanDifferFromQueueAdmission() throws Exception {
    var acknowledgements = new java.util.concurrent.LinkedBlockingQueue<Boolean>();
    var listener = (ReplayEngine.Listener) java.lang.reflect.Proxy.newProxyInstance(
        ReplayEngine.Listener.class.getClassLoader(), new Class<?>[]{ReplayEngine.Listener.class}, (p,m,a) -> null);
    try (var engine = new ReplayEngine(listener)) {
      long marker = KillCamRuntime.now();
      assertTrue(engine.confirm(marker, marker, acknowledgements::add));
      assertEquals(Boolean.FALSE, acknowledgements.poll(5, TimeUnit.SECONDS));
      var sample = ReplayFixture.sample(ReplayFixture.DEATH, 243);
      assertTrue(engine.observe(marker, sample, null, acknowledgements::add));
      assertEquals(Boolean.TRUE, acknowledgements.poll(5, TimeUnit.SECONDS));
      assertTrue(engine.confirm(marker, marker, acknowledgements::add));
      assertEquals(Boolean.TRUE, acknowledgements.poll(5, TimeUnit.SECONDS));
      var stats = engine.captureMetrics();
      assertEquals(1, stats.confirmRejected);
      assertEquals(1, stats.confirmed);
      assertEquals(1, stats.marked);
    }
  }
}
