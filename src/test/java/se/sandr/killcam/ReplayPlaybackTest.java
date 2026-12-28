package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.concurrent.TimeUnit;
import javax.swing.JPanel;
import org.junit.Test;
import se.sandr.killcam.ReplayPairPlaybackTest.Viewer;
import se.sandr.killcam.ReplayRaster.Pass;

public class ReplayPlaybackTest {
  @Test public void cameraGesturesAndPauseKeepTheHalfMillisecond() {
    var clip = recording(true);
    var scene = new ReplayScene(clip);
    var play = new ReplayPlayback(clip, 0);
    play.control('v', REPLAY_3D, 0, scene, 0);
    play.control('s', 0, 0, scene, 0);
    for (int t = 1; t <= 1000; t++) {
      play.control("omzr".charAt(t % 4), 1, 1, scene, t);
      assertEquals(t / 2, play.time(t));
    }
    play.control('p', 0, 0, scene, 1001);
    assertEquals(500, play.time(2001));
    play.control('p', 0, 0, scene, 2001);
    assertEquals(501, play.time(2002));
    play.control('s', 0, 0, scene, 2003);
    play.control('s', 0, 0, scene, 2013);
    play.control('s', 0, 0, scene, 2023);
    assertEquals(532, play.time(2024));
  }

  @Test public void finalFrameGetsTimeAfterRenderingEvenWithAnotherReplayQueued() {
    var clip = recording(true);
    for (boolean demo : new boolean[]{true, false}) {
      clip.test = demo;
      var play = new ReplayPlayback(clip, 0);
      play.advance(clip.duration);
      long rendered = clip.duration + 510;
      play.finalFrameRendered(rendered);
      assertFalse(play.expired(rendered + 199, true));
      assertTrue(play.expired(rendered + 200, true));
      assertEquals(!demo, play.expired(rendered + 200));
      assertTrue(play.expired(rendered + 3000));
      play.control('p', 0, 0, null, rendered + 3010);
      assertEquals(0, play.time(rendered + 3010));
      assertFalse(play.expired(rendered + 7000));
    }
  }

  private static void frame(ReplayWindow window, ReplayRaster source, Pass pass, int time, boolean playing) {
    source.alternate = pass == Pass.COMPANION;
    source.pass = pass;
    source.header.clear().putInt(1).put((byte)(playing ? 5 : 4)).put((byte)2).putShort((short)time).putInt(0);
    window.frame(source.header.array(), source);
  }

  private static void pressPlay(ReplayWindow window) {
    var button = new JPanel();
    var bounds = window.getBounds();
    int x = bounds.x + 20, y = bounds.y + bounds.height - 18;
    window.mouseMoved(new MouseEvent(button, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, 0));
    assertTrue(window.mousePressed(new MouseEvent(button, MouseEvent.MOUSE_PRESSED, 0, 0, x, y, 1, false, 1)).isConsumed());
    assertTrue(window.mouseReleased(new MouseEvent(button, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, 1)).isConsumed());
  }

  @Test public void rapidPauseAndResumeBeforeNextFrameRestoresSound() {
    var clip = recording(true);
    var play = new ReplayPlayback(clip, 0);
    var window = new ReplayWindow(() -> new Dimension(765, 503), null, p -> {}, a -> {},
        (id, op, a, b) -> play.control(op, a, b, null, 7900), ReplayWindowFadeTest.settledClock());
    var g = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB).createGraphics();
    try {
      window.open(1, clip);
      var raster = new ReplayRaster();
      frame(window, raster, Pass.SINGLE, 7900, true);
      window.getBounds().setSize(window.render(g));
      pressPlay(window);
      assertFalse(play.playing);
      pressPlay(window);
      assertTrue(play.playing);
      frame(window, raster, Pass.SINGLE, play.time(8000), true);
      window.render(g);
      var cue = window.effects().poll(KillCamRuntime.now());
      assertNotNull(cue);
      assertEquals(11, cue.v[0]);
      assertNull(window.effects().poll(KillCamRuntime.now()));
    } finally {
      g.dispose();
      window.close();
    }
  }

  @Test public void splitSkipsEarlierSoundsRetainsBoundaryAndRestoresSoloStart() {
    try (var viewer = new Viewer()) {
      var first = recording(true);
      var other = recording(false);
      other.availableFrom = 8100;
      other.frames.removeIf(f -> f.time < 8100);
      first.pov.rows(PovTrack.SOUND).add(new PovTrack.Row(8100, new int[]{12, 0, 0, -1}));
      viewer.window.open(1, first);
      viewer.window.perspective(1, other);
      var raster = new ReplayRaster();
      var sound = viewer.window.effects();
      frame(viewer.window, raster, Pass.SINGLE, 6000, true);
      viewer.paint();
      for (int i = 0; i < 2; i++) {
        frame(viewer.window, raster, Pass.COMPANION, 8120, true);
        frame(viewer.window, raster, Pass.FOCUS, 8120, true);
        assertNull("Wait for the focused pane to be painted", sound.poll(KillCamRuntime.now()));
        viewer.paint();
        assertSame(sound, viewer.window.effects());
        if (i == 0) assertEquals(12, sound.poll(KillCamRuntime.now()).v[0]);
        assertNull(sound.poll(KillCamRuntime.now()));
        frame(viewer.window, raster, Pass.SINGLE, 8120, true);
        viewer.paint();
      }
      sound.control('t', 8000, true, 8120);
      sound.control('p', 0, false, 8000);
      sound.present(8001, true, 0);
      assertEquals(11, sound.poll(0).v[0]);
    }
  }

  @Test public void clampingTheTailDoesNotDispatchAnUnpaintedCueOrLoseTheLongerTrack() {
    var clip = recording(true);
    var clock = new ReplayPlayback(clip, 0);
    var sound = new ReplayEffects.Timeline(clip);
    sound.present(7900, true, 0);
    sound.range(0, 8000);
    assertNull(sound.poll(0));
    sound.present(8000, false, 1);
    assertEquals(11, sound.poll(1).v[0]);
    assertNull(sound.poll(1));
    sound.range(0, clip.duration);
    sound.present(8400, true, 2);
    sound.range(0, 8000);
    assertNull(sound.poll(2));
    clock.switchRecording(0, 10300, 10100);
    clock.advance(10300);
    assertTrue(clock.finished);
    clock.switchRecording(clip, 10400);
    assertFalse(clock.finished);
    assertEquals(10300, clock.time(11500));
    clock.control('p', 0, 0, null, 11500);
    assertEquals(13000, clock.time(14200));
  }

  @Test public void onlyInterruptedModernRecordingsShortenTheClock() {
    var clip = recording(false);
    clip.frames.removeIf(f -> f.time > 13900);
    assertEquals(14000, clip.availableUntil());
    clip.frames.removeIf(f -> f.time > 10300);
    assertEquals(10300, new ReplayPlayback(clip, 0).duration);
    assertEquals(14000, clip.duration);
    clip.rich = false;
    assertEquals(14000, clip.availableUntil());
  }

  @Test public void aLateCameraAndItsAudioRemainReachableAfterTheLastPose() throws Exception {
    for (boolean modern : new boolean[]{true, false}) {
      var c = recording(false);
      if (!modern) {
        var pov = c.pov;
        c = ReplayCodec.previousWindow(c);
        c.pov = pov;
      }
      c.frames.removeIf(f -> f.time > (modern ? 13600 : 11000));
      c.pov.rows(PovTrack.CAM).add(new PovTrack.Row(13940, PovFixedTest.eye().clone()));
      c.pov.rows(PovTrack.SOUND).add(new PovTrack.Row(13980, new int[]{112, 0, 0, -1}));
      byte[] base = ReplayCodec.encodePrivate(c);
      var restored = ReplayCodec.decode(base);
      restored.pov = PovTrack.playable(c.pov.encode(base), base);
      var clock = new ReplayPlayback(restored, 0);
      clock.control('t', 13980, 0, null, 0);
      assertEquals(13980, clock.time(0));
      assertEquals(14000, clock.duration);
      var sounds = new ReplayEffects.Timeline(restored, 13940);
      sounds.present(13940, true, 0);
      assertNull(sounds.poll(0));
      sounds.present(13980, true, 40);
      assertEquals(112, sounds.poll(40).v[0]);
    }
  }

  @Test public void ordinaryTailJitterDoesNotHideTheLastRecordedInterfaceOrWorldChange() {
    var c = recording(false);
    c.frames.removeIf(f -> f.time > 10300);
    c.pov.rows(PovTrack.CAM).add(new PovTrack.Row(10800, PovFixedTest.eye().clone()));
    assertEquals(10800, c.availableUntil());
    c.pov.rows(PovTrack.SOUND).add(new PovTrack.Row(11000, new int[]{112, 0, 0, -1}));
    assertEquals(11000, c.availableUntil());
    c.crowd.frames.add(new ReplayCrowd.Frame(11800, new ReplayCrowd.Member[0]));
    assertEquals(11800, c.availableUntil());
    c.overheads.add(new ReplayClip.Overheads(12100, ReplayFixture.sample(0, 243).overheads));
    assertEquals(12100, c.availableUntil());
    c.levels.observe(12800, Replay12Test.stats(10,80,1700));
    assertEquals(12800, c.availableUntil());
    c.loot.drops.add(new ReplayLoot.Drop(1, 4151, 1, 12900, c.duration + 1));
    assertEquals(12900, c.availableUntil());
    c.loot.drops.get(0).end = 13100;
    assertEquals(13100, c.availableUntil());
  }

  @Test public void restartingBeforeTheSoughtEndFrameIsPaintedDoesNotSoundTheEnd() {
    var clip = recording(true);
    clip.pov.rows(PovTrack.SOUND).add(new PovTrack.Row(clip.duration, new int[]{123, 0, 0, -1}));
    var sound = new ReplayEffects.Timeline(clip);
    sound.present(7900, true, 0);
    sound.control('t', clip.duration, true, 7900);
    sound.control('p', 0, false, clip.duration);
    sound.present(clip.duration, false, 1);
    assertNull(sound.poll(1));
    sound.present(25, true, 2);
    assertNull(sound.poll(2));
    sound.present(8000, true, 3);
    assertEquals(11, sound.poll(3).v[0]);
  }

  @Test public void naturalFinishShowsAndSoundsLastFrameOnceThenCloses() throws Exception {
    try (var viewer = new Viewer()) {
      var clip = recording(true);
      clip.pov.rows(PovTrack.SOUND).add(new PovTrack.Row(clip.duration, new int[]{123, 0, 0, -1}));
      viewer.engine.playHistoryDeath(entry(clip, 3000), 243);
      int id = viewer.await(false, 5, -1).id;
      viewer.engine.control(id, 't', clip.duration - 1, 0);
      viewer.await(false, 4, clip.duration - 1);
      viewer.paint();
      var sound = viewer.window.effects();
      pressPlay(viewer.window);
      viewer.await(false, 4, clip.duration);
      viewer.paint();
      var cue = sound.poll(KillCamRuntime.now());
      assertNotNull(cue);
      assertEquals(123, cue.v[0]);
      viewer.paint();
      assertNull(sound.poll(KillCamRuntime.now()));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
      while (viewer.window.effects() != null && System.nanoTime() < deadline)
        viewer.frames.poll(20, TimeUnit.MILLISECONDS);
      assertNull(viewer.window.effects());
    }
  }
}
