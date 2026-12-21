package se.sandr.killcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.api.gameval.SpotanimID;
import org.junit.Test;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.ReplayArena.Floor;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayArena.Snapshot;
import se.sandr.killcam.ReplayArena.Tornado;

public class ReplayArenaTest {
  private static final Floor WARNING = new Floor(3225, 3218, ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_WARNING_HM, 22, 0);
  private static final Floor ACTIVE = new Floor(3225, 3218, ObjectID.PRIF_GAUNTLET_FLOOR_TILE_01_HIT_HM, 22, 0);
  private static final Tornado TORNADO = new Tornado(14, NpcID.CRYSTAL_HUNLLEF_CRYSTALS_HM,
      3225 * 128 + 61, 3218 * 128 + 72, 507, 843, 5);
  private static final Impact IMPACT = new Impact(SpotanimID.CRYSTAL_HUNLLEF_MAGIC_IMPACT_HM,
      3226 * 128 + 68, 3218 * 128 + 60, 42, 3);

  @Test public void capturesAnAlreadyActiveFloorAtTheStartAndClearsItOnRespawn() throws IOException {
    ReplayRecorder recorder = new ReplayRecorder();
    int marker = ReplayFixture.DEATH;
    for (int time = 0; time <= marker + ReplayClip.AFTER; time += 20) {
      Sample sample = ReplayFixture.sample(time, 243);
      sample.devCapture = true;
      sample.hcw = false;
      sample.death = false;
      sample.test = time == marker;
      if (time < marker - 400) sample.arena = new Snapshot(List.of(WARNING), List.of(), List.of());
      else if (time < marker + 400) sample.arena = new Snapshot(List.of(ACTIVE), List.of(TORNADO), List.of(IMPACT));
      else {
        sample.state.hp = 42;
        sample.state.actor.x = 3400;
        sample.plane = 1;
      }
      recorder.sample(time, sample);
    }

    ReplayClip clip = recorder.finish(marker + ReplayClip.AFTER);
    assertNotNull(clip);
    assertTrue(clip.localMotion);
    assertEquals(0, clip.arena.frames.get(0).time);
    byte[] data = ReplayCodec.encode(clip);
    ReplayClip decoded = ReplayCodec.decode(data);
    assertArrayEquals(data, ReplayCodec.encode(decoded));
    assertFalse(ReplayCodec.validRelayPayload(decoded));
    ReplayArenaPlayback playback = new ReplayArenaPlayback(decoded);
    assertEquals(List.of(WARNING), playback.frameAt(10, 0).snapshot.floor);
    int beforeRespawn = 10_350;
    assertEquals(List.of(ACTIVE), playback.frameAt(beforeRespawn, 0).snapshot.floor);
    assertEquals(List.of(TORNADO), playback.frameAt(beforeRespawn, 0).snapshot.tornadoes);
    assertEquals(List.of(IMPACT), playback.frameAt(beforeRespawn, 0).snapshot.impacts);
    ReplayArena.Frame afterRespawn = playback.frameAt(10_600, 1);
    assertTrue(afterRespawn == null || afterRespawn.snapshot.equals(Snapshot.EMPTY));
    assertNull(playback.frameAt(beforeRespawn, 1));
  }

  @Test public void requestsTheExactCacheModelsAndDeduplicatesANpcPoseAcrossItsMovement() throws IOException {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.localMotion = true;
    clip.arena.observe(2800, new Snapshot(List.of(WARNING), List.of(TORNADO), List.of()));
    Tornado moved = new Tornado(TORNADO.index, TORNADO.id, TORNADO.x + 12, TORNADO.y + 8,
        TORNADO.yaw, TORNADO.sequence, TORNADO.frame);
    clip.arena.observe(2820, new Snapshot(List.of(ACTIVE), List.of(moved), List.of(IMPACT)));
    clip.arena.observe(2840, new Snapshot(List.of(ACTIVE), List.of(), List.of()));
    clip.arena.observe(2900, Snapshot.EMPTY);

    ReplayClip decoded = ReplayCodec.decode(ReplayCodec.encode(clip));
    CacheRequest cache = new ReplayScene(decoded).assets();
    assertArrayEquals(new int[] {WARNING.id, ACTIVE.id},
        Arrays.stream(cache.props).mapToInt(prop -> prop.object).toArray());
    CacheRequest.Pose[] poses = Arrays.stream(cache.poses).filter(pose -> pose.npc == TORNADO.id)
        .toArray(CacheRequest.Pose[]::new);
    assertEquals(1, poses.length);
    assertEquals(TORNADO.frame, poses[0].frame);
    assertTrue(poses[0].observed);
    assertTrue(Arrays.stream(cache.effects).anyMatch(effect -> effect.spot == IMPACT.id
        && effect.frame == IMPACT.frame));
    assertEquals(List.of(), decoded.arena.frames.get(2).snapshot.tornadoes);
    assertEquals(Snapshot.EMPTY, decoded.arena.frames.get(3).snapshot);
  }
}
