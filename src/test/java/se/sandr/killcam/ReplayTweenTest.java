package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.State;

public class ReplayTweenTest {
  private static ActorData actor(int frame) {
    ActorData actor = new ActorData();
    actor.x = 3224;
    actor.y = 3218;
    actor.seq = 808;
    actor.frame = frame;
    actor.motion = new MotionData(64, 64, -1, frame, false);
    return actor;
  }

  private static ReplayClip clip() {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.frames.clear();
    clip.crowd.frames.clear();
    clip.sceneChanges.clear();
    for (int time : new int[]{0, 100, 200, 300, 399, 400, 500, 600, 700, 800}) {
      State state = new State();
      state.actor = actor(time / 400);
      state.npc = new NpcData();
      state.npc.id = 260;
      state.npc.index = 25;
      state.npc.actor = actor(time / 400);
      clip.frames.add(new ReplayClip.Frame(time, 0, state));
      var player = new ReplayCrowd.Member(4, -1, actor(time / 400));
      var npc = new ReplayCrowd.Member(7, 42, actor(time / 400));
      clip.crowd.addVisibleFrame(time, time < 200 ? List.of(player, npc) : List.of(npc, player));
    }
    return clip;
  }

  @Test public void spansTheEntireRecordedPoseForPlayerAndOpponentEvenAfterSeeking() {
    ReplayScene scene = new ReplayScene(clip());
    scene.assets();
    for (boolean npc : new boolean[]{true, false}) {
      for (int t : new int[]{399, 100, 200, 0, 600, 400, 300, 200}) {
        ReplayTween pose = scene.poseAt(t, npc);
        assertEquals(t % 400 / 400f, pose.fraction(t), .00001f);
        assertSame(scene.poseAt(t / 400 * 400 + 400, npc), pose.next);
      }
    }
  }

  @Test public void crowdPoseFollowsIdentityRegardlessOfListOrderAndStopsAtNewSequence() {
    ReplayClip clip = clip();
    clip.crowd.frames.get(9).members[1].actor.seq = 836;
    ReplayScene scene = new ReplayScene(clip);
    scene.assets();
    assertSame(scene.crowdPose(0, 0), scene.crowdPose(2, 1));
    assertEquals(.5f, scene.crowdPose(2, 1).fraction(200), 0);
    assertSame(scene.crowdPose(5, 1), scene.crowdPose(0, 0).next);
    assertNull(scene.crowdPose(8, 1).next);
    assertNotNull(scene.crowdPose(8, 0).next);
  }

  @Test public void neverBlendsAcrossTeleportsRespawnsOrNewActors() {
    ReplayClip clip = clip();
    clip.frames.get(5).state.actor.x += 8;
    clip.frames.get(5).state.npc.index++;
    clip.crowd.frames.get(5).members[0].actor.x += 7;
    clip.crowd.frames.get(5).members[1] = new ReplayCrowd.Member(19, -1, actor(1));
    clip.frames.get(9).state.visible = false;
    ReplayScene scene = new ReplayScene(clip);
    scene.assets();
    assertNull(scene.poseAt(200, false).next);
    assertNull(scene.poseAt(200, true).next);
    assertNull(scene.crowdPose(2, 0).next);
    assertNull(scene.crowdPose(2, 1).next);
    assertNull(scene.poseAt(700, false).next);
  }

  @Test public void tileCrossingsStayContinuousAndHomingShotsFollowTheSamePath() {
    ReplayClip clip = clip();
    clip.crowd.frames.clear();
    for (int i = 0; i <= 8; i++) {
      var actor = actor(0);
      actor.motion = null;
      actor.x += i / 3;
      clip.crowd.addVisibleFrame(i * 100, List.of(new ReplayCrowd.Member(4, -1, actor)));
    }
    var motion = new ReplayCrowdMotion(clip);
    for (int time = 100; time <= 700; time += 20) {
      assertEquals(3224 + (time - 100) / 300f, motion.frames[time / 100][0].x(time), .0003f);
    }
    var shot = new ReplayCrowd.Shot(0, 54, 0, 360, 3220, 3218, 3224, 3218).tracking(4);
    var flight = new ReplayMotion.Flight(clip, shot, null);
    assertEquals(motion.frames[3][0].x(360) - clip.origin.x + ReplayGround.RADIUS + .5f,
        flight.at(360)[0], .001f);
    assertEquals(3224, motion.frames[0][0].x(0), 0);
    assertEquals(3226, motion.frames[8][0].x(800), 0);
  }

  @Test public void longHoldsDoNotAnticipateAnEventSeveralSecondsEarly() {
    ReplayTween pose = ReplayTween.append(null, 10, 0);
    ReplayTween.append(pose, 12, 3000);
    assertEquals(0, pose.fraction(2000), 0);
    assertEquals(.5f, pose.fraction(2700), 0);
  }

  @Test public void idleMovementUnderAnAttackDoesNotResetThePose() {
    ReplayClip clip = clip();
    int i = 0;
    for (ReplayClip.Frame frame : clip.frames) {
      frame.state.actor.motion = new MotionData(64, 64, -1, i++, true);
    }
    ReplayScene scene = new ReplayScene(clip);
    scene.assets();
    assertEquals(.5f, scene.poseAt(200, false).fraction(200), 0);
  }

  @Test public void scrollsOnReplayTimeWithoutMutatingTheSourceOrStaticTextures() {
    int[] pixels = new int[128 * 128];
    for (int i = 0; i < pixels.length; i++) pixels[i] = 0x800000 | i;
    var lava = new ReplayMesh.Texture(128, pixels, 1, 2);
    var fixed = new ReplayMesh.Texture(128, pixels);
    float u = 4.5f / 128, v = 12.5f / 128;
    assertEquals(pixels[12 * 128 + 4], lava.sample(u, v, 0));
    assertEquals(pixels[10 * 128 + 4], lava.sample(u, v, 20));
    assertEquals(pixels[11 * 128 + 4], lava.sample(u, v, 10));
    assertEquals(lava.sample(u, v, 0), lava.sample(u, v, 1280));
    assertEquals(lava.sample(u, v, 20), lava.sample(u, v, 1300));
    assertEquals(pixels[12 * 128 + 4], fixed.sample(u, v, 320));
    var cross = new ReplayMesh.Texture(128, pixels, 4, 2);
    assertEquals(pixels[12 * 128 + 6], cross.sample(u, v, 20));
    for (int i = 0; i < 128; i++) {
      float uv = i / 117f;
      assertEquals(lava.sample(.553f, uv, 79), lava.sample(.553f, uv, 12879));
    }
    var small = lava.forTriangle(new float[][]{{0,0},{1,0},{0,1}}, 256);
    assertTrue(small.animated && small.side < lava.side);
    assertNotEquals(small.sample(u, v, 0), small.sample(u, v, 320));
    assertEquals(small.sample(u, v, 0), small.sample(u, v, 1280));
  }
}
