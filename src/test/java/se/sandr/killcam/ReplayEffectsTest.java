package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Preferences;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.AreaSoundEffectPlayed;
import net.runelite.api.events.SoundEffectPlayed;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ReplayEffectsTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  private final Buffer buffer = new Buffer();
  private final ReplayEffects.Capture input = new ReplayEffects.Capture();
  private final ReplayEffects.Output output = new ReplayEffects.Output();

  private static SoundEffectPlayed sound(int id, int delay) {
    var event = new SoundEffectPlayed(null);
    event.setSoundId(id);
    event.setDelay(delay);
    return event;
  }

  private static AreaSoundEffectPlayed area(int id, int x, int y, int range, int delay) {
    var event = new AreaSoundEffectPlayed(null);
    event.setSoundId(id);
    event.setSceneX(x);
    event.setSceneY(y);
    event.setRange(range);
    event.setDelay(delay);
    return event;
  }

  private void begin() {
    buffer.put(CAM, 0, PovFixedTest.eye());
    input.tick(buffer, 0, 100, 50, 50);
  }

  private ReplayClip withCues(int... times) {
    var clip = ReplayFixture.clip(243);
    clip.availableFrom = 0;
    clip.pov = PovFixedTest.tape();
    int id = 100;
    for (int time : times) clip.pov.rows(SOUND).add(new Row(time, new int[] {id++, 0, 0, -1}));
    return clip;
  }

  @Test
  public void actualDueTickPreservesOrderAndDistanceEvenWhenThePlayerMoves() {
    begin();
    input.area(area(10, 53, 49, 6, 3), 0);
    input.sound(sound(20, 1), 2);
    input.tick(buffer, 20, 101, 50, 50);
    input.sound(sound(30, 0), 25);
    input.sound(sound(30, 0), 25);
    input.tick(buffer, 40, 102, 51, 50);
    assertEquals(3, buffer.take(0, 0).total(SOUND));
    input.tick(buffer, 65, 103, 52, 48);
    var rows = buffer.take(0, 0).rows(SOUND);
    assertEquals(4, rows.size());
    assertEquals(20, rows.get(0).t);
    assertArrayEquals(new int[] {20, 0, 0, -1}, rows.get(0).v);
    assertEquals(25, rows.get(1).t);
    assertEquals(25, rows.get(2).t);
    assertEquals(65, rows.get(3).t);
    assertArrayEquals(new int[] {10, 1, 1, 6}, rows.get(3).v);
  }

  @Test
  public void lateEventsOutsideClipAndPriorSoundsDoNotBecomeInitialState() {
    begin();
    input.sound(sound(11, 0), 10);
    input.sound(sound(12, 2), 20);
    input.tick(buffer, 40, 102, 50, 50);
    input.sound(sound(13, 0), 14020);
    input.sound(sound(14, 0), 14021);
    var rows = buffer.take(20, 20).rows(SOUND);
    assertEquals(2, rows.size());
    assertEquals(20, rows.get(0).t);
    assertEquals(12, rows.get(0).v[0]);
    assertEquals(14000, rows.get(1).t);
    assertEquals(13, rows.get(1).v[0]);
  }

  @Test
  public void filteredPrivateAndExpiredContextsStaySilent() {
    input.sound(sound(3, 0), 1);
    begin();
    var muted = sound(4, 0);
    muted.consume();
    input.sound(muted, 2);
    var hidden = area(5, 44, 55, 7, 0);
    hidden.consume();
    input.area(hidden, 3);
    input.sound(sound(-1, 0), 4);
    input.sound(sound(65535, 0), 5);
    input.area(area(3, 50, 256, 2, 0), 5);
    input.area(area(3, 50, 50, -1, 0), 5);
    input.sound(sound(20, 70000), 7);
    input.sound(sound(44, 1), 8);
    input.suspend();
    input.sound(sound(55, 0), 9);
    input.tick(buffer, 30, 101, 50, 50);
    input.sound(sound(66, 2), 31);
    var another = new Buffer();
    another.put(CAM, 0, PovFixedTest.eye());
    input.tick(another, 80, 104, 50, 50);
    assertEquals(0, buffer.take(0, 0).total(SOUND));
    assertEquals(0, another.take(0, 0).total(SOUND));
  }

  @Test
  public void boundedCaptureAndMalformedEffectChecks() throws Exception {
    begin();
    for (int i = 0; i < 2000; i++) input.sound(sound(i, 0), i);
    var track = buffer.take(0, 0);
    assertEquals(LIMITS[SOUND], track.total(SOUND));
    byte[] data = {7, 8};
    assertEquals(LIMITS[SOUND], decode(track.encode(data), data).total(SOUND));
    for (int[] bad :
        new int[][] {
          {18, 0, 0, -2},
          {18, 1, 0, -1},
          {65535, 0, 0, -1},
          {0, 0, 0, 256},
          {8, 256, 0, 60},
          {8, 0, -256, 0},
          {19, 3, 7},
          {}
        }) {
      track.rows(SOUND).clear();
      track.rows(SOUND).add(new Row(5, bad));
      assertThrows(IOException.class, () -> track.encode(data));
    }
  }

  @Test
  public void savedLocalDeathAndPairedClientKeepAudioWithoutChangingBase() throws Exception {
    int t0 = ReplayFixture.DEATH - ReplayClip.BEFORE;
    var b = PovTrackTest.trace(1, t0);
    var recorder = new ReplayRecorder();
    for (int t = 0; t <= ReplayFixture.DEATH + ReplayClip.AFTER; t += 100) {
      if (t == ReplayFixture.DEATH) {
        b.put(SOUND, t, 513, -2, 3, 6);
        b.put(SOUND, t, 406, 0, 0, -1);
      }
      recorder.sample(t, PovTrackTest.sample(t, b, false));
    }
    var clip = recorder.finish(ReplayFixture.DEATH + ReplayClip.AFTER);
    assertNotNull(clip);
    assertEquals(2, clip.pov.total(SOUND));
    byte[] base = ReplayCodec.encodePrivate(clip), bytes = clip.pov.encode(base);
    var restored = decode(bytes, base);
    assertEquals(0x504f5604, ByteBuffer.wrap(bytes).getInt());
    assertEquals(bytes.length, restored.headerBytes + Arrays.stream(restored.sizes).sum());
    assertEquals(2, restored.total(SOUND));
    assertEquals(10000, restored.rows(SOUND).get(0).t);
    assertTrue(breakdown(restored).contains("SFX"));
    assertNull(ReplayCodec.decode(base).pov);
    assertFalse(ReplayCodec.eligibleForRelay(clip));
    byte[] sent = RealViewPacket.encode(base, restored, ReplayCodec.LIMIT);
    var incoming =
        RealViewPacket.read(sent)
            .entry(
                new java.util.UUID(0, 22),
                ReplayCodec.decode(base),
                System.currentTimeMillis(),
                KillCamRuntime.now() + RecentDeaths.RETENTION_MS,
                true);
    var root = Filepath.Unchecked.getRooted(temp.getRoot().toPath());
    new FavoriteReplays(() -> root).save(incoming);
    var files = new FavoriteReplays(() -> root);
    var replay = files.open(files.load().get(0));
    assertEquals(2, replay.pov.total(SOUND));
    assertArrayEquals(new int[] {513, -2, 3, 6}, replay.pov.rows(SOUND).get(0).v);
    assertArrayEquals(new int[] {406, 0, 0, -1}, replay.pov.rows(SOUND).get(1).v);
    clip.pov = null;
    assertArrayEquals(base, ReplayCodec.encodePrivate(clip));
  }

  @Test
  public void limitedTransportPrefersCameraToSoundAndPreservesLegacyEncoding() throws Exception {
    var clip = withCues(45, 76, 108, 119, 160);
    var base = ReplayCodec.encodePrivate(clip);
    var silent = clip.pov.encode(base, false);
    assertArrayEquals(PovFixedTest.tape().encode(base), silent);
    var withAudio = clip.pov.encode(base);
    var limited = RealViewPacket.encode(base, decode(silent, base), ReplayCodec.LIMIT);
    assertArrayEquals(
        limited, RealViewPacket.encode(base, decode(withAudio, base), limited.length));
    var receiver = RealViewPacket.read(limited);
    assertTrue(decode(receiver.companion, base).hasCamera());
    assertEquals(0, decode(receiver.companion, base).total(SOUND));
    assertArrayEquals(base, RealViewPacket.encode(base, null, ReplayCodec.LIMIT));
  }

  @Test
  public void pauseSeekRestartAndRepeatFrameDoNotCatchUpOrDuplicateEvents() {
    var clip = withCues(0, 30, 30, 70, 2000, 2600);
    var track = new ReplayEffects.Timeline(clip);
    assertNull(track.poll(0));
    track.present(0, true, 500);
    assertEquals(100, track.poll(500).v[0]);
    track.present(0, true, 504);
    assertNull(track.poll(504));
    track.present(55, true, 555);
    assertEquals(101, track.poll(555).v[0]);
    assertEquals(102, track.poll(555).v[0]);
    track.control('p', 0, true, 55);
    track.present(90, true, 560);
    track.present(55, false, 570);
    assertNull(track.poll(590));
    track.control('p', 0, false, 55);
    track.present(95, true, 5600);
    assertEquals(103, track.poll(5600).v[0]);
    track.control('t', 2600, true, 95);
    track.present(2600, false, 5610);
    assertNull(track.poll(5610));
    track.control('p', 0, false, 2600);
    track.present(2601, true, 6000);
    assertEquals(105, track.poll(6000).v[0]);
    track.control('t', 30, true, 2601);
    track.control('p', 0, false, 30);
    track.present(31, true, 6100);
    assertEquals(101, track.poll(6101).v[0]);
    assertEquals(102, track.poll(6101).v[0]);
    track.control('p', 0, false, clip.duration);
    track.present(6, true, 6200);
    assertEquals(100, track.poll(6200).v[0]);
    track.stop();
    track.present(35, true, 6210);
    assertNull(track.poll(6210));
  }

  @Test
  public void droppedFramesDoNotCauseAStormOfLateEffects() {
    var track = new ReplayEffects.Timeline(withCues(0, 50, 125, 360, 600, 1030));
    track.present(15, true, 700);
    assertNull(track.poll(950));
    track.present(605, true, 1290);
    assertEquals(104, track.poll(1290).v[0]);
    assertNull(track.poll(1290));
    track.present(1040, true, 1530);
    assertEquals(105, track.poll(1530).v[0]);
  }

  @Test
  public void visualPresentationDrivesSoundAndSwitchingDoesNotRetriggerIt() {
    var window =
        new ReplayWindow(() -> new Dimension(765, 503), null, p -> {}, a -> {}, (i, c, a, b) -> {}, ReplayWindowFadeTest.settledClock());
    var legacy = ReplayFixture.clip(243);
    window.open(1, legacy);
    assertNull(window.effects());
    window.open(2, withCues(20, 50));
    var track = window.effects();
    var raster = new ReplayRaster();
    var g = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB).createGraphics();
    try {
      for (int flag : new int[] {5, 3}) {
        raster
            .header
            .clear()
            .putInt(2)
            .put((byte) flag)
            .put((byte) 2)
            .putShort((short) 20)
            .putInt(0);
        window.frame(raster.header.array(), raster);
        assertNull(track.poll(KillCamRuntime.now()));
        window.render(g);
        if (flag == 5) assertEquals(100, track.poll(KillCamRuntime.now()).v[0]);
        else assertNull(track.poll(KillCamRuntime.now()));
      }
      raster.header.clear().putInt(2).put((byte) 3).put((byte) 2).putShort((short) 51).putInt(0);
      window.frame(raster.header.array(), raster);
      window.render(g);
      window.end();
      assertNull(track.poll(KillCamRuntime.now()));
      assertNull(window.effects());
    } finally {
      g.dispose();
    }
  }

  private int directVolume = 80, areaVolume = 45;
  private final List<Integer> levels = new ArrayList<>();
  private boolean failOnce;
  private final List<String> played = new ArrayList<>();
  private final Client client =
      (Client)
          Proxy.newProxyInstance(
              Client.class.getClassLoader(),
              new Class<?>[] {Client.class},
              (proxy, method, args) -> {
                switch (method.getName()) {
                  case "getPreferences":
                    return Proxy.newProxyInstance(
                        Preferences.class.getClassLoader(),
                        new Class<?>[] {Preferences.class},
                        (p, m, a) -> {
                          if ("getSoundEffectVolume".equals(m.getName())) return directVolume;
                          if ("setSoundEffectVolume".equals(m.getName())) {
                            directVolume = (int) a[0];
                            return null;
                          }
                          if ("getAreaSoundEffectVolume".equals(m.getName())) return areaVolume;
                          throw new AssertionError(m);
                        });
                  case "getLocalPlayer":
                    return Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (p, m, a) -> {
                          if ("getLocalLocation".equals(m.getName()))
                            return LocalPoint.fromScene(62, 70);
                          throw new AssertionError(m);
                        });
                  case "playSoundEffect":
                    assertTrue(output.emitting());
                    levels.add(directVolume == 0 && args.length == 2 ? (int) args[1] : directVolume);
                    if (failOnce) {
                      failOnce = false;
                      throw new IllegalStateException("Effect unavailable");
                    }
                    played.add(Arrays.toString(args));
                    return null;
                  default:
                    throw new AssertionError(method);
                }
              });

  @Test
  public void nativePlaybackUsesListenerRelativeTilesAndSeparateGameVolumes() {
    var clip = withCues(0, 40, 80, 120);
    for (int t : new int[] {0, 40, 80, 120})
      clip.pov.rows(SOUND).add(new Row(t, new int[] {501, -3, 1, 8}));
    clip.pov.rows(SOUND).sort(java.util.Comparator.comparingInt(r -> r.t));
    var track = new ReplayEffects.Timeline(clip);
    track.present(0, true, 100);
    output.tick(client, track, 100, 105);
    assertEquals(List.of("[100]", "[501, 59, 71, 8, 0]"), played);
    assertFalse(output.emitting());
    areaVolume = 0;
    track.present(40, true, 140);
    output.tick(client, track, 100, 149);
    assertEquals("[101]", played.get(2));
    directVolume = 0;
    areaVolume = 60;
    track.present(80, true, 180);
    output.tick(client, track, 100, 188);
    assertEquals("[501, 59, 71, 8, 0]", played.get(3));
    track.present(120, true, 220);
    output.tick(client, track, 0, 220);
    output.tick(client, track, 100, 226);
    assertEquals(4, played.size());
    output.alert(client, 999, 20);
    assertFalse(output.emitting());
    assertEquals("[999, 20]", played.get(4));
  }

  @Test
  public void sliderHonoursBothGameChannelsAndDistanceWithoutChangingTheirSettings() {
    var clip = withCues(0);
    for (int[] cue : new int[][] {{501, -3, 1, 8}, {502, 0, 0, 0}, {503, 6, 3, 8}, {504, 2, 0, 0}})
      clip.pov.rows(SOUND).add(new Row(0, cue));
    var track = new ReplayEffects.Timeline(clip);
    track.present(0, true, 100);
    output.tick(client, track, 50, 105);
    assertEquals(List.of("[100, 40]", "[501, 14]", "[502, 23]"), played);
    assertEquals(List.of(40, 14, 23), levels);
    assertEquals(80, directVolume);
    assertEquals(45, areaVolume);
    directVolume = 0;
    track = new ReplayEffects.Timeline(clip);
    track.present(0, true, 200);
    output.tick(client, track, 50, 205);
    assertEquals(List.of(40, 14, 23, 14, 23), levels);
    assertEquals(0, directVolume);
    areaVolume = 0;
    track = new ReplayEffects.Timeline(clip);
    track.present(0, true, 300);
    output.tick(client, track, 99, 305);
    assertEquals(5, played.size());
  }

  @Test
  public void aFailedEffectRestoresTheLevelBeforeTheNextCueAndAlert() {
    var track = new ReplayEffects.Timeline(withCues(0, 20, 40, 60));
    failOnce = true;
    for (int t = 0; t <= 60; t += 20) {
      track.present(t, true, 100 + t);
      output.tick(client, track, new int[] {30, 0, 75, 100}[t / 20], 100 + t);
      assertEquals(80, directVolume);
      assertFalse(output.emitting());
    }
    output.alert(client, 999, 20);
    assertEquals(List.of(24, 60, 80, 80), levels);
    assertEquals(List.of("[102, 60]", "[103]", "[999, 20]"), played);
  }

  @Test
  public void aMissingEffectDoesNotBreakOtherSoundsOrLeaveCaptureSuppressed() {
    var track = new ReplayEffects.Timeline(withCues(0, 0, 20));
    track.present(0, true, 500);
    failOnce = true;
    output.tick(client, track, 100, 508);
    assertFalse(output.emitting());
    track.present(20, true, 520);
    output.tick(client, track, 100, 521);
    assertEquals(List.of("[101]", "[102]"), played);
  }

  @Test
  public void disablingDuringABurstDrainsEvenMoreThanOneTickOfSound() {
    var track = new ReplayEffects.Timeline(withCues(new int[65]));
    track.present(0, true, 500);
    output.tick(client, track, 0, 501);
    output.tick(client, track, 100, 520);
    assertTrue(played.isEmpty());
    track = new ReplayEffects.Timeline(withCues(new int[65]));
    track.present(0, true, 500);
    output.tick(client, track, 100, 501);
    assertEquals(ReplayEffects.Timeline.MAX_PER_TICK, played.size());
    track.stop();
    output.tick(client, track, 100, 522);
    assertEquals(ReplayEffects.Timeline.MAX_PER_TICK, played.size());
  }

  @Test
  public void realEventBusFiltersOurOwnEffectsAndAlertsAsWellAsConsumedEvents() throws Exception {
    var runtime = new KillCamRuntime();
    var mode = KillCamRuntime.class.getDeclaredField("replayMode");
    mode.setAccessible(true);
    var pov = KillCamRuntime.class.getDeclaredField("pov");
    pov.setAccessible(true);
    var bus =
        new EventBus(
            error -> {
              throw new AssertionError(error);
            });
    bus.register(runtime);
    var emitter = KillCamRuntime.class.getDeclaredField("gameEffects");
    emitter.setAccessible(true);
    var actual = (ReplayEffects.Output) emitter.get(runtime);
    long t = KillCamRuntime.now();
    buffer.put(CAM, t, PovFixedTest.eye());
    var capture = (PovCapture) pov.get(runtime);
    var game = new PovGameTickTest();
    capture.tick(game.loggedInClient(), t, false);
    assertTrue(capture.ready());
    capture.effects.tick(buffer, t, 101, 50, 45);
    bus.post(sound(770, 0));
    mode.set(runtime, KillCamRuntime.ReplayMode.VIEWER_ONLY);
    bus.post(sound(771, 0));
    mode.set(runtime, KillCamRuntime.ReplayMode.SHARE);
    var echo =
        (Client)
            Proxy.newProxyInstance(
                Client.class.getClassLoader(),
                new Class<?>[] {Client.class},
                (p, m, args) -> {
                  if (m.getName().equals("playSoundEffect")) {
                    bus.post(sound((int) args[0], 0));
                    bus.post(area(301, 51, 46, 5, 0));
                    return null;
                  }
                  return m.invoke(client, args);
                });
    var replay = new ReplayEffects.Timeline(withCues(0));
    replay.present(0, true, t);
    actual.tick(echo, replay, 100, t);
    actual.alert(echo, 199, 22);
    var removed = sound(449, 0);
    removed.consume();
    bus.post(removed);
    bus.post(sound(777, 0));
    bus.post(area(999, 51, 48, 6, 0));
    mode.set(runtime, KillCamRuntime.ReplayMode.LOCAL);
    bus.post(sound(772, 0));
    bus.unregister(runtime);
    bus.post(sound(778, 0));
    var cues = buffer.take(t, 0).rows(SOUND);
    assertEquals(2, cues.size());
    assertArrayEquals(new int[] {777, 0, 0, -1}, cues.get(0).v);
    assertArrayEquals(new int[] {999, 1, 3, 6}, cues.get(1).v);
  }

  @Test
  public void sizeAtDifferentActivityLevels() throws Exception {
    byte[] base = ReplayCodec.encodePrivate(ReplayFixture.clip(243));
    for (int count : new int[] {0, 12, 48, 150, 512}) {
      var tape = PovTrackTest.trace(1, 0).take(0, 0);
      int before = base.length + tape.encode(base).length;
      var random = new Random(951245);
      for (int i = 0; i < count; i++) {
        int time = i * ReplayClip.LENGTH / count;
        int[] cue =
            i % 3 == 0
                ? new int[] {500 + random.nextInt(8), 0, 0, -1}
                : new int[] {
                  1200 + random.nextInt(10), random.nextInt(9) - 4, random.nextInt(9) - 4, 8
                };
        tape.rows(SOUND).add(new Row(time, cue));
      }
      byte[] payload = tape.encode(base);
      assertEquals(count, decode(payload, base).total(SOUND));
      int after = base.length + payload.length;
      System.out.println(
          "POV_SFX simulated="
              + count
              + " basePlusView="
              + before
              + " total="
              + after
              + " delta="
              + (after - before));
      if (count == 0) assertEquals(before, after);
    }
  }
  private static String breakdown(PovTrack track) {
    return String.format(
        java.util.Locale.ROOT,
        "Camera %d B | Mouse %d B | HUD %d B%s%s | Header %d B",
        track.sizes[0],
        track.sizes[1],
        track.sizes[2],
        track.sizes.length >= 4 ? " | SFX " + track.sizes[3] + " B (" + track.total(SOUND) + ")" : "",
        (track.sizes.length >= 5 ? " | Shots " + track.sizes[4] + " B" : "")
            + (track.sizes.length >= 6 ? " | Details " + track.sizes[5] + " B" : ""),
        track.headerBytes);
  }
}
