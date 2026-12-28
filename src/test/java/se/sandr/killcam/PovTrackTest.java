package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PovTrackTest {
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final int DEATH = ReplayFixture.DEATH;
  private static final int DURATION = ReplayClip.LENGTH;

  @Test
  public void compressedSectionsMustEndExactlyOnTheirBoundaries() throws Exception {
    var track = new PovTrack();
    track.rows(CAM).add(new Row(0, eye(0)));
    byte[] base = {4, 9};
    byte[] encoded = track.encode(base);
    int n = encoded.length;
    byte[] modified = Arrays.copyOf(encoded, n + 1);
    var header = java.nio.ByteBuffer.wrap(modified);
    int last = 8;
    for (int i = 0; i < 3; i++) {
      if (i == 2) header.putInt(last, header.getInt(last) + 1);
      last += 4 + header.getInt(last);
    }
    assertEquals(modified.length, last);
    assertThrows(IOException.class, () -> PovTrack.decode(modified, base));
  }

  private static int[] eye(int yaw) {
    return new int[] {
      0,
      -2000,
      2000,
      yaw,
      2048,
      512,
      0,
      0,
      ReplayRaster.WIDTH,
      ReplayRaster.HEIGHT,
      ReplayRaster.WIDTH,
      ReplayRaster.HEIGHT
    };
  }

  static KillCamRuntime.Sample sample(int time, Buffer recording, boolean command) {
    var s = ReplayFixture.sample(time, 243);
    s.name = "Dextiz";
    s.rich = s.devCapture = true;
    s.hcw = false;
    s.death = time == DEATH && !command;
    s.test = time == DEATH && command;
    s.pov = recording;
    s.levels = Replay12Test.stats(time < DEATH ? 64 : 0, 80, 1920);
    return s;
  }

  private static ReplayClip recorded(Buffer b, boolean command) {
    ReplayRecorder r = new ReplayRecorder();
    for (int t = 0; t <= DEATH + ReplayClip.AFTER; t += 100) r.sample(t, sample(t, b, command));
    ReplayClip clip = r.finish(DEATH + ReplayClip.AFTER);
    assertNotNull(clip);
    return clip;
  }

  static Buffer trace(int intensity, long start) {
    Buffer b = new Buffer();
    Random random = new Random(47821);
    int[] slots = new int[56], wear = new int[22];
    for (int i = 0; i < 28; i++) {
      slots[i * 2] = i % 4 == 0 ? 995 : 385;
      slots[i * 2 + 1] = i % 4 == 0 ? 4521 : 1;
    }
    wear[8] = 4151;
    wear[9] = 1;
    int x = 650, y = 350;
    for (int t = 0; t <= DURATION; t += 20) {
      long at = start + t;
      double a = intensity == 0 ? 0 : Math.min(t, 10000) * Math.PI * 2 / 10000;
      int yaw = PovCapture.angle((float) a);
      int[] c = {
        (int) (4400 * Math.sin(a)),
        (int) (-4400 * Math.cos(a)),
        4210,
        yaw,
        1800,
        680,
        0,
        0,
        1280,
        720,
        1280,
        720
      };
      if (intensity == 2) {
        c[0] += random.nextInt(240) - 120;
        c[1] += random.nextInt(240) - 120;
        c[2] += random.nextInt(120) - 60;
        c[3] = (yaw + random.nextInt(110)) & 16383;
        c[4] += random.nextInt(48);
        c[5] += random.nextInt(8);
      }
      b.put(CAM, at, c);
      if (intensity > 0 && (intensity == 2 || t % 1800 < 1200)) {
        x = Math.floorMod(x + random.nextInt(63) - 31, 1280);
        y = Math.floorMod(y + random.nextInt(49) - 24, 520);
      }
      int period = intensity == 2 ? 140 : intensity == 1 ? 620 : 10000;
      b.put(POINTER, at, x, y, t % period < 60 ? 1 : 0);
      if (t % period == 0) {
        b.put(CLICKS, at, x, y, t % 5 == 1 ? 3 : 1);
        b.put(ACTION, at, t % 3 == 0 ? 2 : 1, 0, 0, -1, x, y);
      }
      b.put(
          VITAL,
          at,
          t < 10000 ? 64 - t / 160 : 0,
          80,
          65 - t / 800,
          70,
          9000 - (intensity > 0 ? t / 2 : 0),
          1000,
          1,
          0,
          t < 3000 ? 0 : 1 << 22,
          1,
          0,
          -1,
          -1,
          1,
          0,
          0);
      int tab = intensity == 0 ? 0 : t / (intensity == 2 ? 400 : 2200) % 3;
      b.put(
          PANEL,
          at,
          new int[] {InterfaceID.INVENTORY, InterfaceID.PRAYERBOOK, InterfaceID.WORNITEMS}[tab],
          1080,
          398,
          190,
          262,
          1);
      if (tab == 1) {
        int[] icons = new int[30 * 6];
        for (int i = 0; i < 30; i++) {
          icons[6 * i] = 300 + i;
          icons[6 * i + 1] = 1082 + (i % 5) * 36;
          icons[6 * i + 2] = 410 + i / 5 * 36;
          icons[6 * i + 3] = icons[6 * i + 4] = 28;
          icons[6 * i + 5] = i;
        }
        b.put(ICONS, at, icons);
      } else b.put(ICONS, at, NONE);
      if (intensity > 0 && t % 1600 == 0) {
        slots[2 * (t / 1600)] = slots[2 * (t / 1600) + 1] = 0;
        wear[8] = wear[8] == 4151 ? 1303 : 4151;
      }
      b.put(BAG, at, slots);
      b.put(GEAR, at, wear);
      if (intensity > 0) {
        if (t % 3300 < 400) b.put(MENU, at, 410, 230, 190, 52, 0, 2, 0, 0, 18, 0, 0);
        else b.put(MENU, at, NONE);
        b.put(DEST, at, 256 - t / 600 * 8, 0);
      }
    }
    return b;
  }

  @Test
  public void measureTheSameActualEncodingAtThreeActivityLevels() throws Exception {
    byte[] standard = ReplayCodec.encodePrivate(recorded(null, false));
    var table =
        new StringBuilder("synthetic,base,camera,pointerAndActions,hud,header,extra,total\n");
    for (int workload = 0; workload < 3; workload++) {
      var clip = recorded(trace(workload, DEATH - ReplayClip.BEFORE), false);
      assertTrue(clip.devDeath);
      assertFalse(ReplayCodec.eligibleForRelay(clip));
      byte[] base = ReplayCodec.encodePrivate(clip);
      assertArrayEquals(standard, base);
      assertNotNull(clip.pov);
      byte[] extra = clip.pov.encode(base);
      PovTrack check = decode(extra, base);
      assertEquals(extra.length, check.headerBytes + Arrays.stream(check.sizes).sum());
      for (int ch = 0; ch < COUNT; ch++) {
        assertEquals(clip.pov.total(ch), check.total(ch));
        for (int t = 0; t <= DURATION; t += 100)
          assertArrayEquals(clip.pov.at(ch, t), check.at(ch, t));
      }
      assertEquals(0, check.at(VITAL, 10000)[0]);
      assertTrue(check.at(VITAL, 9900)[0] > 0);
      assertNull(ReplayCodec.decode(base).pov);
      table
          .append(List.of("still", "fight", "stress").get(workload))
          .append(',')
          .append(base.length);
      for (int n : check.sizes) table.append(',').append(n);
      table
          .append(',')
          .append(check.headerBytes)
          .append(',')
          .append(extra.length)
          .append(',')
          .append(base.length + extra.length)
          .append('\n');
    }
    Files.writeString(java.nio.file.Path.of("build", "pov-sizes.csv"), table);
  }

  @Test
  public void commandAndRealDeathAreAlignedAndDontRequireHcw() {
    for (boolean command : new boolean[] {false, true}) {
      ReplayClip clip = recorded(trace(1, DEATH - ReplayClip.BEFORE), command);
      assertNotNull(clip.pov);
      assertTrue(clip.test);
      assertEquals(0, clip.availableFrom);
      assertEquals(14000, clip.duration);
      assertEquals(0, clip.pov.rows(CAM).get(0).t);
      assertEquals(10000, clip.eventTime());
      assertEquals(0, clip.pov.at(VITAL, 10000)[0]);
      assertTrue(clip.pov.at(VITAL, 9999)[0] > 0);
    }
  }

  @Test
  public void clipsExcludePreviousClicksAndPreventBleedAcrossLogins() {
    var b = new Buffer();
    int[] source = eye(7);
    b.put(CAM, 0, source);
    source[3] = 340;
    b.put(CLICKS, 100, 10, 20, 1);
    b.put(ACTION, 3900, 1, 0, 0, -1, 95, 20);
    b.put(CLICKS, 4000, 90, 90, 3);
    b.put(CLICKS, 4000, 90, 90, 3);
    b.put(CLICKS, 15000, 100, 120, 1);
    b.put(CLICKS, 15001, 120, 120, 1);
    var tape = b.take(1000, 3000);
    assertEquals(3, tape.total(CLICKS));
    assertEquals(0, tape.total(ACTION));
    assertEquals(7, tape.at(CAM, 3000)[3]);
    assertEquals(0, tape.at(CAM, 2999).length);
    assertEquals(14000, tape.rows(CLICKS).get(2).t);
    b.close();
    assertNull(b.take(1000, 0));
    assertEquals(7, tape.at(CAM, 4000)[3]);
  }

  @Test
  public void sensitiveInputsAndTextAreNeverPartOfAnAction() {
    var g =
        new PovCapture.Gate(
            new Rectangle(0, 0, 765, 503),
            new Rectangle(0, 335, 520, 168),
            new Rectangle(540, 230, 190, 262),
            new Rectangle(),
            4);
    assertFalse(g.contains(-1, 150));
    assertFalse(g.contains(15, 393));
    assertFalse(g.contains(766, 12));
    assertTrue(g.contains(571, 273));
    assertTrue(PovCapture.privateGroup(InterfaceID.BANKPIN_KEYPAD));
    assertTrue(PovCapture.privateGroup(InterfaceID.BANKMAIN));
    assertTrue(PovCapture.privateGroup(InterfaceID.TRADEMAIN));
    assertTrue(PovCapture.privateGroup(InterfaceID.GE_OFFERS));
    assertEquals(0, PovCapture.verb("private text"));
    assertEquals(0, PovCapture.verb("Attack <name>"));
    assertTrue(PovCapture.verb("Attack") > 0);
  }

  @Test
  public void reconstructCameraPointAndTogglePlaybackAtTheSameTime() throws Exception {
    var clip = ReplayFixture.clip(243);
    var b = new Buffer();
    b.put(CAM, 0, eye(16380));
    b.put(CAM, 40, eye(4));
    b.put(POINTER, 0, 120, 90, 0);
    b.put(POINTER, 40, 160, 50, 0);
    b.put(POINTER, 60, NONE);
    clip.pov = b.take(0, 0);
    var r = new ReplayRaster();
    assertTrue(PovProjection.apply(clip, r, 20, 25, 10, 0));
    float[] projected = r.project(25 * 128, 10 * 128, 0);
    assertEquals(ReplayRaster.WIDTH / 2f, projected[0], .02);
    assertEquals(ReplayRaster.HEIGHT / 2f, projected[1], .02);
    assertArrayEquals(new int[] {140, 70, 0}, PovHud.cursor(clip.pov, 20));
    assertEquals(0, PovHud.cursor(clip.pov, 60).length);
    var player = new ReplayPlayback(clip, 0);
    var scene = new ReplayScene(clip);
    player.control('t', 20, 0, scene, 8);
    player.control('v', 0, 0, scene, 9);
    assertNotNull(player.camera);
    assertEquals(20, player.time(900));
    player.control('v', 0, 0, scene, 901);
    assertNull(player.camera);
    player.control('p', 0, 0, scene, 905);
    assertEquals(40, player.time(925));
    player.control('t', 5, 0, scene, 970);
    assertEquals(5, player.time(980));
  }

  @Test
  public void directViewSelectionKeepsPlayingTimePausedSeekAndReseedsFromRealView() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    var scene = new ReplayScene(clip);
    var player = new ReplayPlayback(clip, 0);
    player.control('s', 0, 0, scene, 0);
    assertEquals(1, player.speed);
    for (int tick = 1; tick <= 401; tick++) {
      int choice = tick % 3 == 0 ? ReplayPlayback.REAL_VIEW : ReplayPlayback.REPLAY_3D;
      player.control('v', choice, 0, scene, tick);
      assertEquals(tick / 2, player.time(tick));
      assertTrue(player.playing);
      assertEquals(choice == ReplayPlayback.REAL_VIEW, player.camera == null);
    }
    player.control('t', 7520, 0, scene, 410);
    player.control('v', ReplayPlayback.REPLAY_3D, 0, scene, 411);
    player.control('o', 45, 30, scene, 412);
    player.control('z', -2, 0, scene, 413);
    player.control('m', 29, 32, scene, 414);
    var angle = player.camera;
    player.control('v', ReplayPlayback.REAL_VIEW, 0, scene, 415);
    player.control('v', ReplayPlayback.REAL_VIEW, 0, scene, 420);
    assertNull(player.camera);
    player.control('v', ReplayPlayback.REPLAY_3D, 7520, scene, 430);
    var selected = player.camera;
    player.control('v', ReplayPlayback.REPLAY_3D, 7520, scene, 430);
    assertNotSame(angle, selected);
    assertSame(selected, player.camera);
    assertEquals(7520, player.time(4888));
    assertFalse(player.playing);
    player.control('r', 0, 0, scene, 4920);
    assertNotNull("Reset must stay in the selected 3D view", player.camera);
    assertNotSame(angle, player.camera);
    assertEquals(ReplayClip.standardCamera()[2], player.camera.distance, 0);
    player.control('p', 0, 0, scene, 5000);
    player.advance(44000);
    assertTrue(player.finished);
    player.control('v', ReplayPlayback.REAL_VIEW, 0, scene, 45000);
    assertTrue(player.expired(48000));
    var other = ReplayFixture.clip(243);
    var legacy = new ReplayPlayback(other, 0);
    legacy.control('v', ReplayPlayback.REAL_VIEW, 0, new ReplayScene(other), 120);
    assertNull(legacy.camera);
    assertEquals(200, legacy.time(200));
  }

  @Test
  public void noClientOrReloadIsNeededForTheHudAndSeekingClearsClicks() {
    var tape = trace(1, 0).take(0, 0);
    var hud = new PovHud(tape, null, "Player");
    var buffer = new BufferedImage(1264, 708, BufferedImage.TYPE_INT_ARGB);
    var g = buffer.createGraphics();
    try {
      for (int time : new int[] {50, 3300, 4800, 7800, 0, 13999, 2300, 15})
        hud.paint(g, 1260, 704, time);
    } finally {
      g.dispose();
    }
    assertTrue(buffer.getRGB(1115, 520) != 0);
  }

  @Test
  public void storedReplayReopensAndBadCompanionFallsBackToBase() throws Exception {
    var root = Filepath.Unchecked.getRooted(folder.newFolder().toPath());
    var favorites = new FavoriteReplays(() -> root);
    var saved = new LinkedBlockingQueue<FavoriteReplays.Entry>();
    try (var engine =
        new ReplayEngine(
            new PackedFrames.Listener() {
              public void loadAssets(ReplayEngine.Assets a, CacheRequest r, ReplayClip c) {}

              public void open(int id, ReplayClip c, boolean cached) {}

              public void end() {}

              public void frame(byte[] bytes) {}

              public void death() {}

              public void notice(String notice) {}

              public void ownDeathSaved(FavoriteReplays.Entry entry) {
                saved.add(entry);
              }
            },
            true)) {
      engine.setRelayMode(null, null, false, favorites);
      engine.setClientRevision(243);
      long start = KillCamRuntime.now();
      var buf = trace(1, start + DEATH - ReplayClip.BEFORE);
      for (int t = 0; t <= DEATH + ReplayClip.AFTER; t += 100)
        assertTrue(engine.observe(start + t, sample(t, buf, false), null));
      engine.pulse(start + DEATH + ReplayClip.AFTER);
      var entry = saved.poll(6, TimeUnit.SECONDS);
      assertNotNull(entry);
      assertFalse(engine.canShare(entry));
      assertFalse(engine.automaticSharing());
      var zero = sample(DEATH + 4065, buf, false);
      zero.state.hp = 0;
      assertTrue(engine.observe(start + DEATH + 4065, zero, null));
      var echo = sample(DEATH + 4224, buf, false);
      echo.state.hp = 0;
      echo.death = true;
      assertTrue(engine.observe(start + DEATH + 4224, echo, null));
      engine.leave(start + DEATH + 4390, true);
      engine.localDeath(start + DEATH + 4400, 300, "Dextiz");
      var recovered = sample(DEATH + 4572, buf, false);
      recovered.state.hp = 99;
      recovered.state.actor.y -= 90;
      assertTrue(engine.observe(start + DEATH + 4572, recovered, null));
      engine.pulse(start + DEATH + 8324);
      assertNull("duplicate after saving", saved.poll(350, TimeUnit.MILLISECONDS));
    }
    var store = new FavoriteReplays(() -> root);
    var rows = store.load();
    assertEquals(1, rows.size());
    var entry = rows.get(0);
    var clip = store.open(entry);
    assertNotNull(clip.pov);
    assertEquals(14000, clip.duration);
    java.nio.file.Path extra;
    try (var files = Files.walk(folder.getRoot().toPath())) {
      extra = files.filter(f -> f.toString().endsWith(".pov")).findFirst().orElseThrow();
    }
    var data = Files.readAllBytes(extra);
    assertThrows(IOException.class, () -> decode(data, new byte[] {1, 2, 3}));
    data[data.length - 1] ^= 1;
    Files.write(extra, data);
    assertNull(store.open(entry).pov);
    Files.delete(extra);
    assertNotNull(store.open(entry));
  }

  @Test
  public void initialLayoutSurvivesLateChangesWithoutCarryingOverOldEvents() {
    var ring = new Buffer();
    ring.put(CAM, 0, eye(1));
    ring.put(CLICKS, 0, 100, 145, 1);
    ring.put(CAM, 25000, eye(2));
    ring.put(CAM, 30000, eye(3));
    var part = ring.take(20000, 0);
    assertArrayEquals(eye(1), part.at(CAM, 0));
    assertArrayEquals(eye(1), part.at(CAM, 4999));
    assertArrayEquals(eye(2), part.at(CAM, 5000));
    assertArrayEquals(eye(3), part.at(CAM, 10000));
    assertEquals(0, part.total(CLICKS));
  }

  @Test
  public void cameraLessOrOutOfBoundsTrackIsNotPlayable() throws Exception {
    byte[] base = {6, 2};
    var track = new PovTrack();
    var empty = track.encode(base);
    assertThrows(IOException.class, () -> playable(empty, base));
    for (int[] field :
        new int[][] {{6, -1}, {7, -1}, {8, 20000}, {9, 20000}, {3, 16384}, {4, 5001}, {5, 65537}}) {
      var camera = eye(8);
      camera[field[0]] = field[1];
      var tape = new PovTrack();
      tape.rows(CAM).add(new Row(0, camera));
      assertThrows(IOException.class, () -> playable(tape.encode(base), base));
    }
  }
}
