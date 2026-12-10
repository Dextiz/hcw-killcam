package se.sandr.killcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.KillCamRuntime.State;

public class ReplayMotionTest {
  @Test public void capturesBothAnimationTracksAndKeepsThePreciseClipLocal() throws IOException {
    ReplayRecorder recorder = new ReplayRecorder();
    int marker = ReplayFixture.DEATH;
    for (int time = 0; time <= marker + ReplayClip.AFTER; time += 20) {
      Sample sample = ReplayFixture.sample(time, 243);
      sample.death = false;
      sample.test = time == marker;
      sample.devCapture = true;
      sample.hcw = false;
      sample.state.actor.motion = new MotionData(82, 107, 819, 3, true);
      sample.state.npc.actor.motion = new MotionData(65, 66, 90, 2, true);
      sample.state.npc.index = 25;
      sample.state.npc.crowdKey = 7;
      recorder.sample(time, sample);
    }

    ReplayClip clip = recorder.finish(marker + ReplayClip.AFTER);
    assertNotNull(clip);
    assertTrue(clip.localMotion);
    assertEquals(701, clip.frames.size());
    byte[] data = ReplayCodec.encode(clip);
    ReplayClip decoded = ReplayCodec.decode(data);
    assertTrue(decoded.localMotion);
    State atAttack = decoded.frames.get(decoded.frameAt(3000)).state;
    assertEquals(390, atAttack.actor.seq);
    assertEquals(819, atAttack.actor.motion.movement);
    assertEquals(3, atAttack.actor.motion.frame);
    assertEquals(82, atAttack.actor.motion.x);
    assertEquals(107, atAttack.actor.motion.y);
    assertEquals(25, atAttack.npc.index);
    assertEquals(7, atAttack.npc.crowdKey);
    assertArrayEquals(data, ReplayCodec.encode(decoded));
    decoded.test = decoded.normalWorld = false;
    assertFalse(ReplayCodec.validRelayPayload(decoded));
    assertThrows(IOException.class, () -> ReplayCodec.encodeForRelay(decoded));
    CacheRequest.Pose[] poses = new ReplayScene(decoded).assets().poses;
    assertTrue(Arrays.stream(poses).anyMatch(pose -> pose.npc < 0 && pose.observed
        && pose.seq == 390 && pose.movement == 819 && pose.movementFrame == 3));
    assertTrue("Native poses should be reused between identical recorded animations",
        poses.length < decoded.frames.size());
  }

  @Test public void followsSubtilePositionsAndTurnsWithoutSmoothingAJump() {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, 0, 3224, 3218, null);
    clip.frames.clear();
    State start = state(3224, 124, 48, 2040);
    State step = state(3225, 4, 56, 8);
    State turn = state(3225, 4, 56, 40);
    State teleport = state(3227, 4, 56, 1000);
    clip.frames.add(new ReplayClip.Frame(0, 0, start));
    clip.frames.add(new ReplayClip.Frame(20, 0, step));
    clip.frames.add(new ReplayClip.Frame(40, 0, turn));
    clip.frames.add(new ReplayClip.Frame(60, 0, teleport));

    ReplayMotion motion = new ReplayMotion(clip, false);
    float center = ReplayGround.RADIUS;
    assertArrayEquals(new float[] {center + 1, center + 52f / 128},
        motion.position(10, start.actor, clip.origin), .00001f);
    assertEquals(0, Math.round(motion.observedYaw(10, start.actor)) & 2047);
    assertTrue(turn.actor.changedFrom(step.actor));
    assertEquals(24, motion.observedYaw(30, step.actor), .01f);
    assertArrayEquals(motion.position(40, turn.actor, clip.origin),
        motion.position(50, turn.actor, clip.origin), .00001f);
    assertEquals(40, motion.observedYaw(50, turn.actor), .01f);
    assertEquals(center + 3 + 4f / 128, motion.position(60, teleport.actor, clip.origin)[0], .00001f);
  }

  @Test public void keepsNpcIdentityAndRespawnSceneTransitionsDiscrete() {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.origin = new ReplayClip.Location(0, 0, 3224, 3218, null);
    clip.frames.clear();
    clip.sceneChanges.clear();
    State before = state(3224, 64, 64, 0);
    State otherNpc = state(3224, 72, 72, 0);
    State respawn = state(3224, 80, 80, 0);
    before.npc = npc(before.actor, 24);
    otherNpc.npc = npc(otherNpc.actor, 25);
    respawn.npc = npc(respawn.actor, 25);
    clip.frames.add(new ReplayClip.Frame(0, 0, before));
    clip.frames.add(new ReplayClip.Frame(20, 0, otherNpc));
    clip.frames.add(new ReplayClip.Frame(40, 0, respawn));
    clip.sceneChanges.add(new ReplayClip.Location(40, 1, 3224, 3218, null));

    ReplayMotion npc = new ReplayMotion(clip, true);
    assertArrayEquals(npc.position(0, before.npc.actor, clip.origin),
        npc.position(10, before.npc.actor, clip.origin), .00001f);
    ReplayMotion player = new ReplayMotion(clip, false);
    assertArrayEquals(player.position(20, otherNpc.actor, clip.origin),
        player.position(30, otherNpc.actor, clip.origin), .00001f);
  }

  private static State state(int tile, int x, int y, int yaw) {
    State state = new State();
    state.hp = 50;
    state.actor = new ActorData();
    state.actor.x = tile;
    state.actor.y = 3218;
    state.actor.yaw = yaw;
    state.actor.seq = 819;
    state.actor.motion = new MotionData(x, y, -1, 0, false);
    return state;
  }

  private static NpcData npc(ActorData actor, int index) {
    NpcData npc = new NpcData();
    npc.id = 260;
    npc.index = index;
    npc.actor = actor;
    return npc;
  }
}
