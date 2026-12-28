package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.KillCamConfig.ReplayStyle.*;
import static se.sandr.killcam.ReplayPlayback.*;

import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class ReplayStyleTest {
  @Test
  public void realViewDiscardsCameraGesturesWithoutChangingTheClock() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    var scene = new ReplayScene(clip);
    var play = new ReplayPlayback(clip, 0);
    play.control('v', REPLAY_3D, 0, scene, 0);
    play.control('o', 35, 14, scene, 0);
    var saved = play.camera;
    float yaw = saved.yaw;
    assertNotEquals(PovFixedTest.eye()[3] / 8f, yaw, 0);
    play.control('v', REAL_VIEW, 0, scene, 0);
    play.control('s', 0, 0, scene, 0);
    char[] gestures = {'o', 'm', 'z', 'r'};
    for (int tick = 1; tick <= 101; tick++) {
      assertFalse(play.control(gestures[tick % gestures.length], 10, 25, scene, tick));
      assertNull(play.camera);
      assertTrue(play.playing);
      assertEquals(tick / 2, play.time(tick));
    }
    play.control('v', REPLAY_3D, 0, scene, 102);
    assertNotSame(saved, play.camera);
    assertEquals(yaw, saved.yaw, 0);
    assertEquals(PovFixedTest.eye()[3] / 8f, play.camera.yaw, 0);
    play.control('v', REAL_VIEW, 0, scene, 102);
    play.control('t', 7500, 0, scene, 102);
    for (char op : gestures) assertFalse(play.control(op, 50, 5, scene, 200));
    assertFalse(play.playing);
    assertEquals(7500, play.time(1000));
    assertNull(play.camera);
    play.control('p', 0, 0, scene, 1000);
    play.advance(40000);
    for (char op : gestures) play.control(op, 50, 5, scene, 41000);
    assertTrue(play.expired(43000));
  }

  @Test
  public void clicking3dUsesThePresentedSampleAndItsInterpolatedAngleNotTheWorkerClock() {
    var clip = ReplayFixture.clip(243);
    clip.pov = new PovTrack();
    int[] a = PovFixedTest.eye(), b = a.clone(), c = a.clone();
    a[3] = 16320; a[4] = 2400;
    b[3] = 64; b[4] = 3200;
    c[3] = 4096; c[4] = 3072;
    clip.pov.rows(PovTrack.CAM).add(new PovTrack.Row(2000, a));
    clip.pov.rows(PovTrack.CAM).add(new PovTrack.Row(2040, b));
    clip.pov.rows(PovTrack.CAM).add(new PovTrack.Row(4000, c));
    clip.pov.rows(PovTrack.CAM).add(new PovTrack.Row(4500, PovTrack.NONE));
    var scene = new ReplayScene(clip);
    var play = new ReplayPlayback(clip, 0);
    assertTrue(play.control('v', REPLAY_3D, 2020, scene, 5000));
    assertEquals(0, play.camera.yaw, 0);
    assertEquals(350, play.camera.pitch, 0);
    assertEquals(5000, play.time(5000));
    assertTrue(play.playing);
    assertTrue(play.control('o', 35, 10, scene, 5100));
    Camera manuallyMoved = play.camera;
    assertFalse(play.control('v', REPLAY_3D, 4000, scene, 5200));
    assertSame(manuallyMoved, play.camera);
    assertTrue(play.control('v', REAL_VIEW, 4000, scene, 5300));
    assertTrue(play.control('v', REPLAY_3D, 4000, scene, 5400));
    assertNotSame(manuallyMoved, play.camera);
    assertEquals(512, play.camera.yaw, 0);
    assertEquals(384, play.camera.pitch, 0);
    assertEquals(5400, play.time(5400));
    Camera last = play.camera;
    play.control('v', REAL_VIEW, 4100, scene, 5500);
    play.control('v', REPLAY_3D, 4600, scene, 5600);
    assertSame(last, play.camera);
    assertEquals(5600, play.time(5600));
    assertNull(PovProjection.manual(clip, 1000));
    assertNull(PovProjection.manual(clip, 4600));
  }

  @Test
  public void cameraCommandsRespectEachStyleAndKeepThePausedTimeline() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    var scene = new ReplayScene(clip);
    var play = new ReplayPlayback(clip, 0);
    play.control('s', 0, 0, scene, 0);
    play.control('t', 7500, 0, scene, 20);
    assertTrue(play.applyStyle(REAL_VIEW_ONLY));
    for (char op : new char[] {'o', 'z', 'm', 'r', 'v'}) {
      play.control(op, REPLAY_3D, 81, scene, 50);
      assertNull(play.camera);
    }
    assertTrue(play.applyStyle(REPLAY_3D_ONLY));
    assertNotNull(play.camera);
    play.control('v', REAL_VIEW, 0, scene, 100);
    play.control('v', 0, 0, scene, 120);
    assertNotNull(play.camera);
    play.control('z', -1, 0, scene, 150);
    Camera orbit = play.camera;
    assertTrue(play.applyStyle(REAL_VIEW_ONLY));
    assertNull(play.camera);
    assertTrue(play.applyStyle(REPLAY_3D_ONLY));
    assertSame(orbit, play.camera);
    play.control('r', 0, 0, scene, 180);
    assertNotNull(play.camera);
    assertNotSame(orbit, play.camera);
    assertEquals(ReplayClip.standardCamera()[2], play.camera.distance, .01);
    assertTrue(play.applyStyle(BOTH));
    assertNotNull(play.camera);
    play.control('v', REAL_VIEW, 0, scene, 210);
    assertNull(play.camera);
    assertFalse(play.playing);
    assertEquals(1, play.speed);
    assertEquals(7500, play.time(6200));
  }

  @Test
  public void missingCameraAlwaysAllowsLegacy3dAndNeverInventsARealView() {
    for (var style : KillCamConfig.ReplayStyle.values()) {
      var clip = ReplayFixture.clip(243);
      for (PovTrack track : new PovTrack[] {null, new PovTrack()}) {
        clip.pov = track;
        assertFalse(clip.hasRealView());
        var scene = new ReplayScene(clip);
        var play = new ReplayPlayback(clip, 0);
        play.applyStyle(style);
        play.control('o', 45, 30, scene, 30);
        assertNotNull(play.camera);
        Camera camera = play.camera;
        play.control('v', REAL_VIEW, 0, scene, 60);
        assertSame(camera, play.camera);
      }
    }
  }

  @Test
  public void firstAndPausedFramesFollowTheSettingWithoutReopening() throws Exception {
    var clip = ReplayFixture.clip(243);
    byte[] data = ReplayCodec.encode(clip);
    byte[] original = data.clone();
    long now = KillCamRuntime.now();
    var death = new RecentDeaths.Death(UUID.randomUUID(), clip, data, now, now + 60000, true);
    death.localPov = PovFixedTest.tape().encode(data);
    var mode = new AtomicReference<>(REPLAY_3D_ONLY);
    var window =
        new ReplayWindow(
            () -> new java.awt.Dimension(765, 503), null, p -> {}, a -> {}, (i, c, a, b) -> {}, ReplayWindowFadeTest.settledClock());
    var runtime = new KillCamRuntime();
    var config =
        new KillCamConfig() {
          @Override
          public ReplayStyle replayStyle() {
            return mode.get();
          }
        };
    var configField = KillCamRuntime.class.getDeclaredField("config");
    configField.setAccessible(true);
    configField.set(runtime, config);
    var windowField = KillCamRuntime.class.getDeclaredField("window");
    windowField.setAccessible(true);
    windowField.set(runtime, window);
    var event = new net.runelite.client.events.ConfigChanged();
    event.setKey(KillCamConfig.REPLAY_STYLE_KEY);
    event.setGroup("anotherPlugin");
    runtime.onConfigChanged(event);
    assertEquals(BOTH, window.replayStyle());
    event.setGroup(KillCamRuntime.CONFIG_GROUP);
    runtime.onConfigChanged(event);
    assertEquals(REPLAY_3D_ONLY, window.replayStyle());
    var frames = new LinkedBlockingQueue<byte[]>();
    var listener =
        new PackedFrames.Listener() {
          public KillCamConfig.ReplayStyle replayStyle() {
            return window.replayStyle();
          }

          public void loadAssets(ReplayEngine.Assets assets, CacheRequest r, ReplayClip c) {
            ReplayFixture.loadPlayer(assets);
            assets.ready();
          }

          public void open(int id, ReplayClip c, boolean cached) {}

          public void frame(byte[] bytes) {
            frames.add(java.util.Arrays.copyOf(bytes, 12));
          }

          public void frame(ReplayRaster raster) {
            frame(raster.header.array());
          }

          public void end() {}

          public void death() {}

          public void notice(String notice) {}
        };
    try (var engine = new ReplayEngine(listener, true)) {
      engine.setClientRevision(243);
      engine.playHistoryDeath(death, 243);
      byte[] first = frames.poll(5, TimeUnit.SECONDS);
      assertNotNull(first);
      assertEquals(2, first[4] & 6);
      int id = ByteBuffer.wrap(first).getInt();
      engine.control(id, 't', 7520, 0);
      byte[] paused;
      do {
        paused = frames.poll(3, TimeUnit.SECONDS);
        assertNotNull(paused);
      } while ((paused[4] & 1) != 0);
      for (var style : new KillCamConfig.ReplayStyle[] {REAL_VIEW_ONLY, BOTH, REPLAY_3D_ONLY}) {
        mode.set(style);
        runtime.onConfigChanged(event);
        byte[] next = frames.poll(3, TimeUnit.SECONDS);
        assertNotNull(next);
        assertEquals(id, ByteBuffer.wrap(next).getInt());
        assertEquals(7520, ByteBuffer.wrap(next).getShort(6));
        assertEquals(style == REPLAY_3D_ONLY ? 2 : 4, next[4] & 7);
      }
      assertArrayEquals(original, death.data);
      assertArrayEquals(PovFixedTest.tape().encode(data), death.localPov);
    }
  }
}
