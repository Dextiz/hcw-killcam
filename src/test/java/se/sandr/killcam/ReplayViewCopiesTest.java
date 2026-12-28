package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.*;

import java.util.List;
import java.util.UUID;
import org.junit.Test;
import se.sandr.killcam.RecentDeaths.Death;

public class ReplayViewCopiesTest {
  private static final long AT = 180_000;
  private static final UUID REMOTE = new UUID(0, 101);

  private static Death camera(UUID id, byte[] bytes, long time) throws Exception {
    var packet = RealViewPacket.received(bytes);
    return packet.entry(id, ReplayArchiveClient.decodePublic(packet), time, Long.MAX_VALUE, true);
  }

  private static Death original(boolean pk, byte[] bytes) throws Exception {
    var clip = recording(pk);
    var local = new Death(UUID.randomUUID(), clip, ReplayCodec.encode(clip), AT, Long.MAX_VALUE, true);
    local.shared = camera(local.id, bytes, AT);
    return local;
  }

  @Test public void onlyTheIdenticalConfirmedPublicCameraCanShareViewedState() throws Exception {
    for (boolean pk : new boolean[]{true, false}) {
      byte[] bytes = packet(recording(pk));
      Death own = original(pk, bytes);
      var copy = camera(REMOTE, bytes, AT + 15_000);
      assertSame(own.shared, ReplayViewCopies.match(List.of(own), copy));
      assertNull(ReplayViewCopies.match(List.of(own), own.shared));
      assertNull(ReplayViewCopies.match(List.of(own), camera(UUID.randomUUID(), bytes, AT)));
      assertNull(ReplayViewCopies.match(List.of(own), camera(REMOTE, bytes, AT + 90_001)));
      assertNull(ReplayViewCopies.match(List.of(own), camera(REMOTE, packet(recording(!pk)), AT)));
      assertNull(ReplayViewCopies.match(List.of(own.shared), copy));
      assertNull(ReplayViewCopies.match(List.of(own, original(pk, bytes)), copy));
      own.shared = null;
      assertNull(ReplayViewCopies.match(List.of(own), copy));
    }
  }

  @Test public void sameClipWithDifferentOrMissingCameraIsNotProof() throws Exception {
    var clip = recording(false);
    var bytes = packet(clip);
    var own = original(false, bytes);
    clip.pov.rows(PovTrack.CAM).clear();
    int[] eye = PovFixedTest.eye().clone();
    eye[3] = 8192;
    clip.pov.rows(PovTrack.CAM).add(new PovTrack.Row(0, eye));
    var other = camera(REMOTE, packet(clip), AT);
    assertArrayEquals(own.shared.data, other.data);
    assertFalse(java.util.Arrays.equals(own.shared.playbackPov(), other.playbackPov()));
    assertNull(ReplayViewCopies.match(List.of(own), other));
    assertNull(ReplayViewCopies.match(List.of(own), camera(REMOTE, own.shared.data, AT)));
  }

  @Test public void sameNameTimeAndRoleCannotOverrideDifferentReplayBytes() throws Exception {
    var own = original(false, packet(recording(false)));
    var clip = recording(false);
    clip.name = "Mega Hard";
    var copy = camera(REMOTE, packet(clip), AT);
    assertEquals(own.shared.player, copy.player);
    assertNotNull(copy.playbackPov());
    assertFalse(java.util.Arrays.equals(own.shared.data, copy.data));
    assertNull(ReplayViewCopies.match(List.of(own), copy));
  }
}
