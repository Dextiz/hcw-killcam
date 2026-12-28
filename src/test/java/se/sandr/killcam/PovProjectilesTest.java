package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import net.runelite.api.Projectile;
import org.junit.Test;
import se.sandr.killcam.ReplayMotion.Flight;

public final class PovProjectilesTest {
  private static final int ARROW = 2282;
  private static final int[] CAMERA = {0, 0, 0, 256, 320, 512, 0, 0, 512, 334, 765, 503};

  static final class Native {
    int id = ARROW, start, end = 10, yaw = 1536, plane;
    double x = 1024, y = 2048, z = -350;
    final Projectile projectile =
        (Projectile)
            Proxy.newProxyInstance(
                Projectile.class.getClassLoader(),
                new Class<?>[] {Projectile.class},
                (p, method, args) -> {
                  switch (method.getName()) {
                    case "getId":
                      return id;
                    case "getStartCycle":
                      return start;
                    case "getEndCycle":
                      return end;
                    case "getSourceLevel":
                    case "getTargetLevel":
                      return plane;
                    case "getX":
                      return x;
                    case "getY":
                      return y;
                    case "getZ":
                      return z;
                    case "getOrientation":
                      return yaw;
                    default:
                      throw new AssertionError(method.getName());
                  }
                });
  }

  private static Buffer buffer() {
    Buffer b = new Buffer();
    b.put(CAM, 0, CAMERA);
    return b;
  }

  private static ReplayClip clip() {
    var clip = new ReplayClip();
    clip.pov = new PovTrack();
    clip.origin = new ReplayClip.Location(0, 0, 100, 100, null);
    var s = new KillCamRuntime.State();
    s.actor = new KillCamRuntime.ActorData();
    s.actor.x = s.actor.y = 100;
    clip.frames.add(new ReplayClip.Frame(0, 0, s));
    return clip;
  }

  private static List<Flight> apply(ReplayClip clip, Flight... old) {
    var flights = new ArrayList<>(List.of(old));
    boolean[] matched = new boolean[old.length];
    for (var event : PovProjectiles.paths(clip)) {
      ReplayFlightIndex.mergeMeasured(clip, event, FlightFixture.flight(clip, event, null), flights, matched);
    }
    return flights;
  }

  private static Flight estimate(ReplayClip clip, int start) {
    var s = new ReplayCrowd.Shot(start, ARROW, 0, 200, 100, 100, 102, 100);
    return FlightFixture.flight(clip, s, null);
  }

  private static void point(PovTrack p, int t, int key, int age, int x, int y, int z, int yaw) {
    p.rows(PROJECTILE).add(new Row(t, new int[] {key, ARROW, age, 10, x, y, z, yaw}));
  }

  @Test
  public void capturesSimultaneousShotsWithoutActorsOrDuplicateTicks() throws Exception {
    var a = new Native();
    var b = new Native();
    b.y += 32;
    var capture = new ProjectileCapture();
    Buffer buffer = buffer();
    for (int c = 0; c <= 11; c++) {
      a.x = b.x = 1024 + 20 * c;
      a.z = -350 - 4 * c;
      for (int repeated = 0; repeated < 2; repeated++)
        capture.observe(
            List.of(a.projectile, b.projectile), c, 0, 1024, 2048, -240, 1000 + c * 20, buffer);
    }
    var tape = buffer.take(0, 0);
    assertEquals(14, tape.total(PROJECTILE));
    byte[] base = {12, 17}, bytes = tape.encode(base);
    assertEquals(0x504f5605, ByteBuffer.wrap(bytes).getInt());
    var clip = clip();
    clip.pov = decode(bytes, base);
    var rows = clip.pov.rows(PROJECTILE);
    assertArrayEquals(new int[] {1, ARROW, 0, 10, 0, 0, 110, 1536}, rows.get(0).v);
    assertArrayEquals(new int[] {2, ARROW, 0, 10, 0, 32, 110, 1536}, rows.get(1).v);
    assertArrayEquals(new int[] {1, ARROW, 10, 10, 200, 0, 150, 1536}, rows.get(12).v);
    var flights = apply(clip, estimate(clip, 1000));
    assertEquals(2, flights.size());
    assertTrue(flights.get(0).measured() && flights.get(1).measured());
    assertEquals(.25f, flights.get(1).at(120)[1] - flights.get(0).at(120)[1], .001);
    assertEquals(150, flights.get(0).at(200)[2], .001);
    assertEquals(2, apply(clip, estimate(clip, 980), estimate(clip, 1000)).size());
  }

  @Test
  public void aFullVolleyCannotBlockTheNextLaunchAfterItsLastCycle() {
    var capture = new ProjectileCapture();
    var buffer = buffer();
    for (int volley = 0; volley < 2; volley++) {
      ArrayList<Projectile> shots = new ArrayList<>();
      for (int i = 0; i < 96; i++) {
        var a = new Native();
        a.start = 2 * volley;
        a.end = a.start + 1;
        shots.add(a.projectile);
      }
      for (int step = 0; step < 2; step++) {
        int cycle = 2 * volley + step;
        capture.observe(shots, cycle, 0, 1024, 2048, -240, 20 * cycle, buffer);
      }
    }
    var clip = clip();
    clip.pov = buffer.take(0, 0);
    assertEquals(384, clip.pov.total(PROJECTILE));
    assertEquals(192, apply(clip).size());
  }

  @Test
  public void interpolatesActualUnevenCurveYawAndHeightWithSeek() {
    var clip = clip();
    point(clip.pov, 1000, 1, 0, 0, 0, 80, 2040);
    point(clip.pov, 1050, 1, 2, 30, 50, 180, 8);
    point(clip.pov, 1150, 1, 7, 80, 90, 130, 130);
    point(clip.pov, 1200, 1, 10, 128, 128, 110, 150);
    Flight flight = apply(clip).get(0);
    float start = ReplayGround.RADIUS + .5f;
    assertEquals(110, flight.at(200)[2], .001);
    assertEquals(155, flight.at(100)[2], .001);
    assertEquals(start + 55f / 128, flight.at(100)[0], .001);
    assertEquals(start + 70f / 128, flight.at(100)[1], .001);
    assertEquals(0, Math.round(flight.at(25)[3]) & 2047);
    assertTrue(flight.at(0)[4] < 0);
    assertTrue(flight.at(200)[4] > 0);
    assertEquals(80, flight.at(-10)[2], .001);
  }

  @Test
  public void partialTrackNeverTruncatesBaseAndLateObservationKeepsItsPhase() {
    var clip = clip();
    point(clip.pov, 1120, 1, 6, 100, 1, 80, 20);
    point(clip.pov, 1160, 1, 8, 120, 10, 80, 20);
    Flight base = estimate(clip, 1000);
    var out = apply(clip, base);
    assertEquals(1, out.size());
    assertSame(base, out.get(0));
    Flight measured = apply(clip).get(0);
    assertEquals(120, measured.modelAge(0));
    assertEquals(40, measured.duration);
    assertEquals(2, apply(clip, estimate(clip, 1640)).size());
  }

  @Test
  public void interruptedMeasurementsOfSameArrowNeverDuplicateTheKnownShot() {
    var clip = clip();
    point(clip.pov, 1000, 1, 0, 0, 0, 60, 1536);
    point(clip.pov, 1040, 1, 2, 60, 1, 90, 1536);
    point(clip.pov, 1160, 2, 8, 190, 1, 85, 1536);
    point(clip.pov, 1200, 2, 10, 256, 1, 70, 1536);
    Flight base = estimate(clip, 1000);
    assertEquals(List.of(base), apply(clip, base));
  }

  @Test
  public void measuredTravelWinsOverEarlierSpellAnimationWithSameDestination() {
    var clip = clip();
    var enemy = new KillCamRuntime.NpcData();
    enemy.id = 42;
    enemy.actor = new KillCamRuntime.ActorData();
    enemy.actor.x = 102;
    enemy.actor.y = 100;
    clip.frames.get(0).state.npc = enemy;
    var graphic =
        new ReplayArena.Impact(net.runelite.api.gameval.SpotanimID.WINDBOLT_CASTING, 0, 0, 80, 5);
    var path = ReplayFlightIndex.Event.cast(clip, 600, 1200, ReplayCasts.travel(graphic.id),
        ReplayImpacts.identity(enemy), -1, 100);
    Flight estimated = FlightFixture.flight(clip, path, null);
    for (int i = 0; i <= 10; i += 2)
      clip.pov
          .rows(PROJECTILE)
          .add(new Row(1000 + i * 20, new int[] {1, path.effect, i, 10, 25 * i, 0, 120, 1536}));
    var actual = apply(clip, estimated);
    assertEquals(1, actual.size());
    assertTrue(actual.get(0).measured());
    assertEquals(1000, actual.get(0).start);
  }

  @Test
  public void visibilitySceneChangesAndTimeGapsNeverConnectMeasurements() {
    var clip = clip();
    point(clip.pov, 0, 1, 0, 0, 0, 80, 0);
    point(clip.pov, 40, 1, 2, 32, 1, 80, 0);
    assertEquals(1, apply(clip).size());
    clip.sceneChanges.add(new ReplayClip.Location(20, 1, 125, 125, null));
    assertTrue(apply(clip).isEmpty());
    clip.sceneChanges.clear();
    clip.frames.get(0).state.visible = false;
    assertTrue(apply(clip).isEmpty());
    clip.frames.get(0).state.visible = true;
    point(clip.pov, 540, 1, 10, 80, 1, 80, 20);
    assertTrue(apply(clip).isEmpty());
    assertEquals(1, apply(clip, estimate(clip, 0)).size());
  }

  @Test
  public void invisibleOutsideSceneWrongFloorInvalidOrSuspendedDoNotLeak() {
    var capture = new ProjectileCapture();
    Native a = new Native();
    var b = buffer();
    for (int i = 0; i < 7; i++) {
      a.plane = i == 2 ? 1 : 0;
      a.x = i == 0 ? Double.NaN : i == 1 ? 6000 : 1024;
      if (i == 5) capture.suspend();
      capture.observe(List.of(a.projectile), i, 0, 1024, 2048, -240, i * 20, b);
    }
    var rows = b.take(0, 0).rows(PROJECTILE);
    assertEquals(2, rows.size());
    assertEquals(60, rows.get(0).t);
    assertNotEquals(rows.get(0).v[0], rows.get(1).v[0]);
    assertEquals(1, b.take(0, 80).total(PROJECTILE));
    assertEquals(0, b.take(0, 140).total(PROJECTILE));
  }

  @Test
  public void rejectsInvalidFieldsAndBindsToOriginal() throws Exception {
    byte[] raw = {8, 9};
    var tape = new PovTrack();
    point(tape, 0, 1, 1, 0, 0, 120, 0);
    byte[] bytes = tape.encode(raw);
    assertThrows(IOException.class, () -> decode(bytes, new byte[] {8, 10}));
    int[] values = tape.rows(PROJECTILE).get(0).v;
    for (int i = 0; i < values.length; i++) {
      int old = values[i];
      for (int bad : new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE}) {
        values[i] = bad;
        assertThrows(IOException.class, () -> tape.encode(raw));
      }
      values[i] = old;
    }
    values[2] = values[3] + 1;
    assertThrows(IOException.class, () -> tape.encode(raw));
  }

  @Test
  public void overBudgetPreservesCameraSoundAndBaseBytes() throws Exception {
    var clip = ReplayFixture.clip(243);
    byte[] base = ReplayCodec.encodePrivate(clip);
    PovTrack tape = PovFixedTest.tape();
    tape.rows(SOUND).add(new Row(100, new int[] {42, 0, 0, -1}));
    byte[] audio = tape.encode(base);
    assertEquals(0x504f5604, ByteBuffer.wrap(audio).getInt());
    byte[] legacyPacket = RealViewPacket.encode(base, decode(audio, base), ReplayCodec.LIMIT);
    point(tape, 0, 1, 0, 0, 0, 100, 0);
    point(tape, 40, 1, 2, 10, 10, 100, 0);
    byte[] extra = tape.encode(base);
    var packet =
        RealViewPacket.read(RealViewPacket.encode(base, decode(extra, base), ReplayCodec.LIMIT));
    assertArrayEquals(base, packet.base);
    var received = decode(packet.companion, base);
    assertEquals(2, received.total(PROJECTILE));
    assertEquals(1, received.total(SOUND));
    assertEquals(0, decode(tape.encode(base, false), base).total(SOUND));
    assertArrayEquals(
        legacyPacket, RealViewPacket.encode(base, decode(extra, base), legacyPacket.length));
    for (int i = 2; i <= LIMITS[PROJECTILE]; i++) point(tape, 60, i, 3, 10, 10, 100, 0);
    assertArrayEquals(audio, tape.encode(base));
    assertArrayEquals(base, ReplayCodec.encodePrivate(clip));
  }
}
