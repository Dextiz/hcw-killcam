package se.sandr.killcam;

import static org.junit.Assert.*;

import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.Test;

public class ReplayRosterUploadTest {
  private static ReplayRelay.Capabilities relay(boolean pvp) {
    var request = new Request.Builder().url("https://relay.example.test/events").build();
    var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(204).message("OK").header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
        .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
        .header(ReplayPrecision.HEADER, "1").header("HCW-PvP", pvp ? "1" : "0")
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
    return new ReplayRelay.Capabilities(response.build());
  }

  private static byte[] payload(ReplayUpload upload) throws Exception {
    var field = ReplayUpload.class.getDeclaredField("bytes");
    field.setAccessible(true);
    return (byte[]) field.get(upload);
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
