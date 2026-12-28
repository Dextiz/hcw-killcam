package se.sandr.killcam;

import static org.junit.Assert.*;
import java.lang.ref.SoftReference;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class ReplayReclaimTest implements ReplayEngine.Listener {
  private final LinkedBlockingQueue<ReplayEngine.Assets> loads = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<String> notices = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<Integer> timeline = new LinkedBlockingQueue<>();
  private final AtomicLong clock = new AtomicLong();
  private final AtomicInteger opens = new AtomicInteger();
  private volatile int id;
  private volatile AtomicInteger commands;

  public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) { loads.add(assets); }
  public void open(int id, ReplayClip clip, boolean cached) { this.id = id; opens.incrementAndGet(); }
  public void frame(ReplayRaster source) {
    commands = source.pendingClockCommands;
    timeline.add(source.header.getShort(6) & 65535);
  }
  public int replayWidth() { return 800; }
  public void end() {}
  public void death() { fail("Unexpected alert"); }
  public void notice(String notice) { notices.add(notice); }

  private static void reclaim(ReplayEngine engine) throws Exception {
    var field = ReplayEngine.class.getDeclaredField("raster");
    field.setAccessible(true);
    Object holder = field.get(engine);
    var storage = holder.getClass().getDeclaredField("storage");
    storage.setAccessible(true);
    ((SoftReference<?>) storage.get(holder)).clear();
  }

  private ReplayEngine.Assets begin(ReplayEngine engine) throws Exception {
    engine.playDemo(ReplayDemo.first(), 243);
    ReplayEngine.Assets assets = loads.poll(3, TimeUnit.SECONDS);
    assertNotNull(assets);
    return assets;
  }

  private void waitFor(int time) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    while (true) {
      Integer sample = timeline.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      assertNotNull("Missing frame " + time + " " + notices, sample);
      if (sample == time) return;
    }
  }

  @Test public void reclaimWhileLoadingKeepsModelsAndFirstFrame() throws Exception {
    try (var engine = new ReplayEngine(this, false, clock::get)) {
      var assets = begin(engine);
      reclaim(engine);
      assertTrue(assets.canLoad());
      ReplayFixture.loadPlayer(assets);
      assertTrue(assets.ready());
      assertNotNull(timeline.poll(4, TimeUnit.SECONDS));
      assertEquals(1, opens.get());
      assertTrue(notices.isEmpty());
      assertFalse(engine.lowOnMemory());
    }
  }

  @Test public void hotReloadDropsTheActiveSceneAndAnyLateRenderBuffersOnceWorkerStops() throws Exception {
    var engine = new ReplayEngine(this, false, clock::get);
    ReplayEngine.Assets late;
    try (engine) {
      late = begin(engine);
      ReplayFixture.loadPlayer(late);
      assertTrue(late.ready());
      assertNotNull(timeline.poll(4, TimeUnit.SECONDS));
    }
    var field = ReplayEngine.class.getDeclaredField("worker");
    field.setAccessible(true);
    var worker = (java.util.concurrent.ExecutorService) field.get(engine);
    assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS));
    assertFalse(late.active());
    for (String name : new String[]{"raster", "playback", "scene", "pair"}) {
      var state = ReplayEngine.class.getDeclaredField(name);
      state.setAccessible(true);
      assertNull(name, state.get(engine));
    }
  }

  @Test public void pausedReplayRecoversAtTheRequestedTimeWithSameClockAndBacksOffOnPressure() throws Exception {
    try (var engine = new ReplayEngine(this, false, clock::get)) {
      var assets = begin(engine);
      ReplayFixture.loadPlayer(assets);
      assertTrue(assets.ready());
      assertNotNull(timeline.poll(4, TimeUnit.SECONDS));
      engine.control(id, 't', 4312, 0);
      waitFor(4312);
      var originalCommands = commands;
      for (int time : new int[]{5100, 6200}) {
        clock.addAndGet(6000);
        reclaim(engine);
        engine.control(id, 't', time, 0);
        waitFor(time);
        assertSame(originalCommands, commands);
        assertEquals(0, commands.get());
        assertEquals(1, opens.get());
        assertTrue(loads.isEmpty());
        assertTrue(notices.isEmpty());
      }
      reclaim(engine);
      engine.control(id, 't', 6800, 0);
      assertEquals(ReplayEngine.LOW_MEMORY_NOTICE, notices.poll(3, TimeUnit.SECONDS));
      assertTrue(engine.lowOnMemory());
      assertFalse(assets.active());
    }
  }
}
