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
    var request = new Request.Builder().url("https://relay.example.test/events").build();
    var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(204).message("OK").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
        .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
        .header(ReplayPrecision.HEADER, "1").header("HCW-PvP", pvp ? "1" : "0")
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
    if (pk) response.header("HCW-PK", "1");
    if (bars) response.header(ReplayPrecision.BARS_HEADER, "1");
    return new ReplayRelay.Capabilities(response.build());
  }

  private static byte[] payload(ReplayUpload upload) throws Exception {
    var field = ReplayUpload.class.getDeclaredField("bytes");
    field.setAccessible(true);
    return (byte[]) field.get(upload);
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
}
