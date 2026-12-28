package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.Test;

public class ReplayUploadNegotiationTest {
  private static ReplayRelay.Capabilities caps(int limit, boolean pvp, int version) {
    var response = new Response.Builder().request(new Request.Builder().url("https://relay.example.test/").build())
        .protocol(Protocol.HTTP_1_1).code(204).message("OK")
        .header("HCW-PvP", pvp ? "1" : "0");
    if (limit == ReplayCodec.STANDARD_LIMIT) response.header(ReplayRelay.MAX_PAYLOAD, Integer.toString(limit));
    if (limit == ReplayCodec.LIMIT) response.header(ReplayCodec.BATTLE_HEADER, Integer.toString(limit));
    if (version >= 1) response.header(ReplayRelay.RICH, "1");
    if (version >= 2) response.header(ReplayRelay.ITEMS, "1").header(ReplayNames.HEADER, ReplayNames.WEEK);
    if (version >= 3) response.header(ReplayDetails.HEADER, "7").header(ReplayPrecision.HEADER, "1")
        .header(ReplayPrecision.BARS_HEADER, "1");
    if (version >= 4) response.header(RealViewPacket.HEADER, "1");
    return new ReplayRelay.Capabilities(response.build());
  }

  private static byte[] payload(ReplayUpload upload) throws Exception {
    var field = ReplayUpload.class.getDeclaredField("bytes");
    field.setAccessible(true);
    return (byte[])field.get(upload);
  }

  private static ReplayUpload prepare(ReplayClip clip, ReplayRelay.Capabilities caps, boolean delayed) throws Exception {
    var upload = ReplayUpload.prepare(clip, 3, 5, delayed ? null : caps);
    upload.begin(0);
    if (delayed) assertEquals(ReplayUpload.Action.WAIT, upload.next(null, 10));
    assertEquals(ReplayUpload.Action.SEND, upload.next(caps, 20));
    return upload;
  }

  private static ReplayClip fighters() {
    var clip = ReplayFixture.multiPvpClip(243);
    clip.rich = clip.localMotion = true;
    for (int i = 0; i < 10; i++) clip.names.remember(25 + i, "Fighter " + i, 80);
    clip.names.remember(101, "Bystander", 42);
    var hit = clip.frames.get(clip.frameAt(4100)).state;
    hit.hitPlayer = 25;
    hit.hit = new int[] {0, 7};
    clip.crowd.shots.add(new ReplayCrowd.Shot(7000, 888, 0, 600, 3225, 3220, 3223, 3218, null, true));
    return clip;
  }

  private static ReplayClip publicOnly(byte[] data, ReplayRelay.Capabilities caps) throws Exception {
    assertTrue(data.length <= caps.limit);
    var clip = ReplayCodec.decode(data);
    assertTrue(ReplayCodec.validRelayPayload(clip));
    assertEquals(caps.details ? ReplayClip.BEFORE : ReplayClip.LEGACY_BEFORE, clip.eventTime());
    assertTrue(clip.sharedNames.empty());
    assertFalse(ReplayPrecision.hasBars(data));
    for (var pose : clip.crowd.frames)
      for (var member : pose.members) assertTrue(member.model >= 0);
    for (var frame : clip.frames) assertEquals(-1, frame.state.hitPlayer);
    for (var shot : clip.crowd.shots) assertEquals(888, shot.effect);
    return clip;
  }

  @Test public void delayedStandardOrSmallRelayCannotAcquirePlayersEvenAfter413() throws Exception {
    var clip = fighters();
    byte[] original = ReplayCodec.encodePrivate(clip);
    for (int limit : new int[]{20480, 8192}) for (int version : new int[]{3, 2, 1, 0}) {
      var caps = caps(limit, false, version);
      for (boolean delayed : new boolean[]{true, false}) {
        var upload = prepare(clip, caps, delayed);
        byte[] sent = payload(upload);
        var replay = publicOnly(sent, caps);
        assertEquals(caps.rich ? 1 : 0, replay.crowd.shots.size());
        assertEquals(ReplayUpload.Action.SEND, upload.response(413));
        byte[] retry = payload(upload);
        assertTrue(retry.length < sent.length);
        publicOnly(retry, caps);
        assertEquals(ReplayUpload.Action.REJECTED, upload.response(413));
        assertArrayEquals(original, ReplayCodec.encodePrivate(clip));
      }
    }
  }

  @Test public void delayedModernRelayKeepsNpcShotsAndOmitsPlayerShotsAndBars() throws Exception {
    var clip = fighters();
    for (var frame : clip.crowd.frames)
      for (var m : frame.members) if (m.model < 0) m.actor.playerBar = 17;
    clip.pov = RealViewPacketTest.view();
    var caps = caps(80000, false, 4);
    var upload = prepare(clip, caps, true);
    var packet = RealViewPacket.forUpload(payload(upload), true);
    assertNotNull(packet.companion);
    assertEquals(1, publicOnly(packet.base, caps).crowd.shots.size());
    assertArrayEquals(payload(prepare(clip, caps, false)), payload(upload));
    assertEquals(ReplayUpload.Action.SEND, upload.response(413));
    assertArrayEquals(packet.base, payload(upload));
    assertEquals(ReplayUpload.Action.SEND, upload.response(413));
    publicOnly(payload(upload), caps);
  }

  @Test public void delayedNoPvpKeepsNpcShotsBeyondTheLegacyBase() throws Exception {
    var clip = fighters();
    clip.crowd.shots.clear();
    for (int i = 0; i < 700; i++) {
      boolean npc = i % 2 == 0;
      clip.crowd.shots.add(new ReplayCrowd.Shot(i * 20, npc ? 888 : 444, 0, 600, 3225, 3220,
          3223, 3218, npc ? null : "Fighter 0", npc).tracking(npc ? ReplayCrowd.Shot.LOCAL : 25));
    }
    var caps = caps(20480, false, 3);
    byte[] sent = payload(prepare(clip, caps, true));
    var replay = publicOnly(sent, caps);
    assertEquals(350, replay.crowd.shots.size());
    assertEquals(13960, replay.crowd.shots.get(349).time);
    assertEquals(ReplayCrowd.Shot.LOCAL, replay.crowd.shots.get(349).target);
    assertArrayEquals(payload(prepare(clip, caps, false)), sent);
  }

  @Test public void delayedSmallRelayReprojectsDenseAndMediumRostersAgainstItsRealLimit() throws Exception {
    var caps = caps(8192, true, 3);
    var medium = ReplayPrecisionTest.measured(10);
    var random = new java.util.Random(42426);
    for (var frame : medium.crowd.frames) for (var member : frame.members) {
      var actor = member.actor;
      actor.yaw = random.nextInt(2048);
      actor.seq = random.nextInt(1500);
      actor.frame = random.nextInt(10);
      actor.playerBar = frame.time < 5000 ? 16 : 21;
      actor.motion = null;
      actor.spots = null;
    }
    int size = payload(prepare(medium, caps(80000, true, 3), false)).length;
    assertTrue(size > caps.limit && size < ReplayCodec.STANDARD_LIMIT);
    for (var clip : Arrays.asList(BattleFixture.record(700), medium)) {
      byte[] original = ReplayCodec.encodePrivate(clip);
      for (boolean delayed : new boolean[]{true, false}) {
        var upload = prepare(clip, caps, delayed);
        byte[] sent = payload(upload);
        assertTrue(sent.length <= caps.limit);
        var first = ReplayCodec.decode(sent);
        assertTrue(ReplayCodec.validRelayPayload(first));
        assertFalse(first.crowd.frames.isEmpty());
        if (clip == medium) assertTrue(ReplayPrecision.hasBars(sent));
        assertEquals(ReplayUpload.Action.SEND, upload.response(413));
        byte[] retry = payload(upload);
        assertTrue(retry.length <= sent.length / 2);
        assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(retry)));
        assertArrayEquals(original, ReplayCodec.encodePrivate(clip));
      }
    }
  }

  @Test public void noPvpStillRejectsIncompatiblePkAfterHandshake() throws Exception {
    var upload = ReplayUpload.prepare(ReplayPlayerBarsTest.pk(), 3, 5, null);
    upload.begin(0);
    assertEquals(ReplayUpload.Action.REJECTED, upload.next(caps(20480, false, 3), 1));
  }

  @Test public void delayedOlderOffersKeepNamedFightersAndTheirSupportedHpAndMotion() throws Exception {
    for (boolean sparse : new boolean[]{true, false}) {
      var clip = BattleFixture.record(sparse ? 4 : 700);
      if (sparse) clip.crowd.frames.removeIf(f -> f.time % 2000 != 0);
      for (var frame : clip.crowd.frames) for (var member : frame.members)
        if (member.model < 0) member.actor.playerBar = member.key % 27 + 1;
      byte[] original = ReplayCodec.encodePrivate(clip);
      for (int limit : new int[]{8192, 20480}) for (int version : new int[]{2, 3}) {
        var known = caps(limit, true, version);
        byte[] direct = payload(prepare(clip, known, false));
        byte[] late = payload(prepare(clip, known, true));
        var replay = ReplayCodec.decode(late);
        assertEquals("Ember 15", replay.sharedNames.get(0));
        assertEquals(known.playerBars, ReplayPrecision.hasBars(late));
        assertArrayEquals("sparse=" + sparse + " limit=" + limit + " version=" + version, direct, late);
      }
      assertArrayEquals(original, ReplayCodec.encodePrivate(clip));
    }
  }

  @Test public void delayedLegacyPvpCutsTheWindowBeforeLimitingShots() throws Exception {
    var clip = fighters();
    clip.crowd.shots.clear();
    for (int i = 0; i < 700; i++) {
      boolean npc = i % 4 >= 2;
      String fighter = npc ? null : i % 4 == 0 ? "Fighter 0" : "Bystander";
      clip.crowd.shots.add(new ReplayCrowd.Shot(i * 20 + 10, npc ? 888 : i % 4 == 0 ? 445 : 446,
          0, 600, 3224, 3222, 3223, 3218, fighter, npc));
    }
    for (int version : new int[]{0, 1, 2}) {
      var known = caps(8192, true, version);
      byte[] late = payload(prepare(clip, known, true));
      var shots = ReplayCodec.decode(late).crowd.shots;
      assertEquals(known.rich ? 350 : 137, shots.size());
      assertEquals(known.rich ? 234 : 0, shots.stream().filter(s -> s.effect == 888).count());
      assertFalse(shots.stream().anyMatch(s -> s.effect == 446));
      assertArrayEquals(payload(prepare(clip, known, false)), late);
    }
  }

  @Test public void delayedOlderWindowDoesNotKeepPlayersWhenTheOpponentHasLeft() throws Exception {
    var clip = fighters();
    for (int i = 0; i < clip.crowd.frames.size(); i++) {
      var frame = clip.crowd.frames.get(i);
      if (frame.time < 2600 || frame.members.length == 0) continue;
      clip.crowd.frames.set(i, new ReplayCrowd.Frame(frame.time,
          Arrays.copyOfRange(frame.members, 1, frame.members.length)));
    }
    var known = caps(8192, true, 2);
    for (boolean delayed : new boolean[]{false, true}) {
      var replay = ReplayCodec.decode(payload(prepare(clip, known, delayed)));
      assertTrue(replay.sharedNames.empty());
      assertTrue(replay.crowd.frames.isEmpty());
      for (var shot : replay.crowd.shots) assertEquals(888, shot.effect);
    }
  }

  @Test public void returningOnlyAfterDeathDoesNotExtendAnEarlierFightersPermission() throws Exception {
    var clip = fighters();
    var returning = clip.crowd.frames.get(1).members[9];
    for (int i = 0; i < clip.crowd.frames.size(); i++) {
      var frame = clip.crowd.frames.get(i);
      if (frame.time >= 2600 && frame.members.length == 10)
        clip.crowd.frames.set(i, new ReplayCrowd.Frame(frame.time, Arrays.copyOf(frame.members, 9)));
    }
    clip.crowd.frames.add(new ReplayCrowd.Frame(10500, new ReplayCrowd.Member[]{returning}));
    var known = caps(20480, true, 2);
    for (boolean delayed : new boolean[]{false, true}) {
      var replay = ReplayCodec.decode(payload(prepare(clip, known, delayed)));
      assertEquals("Fighter 0", replay.sharedNames.get(0));
      assertEquals(-1, replay.sharedNames.uniqueSlot("Fighter 9"));
      assertFalse(replay.crowd.shots.stream().anyMatch(shot -> shot.effect == 59));
    }
  }
}
