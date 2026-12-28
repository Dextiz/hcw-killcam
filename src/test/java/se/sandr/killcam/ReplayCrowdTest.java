package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class ReplayCrowdTest {
  @Test public void measuresTheSameFightWithOneFiveAndTwentyActors() throws Exception {
    byte[] solo = ReplayCodec.encode(fight(1, 0));
    byte[] multi = ReplayCodec.encode(fight(5, 0));
    ReplayClip original = fight(10, 10);
    byte[] full = ReplayCodec.encode(original);
    assertTrue(multi.length > solo.length);
    assertTrue(full.length > multi.length);
    assertTrue(ReplayCodec.decode(solo).crowd.empty());
    assertEquals(5, ReplayCodec.decode(multi).crowd.frames.get(0).members.length);

    ReplayClip clip = ReplayCodec.decode(full);
    assertArrayEquals(full, ReplayCodec.encode(clip));
    assertEquals(14_000, clip.duration);
    assertEquals(0, clip.frames.get(clip.frameAt(10_000)).state.hp);
    assertEquals(141, clip.crowd.frames.size());
    assertEquals(10, Arrays.stream(clip.crowd.frames.get(0).members).filter(m -> m.model >= 0).count());
    assertEquals(10, Arrays.stream(clip.crowd.frames.get(0).members).filter(m -> m.model < 0).count());
    assertEquals(10, Arrays.stream(clip.crowd.frames.get(0).members).filter(m -> m.model < 0)
        .mapToInt(m -> m.model).distinct().count());
    assertTrue(clip.crowd.shots.size() >= 20);
    for (int i = 0; i < original.crowd.frames.size(); i++) {
      ReplayCrowd.Frame expected = original.crowd.frames.get(i);
      ReplayCrowd.Frame actual = clip.crowd.frames.get(i);
      assertEquals(expected.time, actual.time);
      assertEquals(expected.members.length, actual.members.length);
      for (int j = 0; j < expected.members.length; j++) {
        KillCamRuntime.ActorData a = expected.members[j].actor, b = actual.members[j].actor;
        assertEquals(expected.members[j].model, actual.members[j].model);
        assertArrayEquals(new int[] {a.x, a.y, a.yaw, a.seq, a.frame}, new int[] {b.x, b.y, b.yaw, b.seq, b.frame});
      }
    }
    ReplayCrowd.Shot expected = original.crowd.shots.get(7), actual = clip.crowd.shots.get(7);
    assertArrayEquals(new int[] {expected.time, expected.effect, expected.fromX, expected.fromY, expected.toX, expected.toY},
        new int[] {actual.time, actual.effect, actual.fromX, actual.fromY, actual.toX, actual.toY});

    ReplayScene scene = new ReplayScene(clip);
    CacheRequest assets = scene.assets();
    assertTrue(Arrays.stream(assets.poses).anyMatch(p -> p.npc == 269 && p.seq == 81));
    assertTrue(Arrays.stream(assets.poses).anyMatch(p -> p.look >= 2 && p.seq == 390));
    assertTrue(Arrays.stream(assets.effects).anyMatch(e -> e.spot == 55));
    scene.prepareFlights();
    ReplayRaster raster = new ReplayRaster();
    scene.renderPixels(raster, 1, 5400, new ReplayPlayback(clip, 0));
    assertTrue(PackedFrames.encode(raster).length > 12);
    System.out.printf("14 seconds (serialized): 1 NPC %d B; 5 NPCs %d B; 10 NPCs + 10 players %d B.%n",
        solo.length, multi.length, full.length);
  }

  @Test public void denseFramesMatchByKeyAcrossReorderingAndSparseIds() {
    ReplayClip clip = BattleFixture.record(0);
    var first = clip.crowd.frames.get(0);
    var second = clip.crowd.frames.get(1);
    var sparse = new ReplayCrowd.Member(65535, first.members[0].model, first.members[0].actor);
    first.members[0] = sparse;
    second.members[0] = first.members[99];
    second.members[99] = sparse;
    second.members[1] = new ReplayCrowd.Member(first.members[1].key, 999, first.members[1].actor);
    var motion = new ReplayCrowdMotion(clip);
    assertEquals(99, motion.frames[1][0].previousIndex);
    assertEquals(0, motion.frames[1][99].previousIndex);
    assertEquals(-1, motion.frames[1][1].previousIndex);
    assertEquals(-1, motion.memberIndex(0, first, 127));
    assertEquals(99, motion.memberIndex(1, second, 65535));
  }

  private static ReplayClip fight(int npcs, int players) {
    ReplayRecorder recorder = new ReplayRecorder();
    int death = ReplayFixture.DEATH;
    for (int time = 0; time <= death + ReplayClip.AFTER; time += ReplayCrowd.SAMPLE_MS) {
      KillCamRuntime.Sample sample = ReplayFixture.sample(time, 243);
      sample.crowd = new ReplayCrowd.Observation[npcs + players];
      sample.crowd[0] = new ReplayCrowd.Observation(0, sample.state.npc.id, null, sample.state.npc.actor);
      for (int i = 1; i < npcs; i++) sample.crowd[i] = member(time, i, 260 + i, null);
      for (int i = 0; i < players; i++) {
        CacheRequest.Look look = ReplayFixture.sample(time, 243).look;
        look.gender = i % 2;
        look.colors[0] = i;
        sample.crowd[npcs + i] = member(time, npcs + i, -1, look);
      }
      if (sample.crowd.length > 1 && time % 600 == 0) {
        KillCamRuntime.ActorData attacker = sample.crowd[1 + (time / 600) % (sample.crowd.length - 1)].actor;
        sample.crowdShot = new ReplayCrowd.Shot(0, 55 + time / 600 % 3, 0, 600,
            attacker.x, attacker.y, sample.state.actor.x, sample.state.actor.y);
      }
      recorder.sample(time, sample);
    }
    recorder.confirm(death + ReplayClip.AFTER, death);
    ReplayClip clip = recorder.finish(death + ReplayClip.AFTER);
    assertNotNull(clip);
    return clip;
  }

  private static ReplayCrowd.Observation member(int time, int key, int npc, CacheRequest.Look look) {
    KillCamRuntime.ActorData actor = new KillCamRuntime.ActorData();
    int phase = (time + key * 220) % 1800;
    actor.x = 3221 + key % 5 - 2 + (time / 900 + key) % 3;
    actor.y = 3218 + key / 5 + (time / 800 + key) % 2;
    actor.yaw = (key * 128 + time / 300 * 64) & 2047;
    actor.seq = phase < 600 ? (npc >= 0 ? 81 : 390) : (npc >= 0 ? 90 : 819);
    actor.frame = phase / 100 % 6;
    return new ReplayCrowd.Observation(key, npc, look, actor);
  }
}
