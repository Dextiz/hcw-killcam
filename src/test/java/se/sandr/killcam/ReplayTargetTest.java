package se.sandr.killcam;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;

public class ReplayTargetTest {
  private static ReplayClip moving() {
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    for (var frame : clip.frames) {
      frame.state.hit = null;
      frame.state.shot = null;
      frame.state.actor.x = 3221 + Math.min(5,Math.max(0,(frame.time-5000)/400));
    }
    return clip;
  }

  private static ReplayCrowd.Shot shot(int effect, int duration, int target) {
    return new ReplayCrowd.Shot(5000, effect, 0, duration, 3229, 3220, 3221, 3218, null, true)
        .tracking(target);
  }

  private static byte[] send(ReplayClip clip) throws Exception {
    ReplayDetails details = new ReplayDetails(clip);
    ReplayNames names = ReplayNames.fighters(clip);
    byte[] events = ReplayCodec.encodeForRelay(clip,true,ReplayCodec.LIMIT-names.bytes(),true,details);
    return details.wrap(names.share(events,ReplayCodec.LIMIT),true,ReplayCodec.LIMIT);
  }

  @Test public void movingVictimAndTileStrikeAfterSaveAndUpload() throws Exception {
    var clip = moving();
    clip.frames.get(clip.frameAt(7000)).state.hit = new int[]{0,26};
    clip.crowd.shots.add(shot(54,1920,ReplayCrowd.Shot.LOCAL));
    clip.crowd.shots.add(shot(55,1920,ReplayCrowd.Shot.TILE));
    byte[] privateData = ReplayCodec.encodePrivate(clip);
    var file = ReplayCodec.decode(privateData);
    SavedTracks.restore(file,privateData,SavedTracks.encode(clip,privateData));
    byte[] payload = send(file);
    var shared = ReplayCodec.decode(payload);
    assertTrue(ReplayCodec.validRelayPayload(shared));
    assertEquals(ReplayDetails.HCW,ReplayDetails.kind(payload));
    for (var replay : new ReplayClip[]{clip,file,shared}) {
      assertEquals(2,replay.crowd.shots.size());
      var orb = new ReplayMotion.Flight(replay,replay.crowd.shots.get(0),null);
      var tile = new ReplayMotion.Flight(replay,replay.crowd.shots.get(1),null);
      assertEquals(7000,orb.start + orb.duration);
      assertEquals(6920,tile.start + tile.duration);
      var pos = new ReplayMotion(replay,false).position(7000,replay.frames.get(replay.frameAt(7000)).state.actor,replay.origin);
      assertEquals(pos[0],orb.at(orb.duration)[0],.001f);
      assertEquals(pos[1],orb.at(orb.duration)[1],.001f);
      assertTrue(orb.at(orb.duration)[0] - tile.at(tile.duration)[0] > 4);
      assertArrayEquals(orb.at(1050),new ReplayMotion.Flight(replay,replay.crowd.shots.get(0),null).at(1050),.001f);
    }
    var old = ReplayCodec.decode(ReplayNames.withoutNames(ReplayDetails.inner(payload)));
    assertEquals(ReplayCrowd.Shot.TILE,old.crowd.shots.get(0).target);
  }

  @Test public void ambiguousImpactsAndPoisonKeepOriginalFlightClock() {
    var clip = moving();
    var one = shot(54,1920,ReplayCrowd.Shot.LOCAL);
    var two = shot(55,1960,ReplayCrowd.Shot.LOCAL);
    clip.crowd.shots.add(one);
    clip.crowd.shots.add(two);
    var frame = clip.frames.get(clip.frameAt(7000));
    frame.state.hit = new int[]{0,23};
    assertEquals(1920,new ReplayMotion.Flight(clip,one,null).duration);
    assertEquals(1960,new ReplayMotion.Flight(clip,two,null).duration);
    clip.crowd.shots.remove(two);
    frame.state.hit = new int[]{4,4};
    assertEquals(1920,new ReplayMotion.Flight(clip,one,null).duration);
    frame.state.hit = new int[]{0,21};
    clip.frames.get(clip.frameAt(6900)).state.hit = new int[]{0,6};
    assertEquals(1920,new ReplayMotion.Flight(clip,one,null).duration);
  }

  @Test public void sharedPvpOnlyUsesRemappedFighterAndNeverSendsUnrelatedTargets() throws Exception {
    var clip = ReplayFixture.multiPvpClip(243);
    clip.rich = clip.localMotion = true;
    clip.crowd.shots.clear();
    clip.crowd.shots.add(new ReplayCrowd.Shot(1000,54,0,500,3220,3219,3222,3218,"Fighter 0").tracking(25));
    clip.crowd.shots.add(new ReplayCrowd.Shot(1100,55,0,500,3220,3219,3222,3218,"Unrelated").tracking(65000));
    clip.crowd.shots.add(new ReplayCrowd.Shot(1200,56,0,500,3222,3218,3220,3219,"Fighter 0").tracking(-2));
    var shared = ReplayCodec.decode(send(clip));
    assertEquals(2,shared.crowd.shots.size());
    assertEquals(0,shared.crowd.shots.get(0).target);
    assertEquals(-2,shared.crowd.shots.get(1).target);
    var actor = shared.crowd.frames.get(shared.crowd.frameAt(1500));
    var expected = Arrays.stream(actor.members).filter(m -> m.key==0).findFirst().orElseThrow().actor;
    assertEquals(expected.x-shared.origin.x+ReplayGround.RADIUS+.5f,
        new ReplayMotion.Flight(shared,shared.crowd.shots.get(0),null).at(500)[0],.001f);
  }

  @Test public void directShotsFollowMovementAndDoNotSwitchToSameSpeciesNpc() {
    var clip = moving();
    var start = clip.frames.get(clip.frameAt(5000));
    var last = clip.frames.get(clip.frameAt(7000));
    var shot = new KillCamRuntime.ShotData();
    start.state.shot = shot;
    shot.id = 54;
    shot.dx = start.state.npc.actor.x - start.state.actor.x;
    shot.dy = start.state.npc.actor.y - start.state.actor.y;
    shot.duration = 1930;
    last.state.hit = new int[]{0,18};
    var local = new ReplayMotion(clip,false);
    var npc = new ReplayMotion(clip,true);
    var flight = new ReplayMotion.Flight(clip,start,local,npc,null);
    assertEquals(2000,flight.duration);
    var pos = local.position(7000,last.state.actor,clip.origin);
    assertEquals(pos[0],flight.at(2000)[0],.001f);
    assertEquals(pos[1],flight.at(2000)[1],.001f);
    shot.outgoing = true;
    last.state.hit = new int[]{1,18};
    start.state.npc.index = 300;
    last.state.npc.index = 301;
    assertEquals(1930,new ReplayMotion.Flight(clip,start,local,npc,null).duration);
    last.state.npc.index = 300;
    assertEquals(2000,new ReplayMotion.Flight(clip,start,local,npc,null).duration);
  }

  @Test public void measuredShotCountsAndPayloadSizes() throws Exception {
    for (int count : new int[]{0,25,100,350,ReplayCrowd.MAX_SHOTS}) {
      var clip = moving();
      var rng = new Random(3425);
      for(int i=0;i<count;i++) {
        int start=i*12000/count;
        clip.crowd.shots.add(new ReplayCrowd.Shot(start,54+rng.nextInt(16),rng.nextInt(5)*20,
            (20+rng.nextInt(60))*20,3214+rng.nextInt(20),3211+rng.nextInt(15),3221+rng.nextInt(5),3218,
            null,true).tracking(ReplayCrowd.Shot.LOCAL));
      }
      byte[] payload = send(clip);
      var decoded=ReplayCodec.decode(payload);
      assertEquals(count,decoded.crowd.shots.size());
      var compatible = ReplayCodec.decode(ReplayNames.withoutNames(ReplayDetails.inner(payload)));
      assertEquals(Math.min(350,count),compatible.crowd.shots.size());
      assertEquals(count,ReplayCodec.decode(ReplayCodec.encodePrivate(clip)).crowd.shots.size());
      if (count > 350) {
        byte[] corrupt = payload.clone();
        corrupt[4] = 127;
        assertThrows(java.io.IOException.class,() -> ReplayCodec.decode(corrupt));
        var last = decoded.crowd.shots.get(count-1);
        assertEquals(clip.crowd.shots.get(count-1).effect,last.effect);
        assertEquals(clip.crowd.shots.get(count-1).time,last.time);
      }
      assertTrue(decoded.crowd.shots.stream().allMatch(s -> s.target == ReplayCrowd.Shot.LOCAL));
      assertTrue(payload.length <= ReplayCodec.LIMIT);
      var scene = new ReplayScene(decoded);
      scene.prepareFlights();
      assertTrue(scene.assets().effects.length<=1024);
      System.out.println("Moving targets="+count+" bytes="+payload.length);
    }
  }
}
