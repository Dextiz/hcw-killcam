package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.recording;

import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JPanel;
import org.junit.After;
import org.junit.Test;

public class ReplayAudioClockTest {
  private final ReplayClip clip = recording(true);
  private final ReplayPlayback playback = new ReplayPlayback(clip, 0);
  private final ReplayRaster raster = new ReplayRaster();
  private final BufferedImage screen = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
  private final JPanel control = new JPanel();
  private final ReplayBar bar = ReplayVolumeTest.wideBar(765, 503);
  private int now;
  private ReplayEngine engine;
  private final ReplayWindow window = new ReplayWindow(() -> new Dimension(765, 503), null,
      p -> {}, a -> {}, (id, op, a, b) -> {
        if (engine == null) playback.control(op, a, b, null, now);
        else engine.control(id, op, a, b);
      },
      ReplayWindowFadeTest.settledClock());

  public ReplayAudioClockTest() {
    var sounds = clip.pov.rows(PovTrack.SOUND);
    sounds.add(0, new PovTrack.Row(100, new int[]{10, 0, 0, -1}));
    sounds.add(new PovTrack.Row(clip.duration, new int[]{12, 0, 0, -1}));
    window.open(1, clip);
    frame(500);
    paint();
    assertNull(poll());
  }

  @After public void close() { window.close(); }

  private void frame(int t) {
    now = t;
    playback.advance(now);
    raster.header.clear().putInt(1).put((byte)(playback.playing ? 5 : 4)).put((byte)2)
        .putShort((short)playback.time(now)).putInt(0);
    window.frame(raster.header.array(), raster);
  }

  private void paint() {
    var g = screen.createGraphics();
    try {
      g.translate(window.getBounds().x, window.getBounds().y);
      window.getBounds().setSize(window.render(g));
    } finally { g.dispose(); }
  }

  private PovTrack.Row poll() { return window.effects().poll(KillCamRuntime.now()); }

  private void expectCue(int id) {
    var cue = poll();
    assertNotNull("Missing sound " + id, cue);
    assertEquals(id, cue.v[0]);
  }

  private void click(int offset) {
    var box = window.getBounds();
    int x = box.x + offset, y = box.y + box.height - 18;
    window.mouseMoved(new MouseEvent(control, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, 0));
    assertTrue(window.mousePressed(new MouseEvent(control, MouseEvent.MOUSE_PRESSED, 0, 0, x, y, 1, false, 1)).isConsumed());
    assertTrue(window.mouseReleased(new MouseEvent(control, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, 1)).isConsumed());
  }

  private void seek(int target) {
    click(bar.trackStart + bar.offset(target, clip.duration));
    assertFalse(playback.playing);
    assertEquals(target, playback.time(now), Math.ceil(clip.duration / (2.0 * bar.trackWidth)));
  }

  @Test public void oldPausedFrameCannotRewindAnotherSeek() {
    seek(7980);
    frame(520);
    seek(8080);
    paint();
    frame(540);
    paint();
    click(20);
    frame(560);
    paint();
    assertTrue(playback.playing);
    assertNull("Skipped cue at 8000 must stay skipped", poll());
  }

  @Test public void restartingAfterAnUnpaintedNaturalFinishKeepsSound() {
    seek(13980);
    frame(520);
    paint();
    click(20);
    frame(560);
    assertTrue(playback.finished);
    click(20);
    assertTrue(playback.playing);
    frame(660);
    paint();
    expectCue(10);
    frame(8560);
    paint();
    expectCue(11);
    assertNull(poll());
  }

  @Test public void unpaintedEndSeekCannotSoundOnResumeAtAnEarlierTime() {
    seek(clip.duration);
    frame(520);
    seek(7000);
    click(20);
    paint();
    assertNull("The old paused frame is not a natural finish", poll());
    frame(1520);
    paint();
    expectCue(11);
  }

  @Test public void toggleHandledAfterTheEndFollowsTheRestartedClock() {
    frame(13980);
    paint();
    assertNull(poll());
    now = 14005;
    click(20);
    assertEquals(0, playback.time(now));
    frame(14105);
    paint();
    expectCue(10);
  }

  @Test public void inFlightEndCannotSoundAfterAnotherSeekAndPlay() throws Exception {
    var ready = new CountDownLatch(1);
    var renderingEnd = new CountDownLatch(1);
    var deliver = new CountDownLatch(1);
    var painted = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    engine = new ReplayEngine(new ReplayEngine.Listener() {
      public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip c) {
        ReplayFixture.loadPlayer(assets);
        assertTrue(assets.ready());
      }
      public void open(int id, ReplayClip c, boolean cached) { window.open(id, c); }
      public void frame(ReplayRaster r) {
        boolean last = r.header.getShort(6) == clip.duration;
        if (last) {
          renderingEnd.countDown();
          await(deliver);
        }
        window.frame(r.header.array(), r);
        ready.countDown();
        if (last) {
          painted.countDown();
          await(resume);
        }
      }
      public void end() { window.end(); }
      public void death() {}
      public void notice(String notice) { fail(notice); }
    });
    try {
      engine.playHistoryDeath(ReplayPairTest.entry(clip, 3000), 243);
      assertTrue(ready.await(5, TimeUnit.SECONDS));
      paint();
      click(bar.trackStart + bar.trackWidth);
      assertTrue(renderingEnd.await(5, TimeUnit.SECONDS));
      click(bar.trackStart + bar.trackWidth / 2);
      click(20);
      deliver.countDown();
      assertTrue(painted.await(5, TimeUnit.SECONDS));
      paint();
      assertNull("A frame from before the commands cannot play the end cue", poll());
    } finally {
      deliver.countDown();
      resume.countDown();
      engine.close();
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting for the overlay");
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }
}
