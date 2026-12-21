package se.sandr.killcam;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;

public class ReplayPrecisionTest {
  static ReplayClip measured(int fighters) {
    var c = ReplayFixture.multiPvpClip(243);
    c.rich = c.localMotion = true;
    c.crowd.frames.clear();
    c.crowd.shots.clear();
    for (int t = 0; t <= 14000; t += 100) {
      var members = new ReplayCrowd.Member[fighters];
      for (int i = 0; i < fighters; i++) {
        int phase = t / 100 + i * 7;
        int dx = (int)Math.round(315 * Math.sin(phase * .115 + i));
        int dy = (int)Math.round(224 * Math.cos(phase * .127 + i));
        var a = new ActorData();
        a.x = 3224 + (dx >> 7);
        a.y = 3218 + (dy >> 7);
        a.yaw = (phase * 37 + i * 5) & 2047;
        boolean attack = phase % 20 < 8;
        a.seq = attack ? 7855 : 819;
        a.frame = attack ? phase % 20 : phase % 8;
        a.motion = new MotionData(dx & 127, dy & 127, attack ? 819 : -1, phase % 8, attack);
        if (phase % 25 < 4)
          a.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(369, phase % 25, 40)};
        members[i] = new ReplayCrowd.Member(25 + i, ~(1 + i), a);
      }
      c.crowd.frames.add(new ReplayCrowd.Frame(t, members));
    }
    return c;
  }

  private static byte[] upload(ReplayClip clip, boolean precision) throws Exception {
    ReplayDetails d = new ReplayDetails(clip);
    if (!precision) d.omitPrecision();
    var names = ReplayNames.fighters(clip);
    var events = ReplayCodec.encodeForRelay(clip, true, ReplayCodec.LIMIT - names.bytes(), true, d);
    return d.wrap(names.share(events, ReplayCodec.LIMIT), true, ReplayCodec.LIMIT);
  }

  @Test public void comparesIdenticalTracksAndChecksStoredAndNegotiatedReplays() throws Exception {
    for (int n : new int[]{1, 10}) {
      var c = measured(n);
      byte[] local = ReplayCodec.encodePrivate(c);
      var stored = ReplayCodec.decode(local);
      assertTrue(ReplayPrecision.present(local));
      assertArrayEquals(local, ReplayCodec.encodePrivate(stored));
      byte[] wire = upload(c, true), fallback = upload(c, false);
      System.out.println("Motion scenario fighters=" + n + " localBase=" + ReplayPrecision.strip(local).length
          + " local=" + local.length + " publicBase=" + fallback.length + " public=" + wire.length);
      assertTrue(wire.length <= ReplayCodec.LIMIT);
      assertArrayEquals(fallback, ReplayPrecision.strip(wire));
      assertTrue(ReplayPrecision.present(wire));
      assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(wire)));
      for (var clip : List.of(stored, ReplayCodec.decode(wire))) {
        var a = clip.crowd.frames.get(0).members[0].actor;
        assertTrue(a.motion.action);
        assertEquals(819, a.motion.movement);
        assertEquals(369, a.spots[0].id);
        assertEquals(40, a.spots[0].height);
        assertNotSame(a, clip.crowd.frames.get(1).members[0].actor);
        var scene = new ReplayScene(clip);
        var request = scene.assets();
        assertTrue(Arrays.stream(request.effects).anyMatch(e -> e.spot == 369 && e.frame == 0));
        assertTrue(Arrays.stream(request.poses).anyMatch(p -> p.seq == 7855 && p.action && p.movement == 819));
      }
    }
  }

  @Test public void sameTileSamplesKeepIndependentOffsetsAndUsePrecisePosition() throws Exception {
    var c = measured(1);
    var m0 = c.crowd.frames.get(0).members[0];
    var a = new ActorData();
    a.x = m0.actor.x; a.y = m0.actor.y; a.yaw = m0.actor.yaw;
    a.seq = m0.actor.seq; a.frame = m0.actor.frame;
    a.motion = new MotionData(96, 96, 819, 0, true);
    c.crowd.frames.get(1).members[0] = new ReplayCrowd.Member(m0.key, m0.model, a);
    var stored = ReplayCodec.decode(ReplayCodec.encodePrivate(c));
    var motion = new ReplayCrowdMotion(stored);
    assertEquals(0, stored.crowd.frames.get(0).members[0].actor.motion.x);
    assertNull(stored.crowd.frames.get(1).members[0].actor.spots);
    assertEquals(a.x + .375f, motion.frames[0][0].x(50) + .5f, .0001f);
  }

  @Test public void excludesBystanderEffectsAndRejectsBrokenMotion() throws Exception {
    var c = measured(2);
    c.combatants.remove(26);
    for (var f : c.crowd.frames) f.members[1].actor.spots =
        new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(777, 0, 0)};
    byte[] wire = upload(c, true);
    var shared = ReplayCodec.decode(wire);
    for (var f : shared.crowd.frames) {
      assertEquals(1, f.members.length);
      var effects = f.members[0].actor.spots;
      if (effects != null) assertNotEquals(777, effects[0].id);
    }
    var corrupted = wire.clone();
    corrupted[7] ^= 0x7f;
    assertThrows(IOException.class, () -> ReplayCodec.decode(corrupted));
    ByteBuffer.wrap(wire).putShort(5, (short)65535);
    assertThrows(IOException.class, () -> ReplayCodec.decode(wire));
  }

  @Test public void oldClipNeedsNoExtraBytesAndUsesNativeKeyframeDurations() {
    var c = measured(1);
    c.crowd.frames.subList(2, c.crowd.frames.size()).clear();
    var a = c.crowd.frames.get(0).members[0].actor;
    var b = c.crowd.frames.get(1).members[0].actor;
    a.motion = b.motion = null;
    a.frame = 2; b.frame = 4;
    ReplayScene scene = new ReplayScene(c);
    var request = scene.assets();
    var pose = scene.crowdPose(0, 0);
    var missing = Arrays.stream(request.poses).filter(p -> p.seq == 7855 && p.frame == 3).findFirst().orElseThrow();
    for (var p : request.poses) {
      p.cycles = p.frame == 2 ? 11 : 2;
      if (p.seq == 7855) scene.meshes.put(p.id, triangle(0, 5500));
    }
    scene.prepareFlights();
    assertEquals(pose.mesh, pose.at(84).mesh);
    assertEquals(missing.id, pose.at(85).mesh);
    assertEquals(pose.mesh, pose.at(35).mesh);
    assertEquals(100, pose.next.time);
    scene = new ReplayScene(c);
    scene.assets();
    scene.prepareFlights();
    assertNull(scene.crowdPose(0, 0).filled);
  }

  static ReplayMesh triangle(int priority, int hue) {
    var b = ByteBuffer.allocate(8 + 36 + 28);
    b.putInt(3).putInt(1);
    for (int v : new int[]{-100,0,0,100,0,0,0,-200,0}) b.putFloat(v);
    b.putInt(0).putInt(1).putInt(2).putInt(hue).putInt(hue).putInt(hue).putInt(priority << 25);
    return new ReplayMesh(b.flip());
  }

  @Test public void highPriorityWinsAtSameDepthButNotThroughAnObstacle() {
    var r = new ReplayRaster();
    var lower = triangle(0, 10010);
    var upper = triangle(10, 45000);
    assertEquals(-1, upper.material(0));
    assertEquals(10, upper.priority(0));
    for (boolean reverse : new boolean[]{true, false}) {
      r.reset(10, 10, 100, 0, 0, 1000);
      r.mesh(reverse ? lower : upper, null, 0, Map.of(), 10, 10, 0, 0, 0);
      r.mesh(reverse ? upper : lower, null, 0, Map.of(), 10, 10, 0, 0, 0);
      int i = ReplayRaster.HEIGHT / 2 * ReplayRaster.WIDTH + ReplayRaster.WIDTH / 2;
      int first = r.rgb[i];
      assertNotEquals(0x242b2a, first);
      r.mesh(lower, null, 0, Map.of(), 10, 9.5f, 0, 0, 0);
      assertNotEquals(first, r.rgb[i]);
    }
  }

  @Test public void crossfadesBackToWalkingWithoutAdvancingTheAttack() {
    var scene = new ReplayScene(measured(1));
    scene.assets();
    var exit = scene.crowdPose(7, 0);
    assertNotNull(exit.bridge);
    assertEquals(0, exit.fraction(730), 0);
    assertEquals(.5f, exit.fraction(770), .001f);
    assertNull(scene.crowdPose(19, 0).bridge);
  }

  @Test public void targetsFiftyWhenCheapBacksOffAndResetsWhenPaused() {
    var pacer = new ReplayPacer();
    long ms = 1000000;
    assertEquals(15*ms, pacer.delay(0, 5*ms, true));
    assertEquals(8*ms, pacer.delay(20*ms, 54*ms, true));
    assertEquals(20*ms, pacer.delay(90*ms, 91*ms, false));
    assertEquals(10*ms, pacer.delay(110*ms, 120*ms, true));
  }
}
