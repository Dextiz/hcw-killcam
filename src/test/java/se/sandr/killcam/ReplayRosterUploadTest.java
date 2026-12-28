package se.sandr.killcam;

import static org.junit.Assert.*;

import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.Test;

public class ReplayRosterUploadTest {
  private static ReplayRelay.Capabilities relay(boolean pvp) {
    return relay(pvp, false, false);
  }

  private static ReplayRelay.Capabilities relay(boolean pvp, boolean pk, boolean bars) {
    return relay(pvp, pk, bars, false);
  }

  private static ReplayRelay.Capabilities relay(boolean pvp, boolean pk, boolean bars, boolean view) {
    var request = new Request.Builder().url("https://relay.example.test/events").build();
    var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(204).message("OK").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
        .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
        .header(ReplayPrecision.HEADER, "1").header("HCW-PvP", pvp ? "1" : "0")
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
    if (pk) response.header("HCW-PK", "1");
    if (bars) response.header(ReplayPrecision.BARS_HEADER, "1");
    if (view) response.header(RealViewPacket.HEADER, "1");
    return new ReplayRelay.Capabilities(response.build());
  }

  private static byte[] payload(ReplayUpload upload) throws Exception {
    var field = ReplayUpload.class.getDeclaredField("bytes");
    field.setAccessible(true);
    return (byte[]) field.get(upload);
  }

  private static ReplayClip barTransitions() {
    var clip = ReplayFixture.multiPvpClip(243);
    clip.rich = clip.localMotion = true;
    var outfits = clip.crowd.frames.get(1).members;
    clip.crowd.frames.clear();
    clip.crowd.shots.clear();
    var random = new java.util.Random(42426);
    for (int t = 0; t <= clip.duration; t += 100) {
      var members = new ReplayCrowd.Member[19];
      for (int i = 0; i < members.length; i++) {
        var actor = new KillCamRuntime.ActorData();
        actor.x = i == 0 ? 3220 : 3225 + i % 5;
        actor.y = i == 0 ? 3218 : 3219 + i / 5;
        actor.yaw = random.nextInt(2048);
        actor.seq = random.nextInt(1500);
        actor.frame = random.nextInt(12);
        if (i == 0) {
          actor.playerBar = t < 9500 ? 25 : t < 9900 ? 4 : -1;
          if (t == 9500) actor = actor.withBar(4, 40, 25);
        }
        members[i] = new ReplayCrowd.Member(25 + i, i < 10 ? outfits[i].model : 263 + i, actor);
      }
      clip.crowd.frames.add(new ReplayCrowd.Frame(t, members));
    }
    for (var frame : clip.frames) {
      if (frame.time >= 9700) frame.state.max_hp = 51;
      if (frame.time >= 9900) frame.state.npc.hp = frame.state.npc.scale = -1;
    }
    for (int i = 0; i < 700; i++) clip.crowd.shots.add(new ReplayCrowd.Shot(i * 20,
        50 + random.nextInt(20), 0, 600, 3224 + random.nextInt(6), 3218 + random.nextInt(6),
        3223, 3218, null, true));
    return clip;
  }

  private static void verifyBars(byte[] data, int budget) throws Exception {
    assertTrue(data.length <= budget);
    var shown = ReplayCodec.decode(data);
    assertTrue(ReplayCodec.validRelayPayload(shown));
    var raster = new ReplayRaster();
    var scene = new ReplayScene(shown);
    scene.assets();
    var playback = new ReplayPlayback(shown, 0);
    for (int t : new int[]{9899, 9900, 9999, 9539, 9540, 9699, 9700, 9900}) {
      int index = shown.crowd.frameAt(t);
      var frame = shown.crowd.frames.get(index);
      var actor = frame.members[shown.crowd.playerIndex(index, 0)].actor;
      assertEquals("max HP at " + t, t < 9700 ? 50 : 51, shown.healthAt(t).max);
      assertEquals("player at " + t, t < 9540 ? 25 : t < 9900 ? 4 : -1, actor.barAt(t - frame.time));
      assertEquals("NPC at " + t, t < 9900 ? 4 : -1, shown.frames.get(shown.frameAt(t)).state.npc.hp);
      scene.renderPixels(raster, 1, t, playback);
      int bars = 0;
      for (int pixel : raster.rgb) if (pixel == 0xff00 || pixel == 0xff0000) bars++;
      assertEquals("bar pixels at " + t, t < 9900 ? 300 : 0, bars);
    }
  }

  @Test public void hpTransitionsSurviveStandardAndRetryProjection() throws Exception {
    var clip = barTransitions();
    var upload = ReplayUpload.prepare(clip, 3, 5, relay(true, true, true));
    byte[] full = payload(upload);
    assertTrue(full.length > ReplayCodec.STANDARD_LIMIT);
    verifyBars(full, ReplayCodec.LIMIT);
    assertEquals(ReplayUpload.Action.SEND, upload.response(413));
    verifyBars(payload(upload), ReplayCodec.STANDARD_LIMIT);
    verifyBars(BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT), ReplayCodec.STANDARD_LIMIT);
    verifyBars(BattleReplayTest.send(clip, ReplayCodec.LEGACY_RELAY_LIMIT), ReplayCodec.LEGACY_RELAY_LIMIT);
    var legacy = ReplayCodec.decode(ReplayCodec.legacyCopy(ReplayCodec.decode(full), ReplayCodec.LEGACY_RELAY_LIMIT));
    assertFalse(legacy.rich);
    assertEquals(7000, legacy.eventTime());
    assertEquals(4, legacy.frames.get(legacy.frameAt(6899)).state.npc.hp);
    assertEquals(-1, legacy.frames.get(legacy.frameAt(6900)).state.npc.hp);
  }

  @Test public void filteredPlayersCannotAffectBarTimingOrBytes() throws Exception {
    var clip = barTransitions();
    clip.combatants.remove(26);
    byte[] expected = BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT);
    for (var frame : clip.crowd.frames) frame.members[1].actor.playerBar = frame.time / 100 % 31;
    assertArrayEquals(expected, BattleReplayTest.send(clip, ReplayCodec.STANDARD_LIMIT));
  }

  @Test public void pkRetryPreservesTheExactHealingTimeForBothHandshakes() throws Exception {
    var caps = relay(true, true, true, true);
    for (boolean delayed : new boolean[]{false, true}) {
      var upload = ReplayUpload.prepare(ReplayPlayerBarsTest.pk(), 1, 1, delayed ? null : caps);
      upload.begin(0);
      assertEquals(ReplayUpload.Action.SEND, upload.next(caps, 1));
      byte[] original = payload(upload);
      assertEquals(ReplayUpload.Action.SEND, upload.response(413));
      assertTrue(payload(upload).length <= original.length / 2);
      for (byte[] bytes : new byte[][]{original, payload(upload)}) {
        var clip = ReplayCodec.decode(bytes);
        for (int t : new int[]{3399, 3400, 3599, 3600, 3399}) {
          int index = clip.crowd.frameAt(t);
          var frame = clip.crowd.frames.get(index);
          var actor = frame.members[clip.crowd.playerIndex(index, 0)].actor;
          assertEquals("PK bar at " + t, t < 3400 ? 6 : 20, actor.barAt(t - frame.time));
        }
      }
    }
  }

  @Test public void pkHitsKeepHpThroughUploadAndOnlyUseLegacyBytesForOlderRelays() throws Exception {
    var clip = ReplayPlayerBarsTest.pk();
    byte[] full = BattleReplayTest.send(clip,ReplayCodec.LIMIT);
    for (boolean supported : new boolean[]{true,false}) {
      var known = relay(true,true,supported);
      for (boolean delayed : new boolean[]{true,false}) {
        var upload = ReplayUpload.prepare(clip,3,5,delayed ? null : known);
        upload.begin(1000);
        assertEquals(ReplayUpload.Action.SEND,upload.next(known,1100));
        assertArrayEquals(supported ? full : ReplayPrecision.withoutBars(full),payload(upload));
        assertEquals(supported,ReplayPrecision.hasBars(payload(upload)));
        assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(payload(upload))));
      }
    }
  }

  @Test public void narrowerRetryKeepsHpOnTheSurvivingPlayers() throws Exception {
    var c = BattleFixture.record(700);
    for (var frame : c.crowd.frames) for (var m : frame.members)
      if (m.model < 0) m.actor.playerBar = m.key % 31;
    var upload = ReplayUpload.prepare(c,3,5,relay(true,true,true));
    var wide = ReplayCodec.decode(payload(upload));
    assertEquals(ReplayUpload.Action.SEND,upload.response(413));
    var narrow = ReplayCodec.decode(payload(upload));
    assertTrue(ReplayPrecision.hasBars(payload(upload)));
    assertTrue(payload(upload).length <= ReplayCodec.STANDARD_LIMIT);
    for (var frame : narrow.crowd.frames) for (var m : frame.members) {
      if (m.model >= 0) continue;
      int at = wide.crowd.frameAt(frame.time);
      var same = wide.crowd.frames.get(at).members[wide.crowd.playerIndex(at,m.key)];
      assertEquals(same.actor.playerBar,m.actor.playerBar);
    }
  }

  @Test public void smallRetryRebuildsBarsInTheThinnedRoster() throws Exception {
    for (int players : new int[]{1,2,3,10}) {
      var clip = ReplayPrecisionTest.measured(players);
      for (var frame : clip.crowd.frames) for (var m : frame.members)
        if (m.model < 0) m.actor.playerBar = m.key % 31;
      var upload = ReplayUpload.prepare(clip,3,5,relay(true,true,true));
      byte[] full = payload(upload);
      assertEquals(ReplayUpload.Action.SEND,upload.response(413));
      assertTrue(payload(upload).length < full.length);
      var shown = ReplayCodec.decode(payload(upload));
      assertTrue(ReplayCodec.validRelayPayload(shown));
      assertTrue(ReplayPrecision.hasBars(payload(upload)));
      assertEquals(25,shown.crowd.frames.get(0).members[0].actor.playerBar);
    }
  }

  @Test public void delayedAndImmediateNegotiationMatchTheIndependentEncoder() throws Exception {
    var clip = BattleFixture.record(700);
    clip.combatants.remove(49);
    byte[] expected = BattleReplayTest.send(clip, ReplayCodec.LIMIT);
    var known = relay(true);
    for (boolean delayed : new boolean[]{true, false}) {
      var upload = ReplayUpload.prepare(clip, 3, 5, delayed ? null : known);
      upload.begin(1000);
      assertEquals(ReplayUpload.Action.SEND, upload.next(known, 1100));
      assertArrayEquals(expected, payload(upload));
      assertEquals(ReplayUpload.Action.SEND, upload.response(413));
      assertArrayEquals(ReplayCodec.standardCopy(ReplayCodec.decode(expected)), payload(upload));
      assertEquals(ReplayUpload.Action.REJECTED, upload.response(413));
    }
  }

  @Test public void namesAndMotionSupportDoNotGrantPermissionToShareFighters() throws Exception {
    var clip = ReplayPrecisionTest.measured(10);
    for (int i = 0; i < 10; i++) clip.names.remember(25 + i, "Fighter " + i, 80);
    var upload = ReplayUpload.prepare(clip, 3, 5, relay(false));
    var shared = ReplayCodec.decode(payload(upload));
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertTrue(shared.sharedNames.empty());
    for (var frame : shared.crowd.frames)
      for (var member : frame.members) assertTrue(member.model >= 0);
  }

  @Test public void onlyNegotiatedOwnRecordingsGetAPublicViewIncludingALateHandshake() throws Exception {
    var modern = relay(true,true,true,true);
    var previous = relay(true,true,true);
    for(boolean delayed : new boolean[]{true,false}){
      for(var caps : new ReplayRelay.Capabilities[]{modern, previous, relay(true,true,false,true)}) {
        var clip = ReplayPrecisionTest.measured(3);
        assertTrue(clip.isOwnRecording());
        clip.pov = RealViewPacketTest.view();
        var upload = ReplayUpload.prepare(clip,3,7,delayed?null:caps);
        upload.begin(42);
        if(delayed) assertEquals(ReplayUpload.Action.WAIT, upload.next(null,43));
        assertEquals(ReplayUpload.Action.SEND, upload.next(caps,44));
        byte[] sent = payload(upload);
        assertTrue(sent.length <= caps.limit);
        var packet = RealViewPacket.forUpload(sent,caps==modern);
        assertTrue(ReplayCodec.validRelayPayload(ReplayCodec.decode(packet.base)));
        if(caps==modern) {
          assertNotNull(packet.companion);
          assertEquals(0,PovTrack.playable(packet.companion,packet.base).total(PovTrack.DOTS));
          assertThrows(java.io.IOException.class,()->RealViewPacket.forUpload(sent,false));
          assertEquals(ReplayUpload.Action.RETRY_LATER,upload.response(502));
          assertArrayEquals(sent,payload(upload));
          assertEquals(ReplayUpload.Action.SEND,upload.response(413));
          assertArrayEquals(packet.base,payload(upload));
        } else assertNull(packet.companion);
        assertEquals(ReplayUpload.Action.SENT,upload.response(204));
      }
    }
  }
}
