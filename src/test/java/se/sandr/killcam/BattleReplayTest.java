package se.sandr.killcam;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;

public class BattleReplayTest {
  static byte[] send(ReplayClip clip, int limit) throws IOException {
    ReplayNames names = ReplayNames.fighters(clip);
    ReplayDetails info = new ReplayDetails(clip);
    byte[] events = ReplayCodec.encodeForRelay(clip, true, limit - names.bytes(), true, info);
    return info.wrap(names.share(events,limit),true,limit);
  }

  static void verify(ReplayClip clip, int numbers, int shots) {
    assertEquals(14000,clip.duration);
    assertEquals(10_000,clip.eventTime());
    assertEquals(0,clip.frames.get(clip.frameAt(10_000)).state.hp);
    assertEquals(shots,clip.crowd.shots.size());
    assertFalse(clip.crowd.frames.isEmpty());
    assertEquals(14000,clip.crowd.frames.get(clip.crowd.frames.size()-1).time);
    for (var frame : clip.crowd.frames) {
      assertEquals(numbers,Arrays.stream(frame.members).filter(m -> m.model < 0).count());
      assertEquals(numbers,Arrays.stream(frame.members).filter(m -> m.model >= 0).count());
      assertEquals(2*numbers,Arrays.stream(frame.members).map(m -> m.key).distinct().count());
    }
  }

  @Test public void capturesAndSharesFiftyPerTypeWithHomingAndEffects() throws Exception {
    assertEquals(80000, ReplayCodec.LIMIT);
    for (int shots : new int[]{BattleFixture.SHOTS,700}) {
      var c = BattleFixture.record(shots);
      byte[] local = ReplayCodec.encodePrivate(c);
      byte[] data = send(c, ReplayCodec.LIMIT);
      var shown = ReplayCodec.decode(data);
      System.out.println("Battle shots="+shots+" private="+local.length+" sent="+data.length
          +" precision="+ReplayPrecision.present(data)+" crowd="+shown.crowd.frames.size());
      verify(ReplayCodec.decode(local),50,shots);
      verify(shown,50,shots);
      assertTrue(data.length<=80000);
      assertTrue(ReplayCodec.validRelayPayload(shown));
      assertTrue(ReplayPrecision.present(data));
      assertNotNull(shown.items);
      assertNotNull(shown.levels.at(10_000));
      assertEquals("Ember 15",shown.sharedNames.get(0));
      assertEquals(91,shown.sharedNames.combat(0));
      assertTrue(shown.crowd.shots.stream().allMatch(s -> s.target == ReplayCrowd.Shot.LOCAL
          || s.target>=0 && shown.sharedNames.get(s.target)!=null));
      assertTrue(shown.crowd.shots.stream().anyMatch(s->s.target==ReplayCrowd.Shot.LOCAL && s.time+s.duration==10_000));
      assertTrue(shown.crowd.frames.stream().flatMap(f->Arrays.stream(f.members)).anyMatch(m -> m.actor.spots!=null));
      assertArrayEquals(data,send(c, ReplayCodec.LIMIT));
      var saved=ReplayCodec.decode(local);
      SavedTracks.restore(saved,local,SavedTracks.encode(c,local));
      var sharedAgain=ReplayCodec.decode(send(saved, ReplayCodec.LIMIT));
      verify(sharedAgain,50,shots);
      assertEquals("Ember 15",sharedAgain.sharedNames.get(0));
      assertEquals(91,sharedAgain.sharedNames.combat(0));
    }
  }

  @Test public void aNewObservationEveryClientCycleCannotExhaustTheTimelineBeforeDeath() throws Exception {
    var c = BattleFixture.record(700,20);
    verify(c,50,700);
    assertTrue(c.crowd.frames.size()<=ReplayCrowd.MAX_SNAPSHOTS);
    assertTrue(c.crowd.frames.stream().anyMatch(f -> f.time == ReplayClip.BEFORE));
    byte[] packet = send(c,ReplayCodec.LIMIT);
    assertTrue(packet.length <= 80000);
    verify(ReplayCodec.decode(packet),50,700);
  }

  @Test public void olderPeerOnlyReceivesATenPerTypeTrack() throws Exception {
    var c = BattleFixture.record(BattleFixture.SHOTS);
    byte[] data=send(c,20480);
    var old=ReplayCodec.decode(data);
    assertTrue(data.length<=20480);
    assertTrue(ReplayCodec.validRelayPayload(old));
    assertEquals("Ember 15",old.sharedNames.get(0));
    verify(old,10,old.crowd.shots.size());
    assertTrue(old.crowd.shots.size()>0);
    for (var m:old.crowd.frames.get(0).members)
      assertEquals(m.model<0,m.key<10);
  }

  @Test public void aFightAboveBudgetKeepsTheKillersFullMotionAndEveryParticipantsBaseTrack() throws Exception {
    var c = BattleFixture.record(700);
    java.util.Random random = new java.util.Random(373);
    for (var frame : c.crowd.frames)
      for (var member : frame.members) {
        member.actor.yaw = random.nextInt(2048);
        member.actor.motion = new KillCamRuntime.MotionData(random.nextInt(128),random.nextInt(128),
            819,random.nextInt(8),member.actor.motion.action);
      }
    byte[] full = ReplayCodec.encodePrivate(c);
    assertTrue(full.length > ReplayCodec.LIMIT);
    byte[] packet = send(c,ReplayCodec.LIMIT);
    assertTrue(packet.length <= 80000);
    var view = ReplayCodec.decode(packet);
    verify(view,50,700);
    assertTrue(ReplayPrecision.present(packet));
    assertEquals("Ember 15",view.sharedNames.get(0));
    for (var frame : view.crowd.frames) {
      var killer = Arrays.stream(frame.members).filter(m -> m.key == 0).findFirst().orElseThrow();
      assertNotNull(killer.actor.motion);
      assertEquals(819,killer.actor.motion.movement);
      assertEquals(c.crowd.frames.get(frame.time / 100).members[14].actor.motion.x,killer.actor.motion.x);
    }
    assertEquals(c.crowd.frames.stream().flatMap(f -> Arrays.stream(f.members)).filter(m -> m.actor.spots != null).count(),
        view.crowd.frames.stream().flatMap(f -> Arrays.stream(f.members)).filter(m -> m.actor.spots != null).count());
    System.out.println("Over budget private="+full.length+" sent="+packet.length);
  }

  @Test public void rejectsOverfullTracksAndKeepsBystandersLocal() throws Exception {
    for(boolean players:new boolean[]{false,true}){
      var c = BattleFixture.record(0);
      var a = c.crowd.frames.get(0).members;
      a[players ? 50 : 0] = new ReplayCrowd.Member(120,players ? -1 : 70,a[1].actor);
      assertThrows(IOException.class,()->ReplayCodec.encodePrivate(c));
    }
    var c = BattleFixture.record(BattleFixture.SHOTS);
    c.combatants.remove(49);
    var viewer=ReplayCodec.decode(send(c,ReplayCodec.LIMIT));
    assertEquals("Frost 25",ReplayCodec.decode(ReplayCodec.encodePrivate(c)).names.get(49));
    for (var m:viewer.crowd.frames.get(0).members)
      if (m.model<0) assertNotEquals("Frost 25",viewer.sharedNames.get(m.key));
    assertEquals(99,viewer.crowd.frames.get(0).members.length);
  }

  @Test public void evenATinyBattleRequiresAnOlderRosterProjection() throws Exception {
    var c = BattleFixture.record(0);
    c.crowd.frames.subList(1,c.crowd.frames.size()-1).clear();
    byte[] packet = send(c,ReplayCodec.LIMIT);
    assertTrue(packet.length < ReplayCodec.STANDARD_LIMIT);
    var current = ReplayCodec.decode(packet);
    verify(current,50,0);
    assertTrue(ReplayCodec.needsBattle(current,packet.length));
    byte[] standard = ReplayCodec.standardCopy(current);
    var previous = ReplayCodec.decode(standard);
    verify(previous,10,0);
    assertFalse(ReplayCodec.needsBattle(previous,standard.length));
    assertEquals("Ember 15",previous.sharedNames.get(0));
    assertNull(previous.sharedNames.get(10));
  }

  @Test public void modelBudgetPrioritizesOutfitsAndNeverBorrowsAnotherPlayersPose() {
    var c = BattleFixture.record(0);
    int number = 0;
    for (var frame : c.crowd.frames)
      for (var member : frame.members) member.actor.frame = number++;
    // A different NPC appears after the initial burst of unique poses.
    var last = c.crowd.frames.get(c.crowd.frames.size()-1).members;
    last[99] = new ReplayCrowd.Member(last[99].key, 71, last[99].actor);
    var scene = new ReplayScene(c);
    var poses = Arrays.stream(scene.assets().poses)
        .filter(p -> p.id >= ReplayScene.CROWD_MESH_START && p.id < ReplayMeshId.FLOOR.key(0))
        .toArray(CacheRequest.Pose[]::new);
    assertEquals(ReplayScene.MAX_DENSE_POSES,poses.length);
    assertTrue(Arrays.stream(poses).limit(10).anyMatch(p -> p.npc == 71));
    var player = ReplayPrecisionTest.triangle(1,1111);
    var npc = ReplayPrecisionTest.triangle(1,2222);
    scene.meshes.put(scene.crowdPose(0,0).mesh,player);
    scene.meshes.put(scene.crowdPose(0,50).mesh,npc);
    int index = c.crowd.frames.size()-1;
    assertSame(player,scene.crowdMesh(last[0].model,scene.crowdPose(index,0)));
    assertSame(npc,scene.crowdMesh(70,scene.crowdPose(index,50)));
    assertNull(scene.crowdMesh(71,scene.crowdPose(index,99)));
    assertNull(scene.crowdMesh(last[1].model,scene.crowdPose(index,1)));
  }

  @Test public void theLastFighterCanStillBeDrawnAndSelectedFromTheFront() {
    var raster = new ReplayRaster();
    var triangle = ReplayPrecisionTest.triangle(0,10010);
    int center = ReplayRaster.HEIGHT / 2 * ReplayRaster.WIDTH + ReplayRaster.WIDTH / 2;
    for (int yaw : new int[]{0,1024}) {
      raster.reset(10,10,100,0,0,1000);
      raster.targets.actor(-1,"Local",10,10);
      for(int i=0;i<100;i++) raster.targets.actor(i<50?70:-1,"Test "+i,10,10);
      assertEquals(101,raster.targets.current);
      raster.crowdMesh(triangle,null,0,java.util.Map.of(),10,10,0,yaw,true);
      assertEquals(yaw == 0 ? 101 : 0,raster.targets.pixels[center]);
    }
  }
}
