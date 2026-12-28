package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.zip.CRC32;
import org.junit.Test;

public class FlightCanonicalRewriteTest {
  @Test public void delayedNpcIdentifiersNeverCollideWithActorOrMemberReferences() {
    var npc = new KillCamRuntime.NpcData();
    npc.id = 65535;
    long model = ReplayImpacts.identity(npc);
    for (int n : new int[]{0, 65535}) {
      npc.index = n;
      npc.crowdKey = -1;
      long slot = ReplayImpacts.identity(npc);
      npc.crowdKey = n;
      long both = ReplayImpacts.identity(npc);
      npc.index = -1;
      long crowd = ReplayImpacts.identity(npc);
      assertTrue(ReplayImpacts.same(slot, both));
      assertTrue(ReplayImpacts.same(both, crowd));
      assertFalse(ReplayImpacts.same(slot, crowd));
      for (long ref : new long[]{model, ReplayFlightIndex.LOCAL, ReplayFlightIndex.NONE, ReplayFlightIndex.memberRef(n)}) {
        assertFalse(ReplayImpacts.same(both, ref));
        assertFalse(ReplayImpacts.same(slot, ref));
        assertFalse(ReplayImpacts.same(crowd, ref));
      }
    }
  }

  @Test public void allOriginalLaunchClassificationsAndTravelMappingsAreUnchanged() {
    CRC32 crc = new CRC32();
    for (int id = 0; id <= 65535; id++) {
      crc.update(ReplayLaunch.held(id) ? 1 : 0);
      int travel = ReplayLaunch.singleArrow(id);
      for (int shift = 24; shift >= 0; shift -= 8) crc.update(travel >>> shift & 255);
    }
    assertEquals(3301332081L, crc.getValue());
  }

  @Test public void normalizedEndpointIdentitiesDistinguishLocalNpcAndCrowdMember() {
    var clip = ReplayFixture.clip(243);
    var frame = clip.frames.stream().filter(f -> f.state.shot != null).findFirst().orElseThrow();
    var shot = frame.state.shot;
    var npc = frame.state.npc;
    shot.outgoing = true;
    shot.dx = npc.actor.x - frame.state.actor.x;
    shot.dy = npc.actor.y - frame.state.actor.y;
    npc.index = 9;
    npc.crowdKey = 0;
    var outgoing = ReplayFlightIndex.Event.base(clip, frame);
    assertEquals(ReplayFlightIndex.LOCAL, outgoing.from);
    assertEquals(ReplayImpacts.identity(npc), outgoing.to);
    assertEquals(0, ReplayFlightIndex.memberKey(outgoing.backup));
    assertNotEquals(ReplayFlightIndex.NONE, outgoing.backup);
    shot.outgoing = false;
    var incoming = ReplayFlightIndex.Event.base(clip, frame);
    assertEquals(outgoing.to, incoming.from);
    assertEquals(ReplayFlightIndex.LOCAL, incoming.to);
    assertEquals(ReplayFlightIndex.NONE, incoming.backup);
    var crowd = new ReplayCrowd.Shot(frame.time, 98, 0, 600, 3223, 3218, 3224, 3217).tracking(0);
    var event = ReplayFlightIndex.Event.crowd(clip, crowd, ReplayFlightIndex.Kind.RECORDED);
    assertEquals(0, event.member());
    assertNotEquals(event.to, outgoing.to);
    assertNotEquals(event.to, incoming.to);
    assertNotEquals(event.to, ReplayFlightIndex.NONE);
  }

  @Test public void measuredEventRetainsOriginalLaunchWhenTheFirstMillisecondIsReplaced() {
    var clip = ReplayFixture.clip(243);
    clip.pov = new PovTrack();
    var shots = clip.pov.rows(PovTrack.PROJECTILE);
    int effect = net.runelite.api.gameval.SpotanimID.IRON_ARROW_TRAVEL;
    for (int[] sample : new int[][] {{1000,0},{1000,1},{1040,3},{1100,6},{1200,10}})
      shots.add(new PovTrack.Row(sample[0], new int[] {1,effect,sample[1],10,sample[1] * 2,0,100,100}));
    var event = PovProjectiles.paths(clip).get(0);
    assertEquals(ReplayFlightIndex.Kind.MEASURED, event.kind);
    assertEquals(1000, event.launch);
    assertEquals(1, event.first().v[PovProjectiles.AGE]);
    assertEquals(200, event.duration());
    assertEquals(200, event.assetDuration());
    assertTrue(event.complete(clip));
    var flight = FlightFixture.flight(clip, event, null);
    assertTrue(flight.measured());
    assertEquals(0, flight.modelAge(0));
  }

  @Test public void impactAlignmentIsSeekStableAndNeverUsesInferredFlightAsEvidence() {
    var clip = new ReplayClip();
    clip.origin = new ReplayClip.Location(0, 0, 100, 100, null);
    var shot = new ReplayCrowd.Shot(1000, 55, 0, 600, 101, 100, 100, 100)
        .tracking(ReplayCrowd.Shot.LOCAL);
    clip.crowd.shots.add(shot);
    var hit = new KillCamRuntime.State();
    hit.actor = new KillCamRuntime.ActorData();
    hit.actor.x = hit.actor.y = 100;
    hit.hit = new int[] {0,20};
    clip.frames.add(new ReplayClip.Frame(1640, 0, hit));
    var plan = new ReplayFlightIndex(clip);
    var recorded = plan.all.get(0);
    var inferred = ReplayFlightIndex.Event.crowd(clip, shot, ReplayFlightIndex.Kind.BOW);
    plan.all.add(inferred);
    for (int seek = 0; seek < 3; seek++) {
      ReplayImpacts.align(clip, plan);
      assertEquals(640, recorded.playDuration());
      assertEquals(600, inferred.playDuration());
      assertEquals(600, recorded.duration());
    }
    clip.frames.add(new ReplayClip.Frame(1680, 0, hit));
    ReplayImpacts.align(clip, plan);
    assertEquals(600, recorded.playDuration());
    clip.frames.remove(1);
    ReplayImpacts.align(clip, plan);
    assertEquals(640, recorded.playDuration());
    assertEquals(600, shot.duration);
  }
}
