package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.gameval.ObjectID;
import org.junit.Test;

public class ReplayMeshIsolationTest {
  private static final int[] OBJECTS = {
      ObjectID.OLM_HAND_LEFT, ObjectID.OLM_HEAD, ObjectID.OLM_HAND_RIGHT, ObjectID.OLM_HEAD_CAVE
  };

  private static ReplayClip raid() {
    var clip = ReplayFixture.clip(243);
    clip.rich = clip.localMotion = true;
    // Two crowd samples with four missing poses. These used to replace the first four objects.
    for (int i = 0; i < 2; i++) {
      var actor = new KillCamRuntime.ActorData();
      actor.x = 3221;
      actor.y = 3218;
      actor.seq = 7855;
      actor.frame = 5 * i;
      actor.spots = new ReplayPrecision.Spot[]{new ReplayPrecision.Spot(369, i, 40)};
      clip.crowd.frames.add(new ReplayCrowd.Frame(100 * i,
          new ReplayCrowd.Member[]{new ReplayCrowd.Member(25, -1, actor)}));
    }
    for (int frame = 0; frame < 10; frame++) {
      var props = new ArrayList<ReplayArena.Prop>();
      for (int i = 0; i < OBJECTS.length; i++) {
        int x = i == 3 ? 3235 : 3217, y = i == 3 ? 3223 : 3218 + 5 * i;
        var key = new ReplayArena.PropKey(x, y, OBJECTS[i], 10);
        props.add(new ReplayArena.Prop(key, key.id, x * 128 + 64, y * 128 + 64, 0,
            i == 3 ? 512 : 1536, i == 3 ? -1 : 7371, i == 3 ? 0 : frame));
      }
      var impact = new ReplayArena.Impact(369, 3221 * 128, 3218 * 128, 0, frame);
      clip.arena.observe(frame * 100, new ReplayArena.Snapshot(List.of(), List.of(), List.of(impact), props));
    }
    clip.arena.observe(1000, ReplayArena.Snapshot.EMPTY);
    // A low item ID overlaps the old mesh ranges for both keyframes and dynamic objects.
    clip.loot.drops.add(new ReplayLoot.Drop(840, 2, 1, 0, 1000));
    return clip;
  }

  @Test public void dynamicObjectsDoNotShareIdsWithMissingPosesEffectsOrGroundItems() {
    var request = new ReplayScene(raid()).assets();
    Map<Integer, String> owners = new HashMap<>();
    int crowd = 0;
    for (var pose : request.poses) {
      unique(owners, pose.id, "pose " + pose.seq + "/" + pose.frame);
      if (pose.seq == 7855) crowd++;
    }
    assertEquals("Both samples and all four intermediate poses", 6, crowd);
    assertEquals("Ten poses per part and the opposite cave", 31, request.props.length);
    for (var effect : request.effects) unique(owners, effect.id, "effect " + effect.spot);
    for (var prop : request.props) unique(owners, prop.mesh, "object " + prop.object + "/" + prop.frame);
    assertEquals(1, request.loot.size());
    for (var drop : request.loot)
      unique(owners, new ReplayLootView.Item(drop, "Cannonball", drop.id).mesh, "item " + drop.id);
  }

  private static void unique(Map<Integer, String> owners, int id, String label) {
    assertNull(label + " overwrote mesh " + id, owners.putIfAbsent(id, label));
  }

  @Test public void allThreeOlmPartsRetainTheirOwnModelsDuringPlaybackAndBackwardSeeks() {
    var clip = raid();
    var arena = new ReplayArenaPlayback(clip);
    var scene = new ReplayScene(clip);
    var request = scene.assets();
    var expected = new HashMap<Integer, ReplayMesh[]>();
    for (var prop : request.props) {
      if (ReplayOlm.object(prop.object) == null) continue;
      var frames = expected.computeIfAbsent(prop.object, k -> new ReplayMesh[10]);
      // Simulate one missing pose. Only this part's own first pose is a valid fallback.
      if (prop.frame == 5 && prop.object == ObjectID.OLM_HEAD) continue;
      frames[prop.frame] = ReplayPrecisionTest.triangle(0, 100 + prop.frame);
      scene.meshes.put(prop.mesh, frames[prop.frame]);
    }
    assertEquals(3, expected.size());
    var other = ReplayPrecisionTest.triangle(0, 5500);
    for (var pose : request.poses) scene.meshes.put(pose.id, other);
    for (var effect : request.effects) scene.meshes.put(effect.id, other);
    for (var drop : request.loot) scene.meshes.put(new ReplayLootView.Item(drop, null, drop.id).mesh, other);
    scene.prepareFlights();
    assertNotNull(scene.crowdPose(0, 0).filled);
    for (int i = 0; i <= 100; i++) {
      int time = i <= 50 ? i * 20 : (100 - i) * 20;
      var frame = arena.frameAt(time, 0);
      for (var entry : expected.entrySet()) {
        var part = ReplayOlm.object(entry.getKey());
        var frames = entry.getValue();
        int pose = time / 100;
        if (pose == 5 && part == ReplayOlm.HEAD) pose = 0;
        if (time < 1000) assertNotNull(frames[pose]);
        assertSame(part + " at " + time, time == 1000 ? null : frames[pose],
            arena.olmMesh(frame, part.npc, scene.meshes));
      }
    }
  }
}
