package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JPanel;
import org.junit.Test;
import se.sandr.killcam.KillCamConfig.ReplayStyle;
import se.sandr.killcam.RecentDeaths.Death;

public class ReplayPairPlaybackTest {
  private static final long WAIT = 5;

  static final class Frame {
    final int id, flags, time, hp;
    final boolean other, split;
    Frame(ReplayRaster r) {
      id = r.header.getInt(0);
      flags = r.header.get(4);
      time = r.header.getShort(6);
      hp = r.header.getShort(8);
      other = r.alternate;
      split = r.pass != ReplayRaster.Pass.SINGLE;
    }
  }

  static final class Viewer implements ReplayEngine.Listener, AutoCloseable {
    final LinkedBlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<Frame> companions = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<ReplayClip> paired = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<Consumer<Death>> requests = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<String> notices = new LinkedBlockingQueue<>();
    final AtomicInteger alerts = new AtomicInteger(), opens = new AtomicInteger(), links = new AtomicInteger();
    final List<Integer> commands = new ArrayList<>();
    final JPanel canvas = new JPanel();
    final Dimension size = new Dimension(765, 503);
    final ReplayWindow window;
    final ReplayEngine engine;
    volatile BooleanSupplier current;
    volatile boolean noSecondModel;
    volatile boolean failSecondAllocation, failSecondLoad, failSplit;
    volatile boolean failAlternateFrame;
    volatile ReplayHistoryPanel history;

    Viewer() {
      window = new ReplayWindow(() -> size, null, p -> {}, n -> {}, this::send, ReplayWindowFadeTest.settledClock());
      engine = new ReplayEngine(this);
    }

    private void send(int id, char op, int a, int b) {
      if (op == 'v') commands.add(a);
      engine.control(id, op, a, b);
    }

    public ReplayStyle replayStyle() { return window.replayStyle(); }
    public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
      if (failSecondLoad && opens.get() > 0) throw new OutOfMemoryError("Synthetic camera loader");
      if (failSecondAllocation && opens.get() > 0) {
        assets.exhausted();
        return;
      }
      if (!noSecondModel || opens.get() == 0) ReplayFixture.loadPlayer(assets);
      assertTrue(assets.ready());
    }
    public void open(int id, ReplayClip clip, boolean cached) {
      opens.incrementAndGet();
      window.open(id, clip);
    }
    public void perspective(int id, ReplayClip clip) {
      window.perspective(id, clip);
      if (clip != null) paired.add(clip);
    }
    public void findPerspective(Death primary, BooleanSupplier valid, Consumer<Death> result) {
      current = valid;
      if (history != null) javax.swing.SwingUtilities.invokeLater(() -> history.findPerspective(primary, valid, result));
      else requests.add(result);
    }
    public void frame(ReplayRaster r) {
      if (failAlternateFrame && r.alternate) throw new IllegalStateException("Synthetic secondary frame");
      window.frame(r.header.array(), r);
      if (r.pass == ReplayRaster.Pass.COMPANION) {
        if (failSplit) throw new OutOfMemoryError("Synthetic companion allocation");
        companions.add(new Frame(r));
      } else frames.add(new Frame(r));
    }
    public void newDeath(Death death) { links.incrementAndGet(); }
    public void received(Death death) {
      if (history != null) javax.swing.SwingUtilities.invokeLater(() -> history.received(death));
    }
    public void end() { window.end(); }
    public void death() { alerts.incrementAndGet(); }
    public void notice(String notice) { notices.add(notice); }
    public void close() {
      engine.close();
      window.close();
      assertTrue(notices.toString(), notices.isEmpty());
    }

    Frame await(boolean other, int flags, int time) throws Exception {
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
      while (true) {
        Frame f = frames.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
        assertNotNull("Expected camera other=" + other + ", flags=" + flags + ", time=" + time
            + ", opened=" + opens + ", received=" + engine.hasRecentDeaths()
            + ", visible=" + engine.visibleDeaths().size() + ", notices=" + notices, f);
        if (f.other == other && f.flags == flags && (time < 0 || time == f.time)) return f;
      }
    }

    BufferedImage paint() {
      var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      try {
        g.translate(window.getBounds().x, window.getBounds().y);
        window.getBounds().setSize(window.render(g));
        return image;
      } finally { g.dispose(); }
    }

    MouseEvent event(int type, int x, int button) {
      return new MouseEvent(canvas, type, 0, 0, window.getBounds().x + x, window.getBounds().y + 14, 1, false, button);
    }

    void click(int x) {
      paint();
      window.mouseMoved(event(MouseEvent.MOUSE_MOVED, x, 0));
      paint();
      assertTrue(window.mousePressed(event(MouseEvent.MOUSE_PRESSED, x, 1)).isConsumed());
      assertTrue(window.mouseReleased(event(MouseEvent.MOUSE_RELEASED, x, 1)).isConsumed());
      assertTrue(window.mouseClicked(event(MouseEvent.MOUSE_CLICKED, x, 1)).isConsumed());
    }
  }

  @Test public void aPausedPrimaryIsRedrawnWhenItsPartnersDetailsArriveAndExpire() throws Exception {
    try (var v = new Viewer()) {
      var first = entry(recording(true), 3000);
      var other = recording(false);
      other.levels.observe(0, Replay12Test.stats(42, 80, 1920));
      var second = entry(other, 3500);
      v.engine.playHistoryDeath(first, 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 6240, 0);
      v.await(false, 4, 6240);
      v.frames.clear();
      var request = v.requests.poll(WAIT, TimeUnit.SECONDS);
      assertNotNull(request);
      request.accept(second);
      assertNotNull(v.paired.poll(WAIT, TimeUnit.SECONDS));
      assertEquals(id, v.await(false, 4, 6240).id);
      v.frames.clear();
      v.engine.filters(0, 0);
      assertEquals(id, v.await(false, 4, 6240).id);
      assertEquals(1, v.opens.get());
      assertTrue(v.commands.isEmpty());
    }
  }

  @Test public void actualTabsSwapTheWholeSceneAndReturnToFreeCameraWithoutReopening() throws Exception {
    for (boolean firstPk : new boolean[]{true, false}) {
      var first = entry(recording(firstPk), 3000);
      var second = entry(recording(!firstPk), 3500);
      try (var v = new Viewer()) {
        v.engine.playHistoryDeath(first, 245);
        int id = v.await(false, 5, -1).id;
        v.engine.control(id, 't', 10_020, 0);
        Frame before = v.await(false, 4, 10_020);
        assertEquals(firstPk ? 42 : 0, before.hp);
        var request = v.requests.poll(WAIT, TimeUnit.SECONDS);
        assertNotNull(request);
        request.accept(second);
        ReplayClip companion = v.paired.poll(WAIT, TimeUnit.SECONDS);
        assertNotNull(companion);
        assertEquals(245, companion.revision);
        assertTrue(companion.publicTrack);
        assertEquals(!firstPk, companion.pkVictim != null);
        v.click(firstPk ? 150 : 50);
        Frame after = v.await(true, 4, 10_020);
        assertEquals(firstPk ? 0 : 42, after.hp);
        assertEquals(id, after.id);
        v.click(260);
        assertEquals(after.hp, v.await(true, 2, 10_020).hp);
        v.click(firstPk ? 50 : 150);
        assertEquals(before.hp, v.await(false, 4, 10_020).hp);
        assertEquals(List.of(firstPk ? DEATH_CAM : PK_CAM, REPLAY_3D, firstPk ? PK_CAM : DEATH_CAM), v.commands);
        assertEquals(1, v.opens.get());
        assertEquals(0, v.alerts.get());
      }
    }
  }

  @Test public void compactTabsFollowFixedAndResizableCamerasWithoutMovingThePlayhead() throws Exception {
    var wide = recording(false);
    var hud = new PovTrack.Buffer();
    hud.put(PovTrack.CAM, 0, PovResizableTest.eye(1416, 800));
    hud.put(PovTrack.LAYOUT, 0, PovResizableTest.geometry(PovLayout.MODERN, 1416, 800, 0));
    wide.pov = hud.take(0, 0);
    try (var v = new Viewer()) {
      v.window.setReplayArea(100);
      v.size.setSize(240, 160);
      v.engine.playHistoryDeath(entry(recording(true), 5000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 10015, 0);
      v.await(false, 4, 10015);
      v.requests.poll(WAIT, TimeUnit.SECONDS).accept(entry(wide, 5050));
      assertNotNull(v.paired.poll(WAIT, TimeUnit.SECONDS));
      v.paint();
      var fixed = v.window.getBounds().getSize();
      v.click(90);
      v.await(true, 4, 10015);
      v.paint();
      var resized = v.window.getBounds().getSize();
      assertTrue(resized.width <= 240 && resized.height <= 160);
      assertTrue(resized.width * fixed.height > fixed.width * resized.height);
      v.click(145);
      v.await(true, 2, 10015);
      v.click(26);
      v.await(false, 4, 10015);
      v.paint();
      assertEquals(fixed, v.window.getBounds().getSize());
      assertEquals(List.of(DEATH_CAM, REPLAY_3D, PK_CAM), v.commands);
    }
  }

  @Test public void swappingAtHalfSpeedKeepsTheFractionAndOnlyClampsMissingLeadIn() {
    var a = recording(true);
    var b = recording(false);
    var clock = new ReplayPlayback(a, 100);
    clock.control('s', 0, 0, new ReplayScene(a), 100);
    clock.switchRecording(b, 191);
    assertEquals(46, clock.time(192));
    assertEquals(1, clock.speed);
    assertTrue(clock.playing);
    b.availableFrom = 900;
    clock.switchRecording(b, 193);
    assertEquals(900, clock.time(193));
    assertEquals(901, clock.time(195));
    clock.switchRecording(a, 195);
    assertEquals(0, clock.start);
    assertEquals(901, clock.time(195));
  }

  @Test public void switchingMovesSoundAndStyleRestrictionsWithTheRecording() throws Exception {
    try (var v = new Viewer()) {
      v.engine.playHistoryDeath(entry(recording(true), 5000), 243);
      int id = v.await(false, 5, -1).id;
      v.engine.control(id, 't', 7800, 0);
      v.await(false, 4, 7800);
      v.requests.poll(WAIT, TimeUnit.SECONDS).accept(entry(recording(false), 6000));
      assertNotNull(v.paired.poll(WAIT, TimeUnit.SECONDS));
      var old = v.window.effects();
      v.window.setReplayStyle(ReplayStyle.REAL_VIEW_ONLY);
      v.click(145);
      v.await(true, 4, 7800);
      var live = v.window.effects();
      assertNotSame(old, live);
      old.present(8000, true, 0);
      assertNull(old.poll(0));
      live.present(8000, true, 0);
      assertEquals(22, live.poll(0).v[0]);
      v.click(360);
      assertEquals(List.of(DEATH_CAM), v.commands);
      v.click(260);
      assertTrue(v.await(true, 4, 7800).split);
      assertSame(live, v.window.effects());
      assertEquals(List.of(DEATH_CAM, SPLIT_SCREEN), v.commands);
      v.window.setReplayStyle(ReplayStyle.REPLAY_3D_ONLY);
      v.await(true, 2, 7800);
      v.engine.control(id, 'v', PK_CAM, 7800);
      v.engine.control(id, 'v', SPLIT_SCREEN, 7800);
      v.engine.control(id, 't', 10_020, 0);
      assertEquals(0, v.await(true, 2, 10_020).hp);
      v.window.setReplayStyle(ReplayStyle.REAL_VIEW_ONLY);
      v.await(true, 4, 10_020);
      v.window.setReplayStyle(ReplayStyle.BOTH);
      v.engine.audience(Set.of("no match"));
      v.await(false, 4, 10_020);
    }
  }

  @Test public void ignoredOrMissingCompanionsDoNotBreakTheFirstReplay() throws Exception {
    var first = entry(recording(true), 3000);
    var second = entry(recording(false), 3500);
    try (var v = new Viewer()) {
      v.noSecondModel = true;
      v.engine.playHistoryDeath(first, 243);
      int id = v.await(false, 5, -1).id;
      var result = v.requests.poll(WAIT, TimeUnit.SECONDS);
      assertNotNull(result);
      result.accept(second);
      v.engine.control(id, 't', 7600, 0);
      v.await(false, 4, 7600);
      v.engine.control(id, 'v', DEATH_CAM, 7600);
      v.engine.control(id, 'v', REPLAY_3D, 7600);
      v.await(false, 2, 7600);
      assertTrue(v.paired.isEmpty());
      v.engine.control(id, 'x', 0, 0);
      v.noSecondModel = false;
      v.engine.playHistoryDeath(first, 243);
      assertNotEquals(id, v.await(false, 5, -1).id);
      result.accept(second);
      assertNull(v.paired.poll(150, TimeUnit.MILLISECONDS));
    }
  }

  @Test public void exhaustedCompanionAssetsCannotClearThePrimaryRaster() throws Exception {
    assertPrimarySurvives(true);
    assertPrimarySurvives(false);
  }

  private void assertPrimarySurvives(boolean duringLoad) throws Exception {
    try (var v = new Viewer()) {
      v.failSecondAllocation = !duringLoad;
      v.failSecondLoad = duringLoad;
      v.engine.playHistoryDeath(entry(recording(true), 5000), 243);
      int id = v.await(false, 5, -1).id;
      v.requests.poll(WAIT, TimeUnit.SECONDS).accept(entry(recording(false), 6000));
      v.engine.control(id, 't', 10020, 0);
      v.await(false, 4, 10020);
      v.engine.control(id, 'v', REPLAY_3D, 10020);
      assertEquals(42, v.await(false, 2, 10020).hp);
      assertTrue(v.paired.isEmpty());
      assertFalse(v.engine.lowOnMemory());
    }
  }
}
