package se.sandr.killcam;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import net.runelite.api.Animation;
import net.runelite.api.Client;
import org.junit.Test;

public class AssetJobTest {
  @Test public void mayaWarmupDoesNotReplayEveryFrameOrSuppressPlayback() {
    int[] calls = {0};
    Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(),
        new Class<?>[] {Client.class}, (proxy, method, args) -> {
          if ("loadAnimation".equals(method.getName())) {
            int id = (int) args[0];
            return Proxy.newProxyInstance(Animation.class.getClassLoader(), new Class<?>[] {Animation.class},
                (animation, getter, a) -> {
                  switch (getter.getName()) {
                    case "getNumFrames": return 100;
                    case "isMayaAnim": return id != 3;
                    case "getFrameLengths": return new int[100];
                    default: return 0;
                  }
                });
          }
          if ("applyTransformations".equals(method.getName())) {
            calls[0]++;
            return args[0];
          }
          if ("getAnimationInterpolationFilter".equals(method.getName())) return null;
          throw new AssertionError(method.getName());
        });
    SceneModels models = new SceneModels(client);
    CacheRequest.Pose pose = new CacheRequest.Pose();
    pose.observed = true;
    pose.seq = 1;
    for (pose.frame = 0; pose.frame < 50; pose.frame++) models.warmPose(null, pose);
    assertEquals(1, calls[0]);
    models.pose(null, pose);
    assertEquals(2, calls[0]);
    pose.movement = 2;
    models.warmPose(null, pose);
    models.warmPose(null, pose);
    assertEquals(3, calls[0]);
    pose.movement = 3;
    models.warmPose(null, pose);
    pose.movementFrame++;
    models.warmPose(null, pose);
    assertEquals(5, calls[0]);
    pose.movement = -1;
    new SceneModels(client).warmPose(null, pose);
    assertEquals(6, calls[0]);
  }

  @Test public void effectsAndSceneryGetTurnsEvenWhenActorPosesFillTheBudget() {
    int[] loaded = new int[3];
    AssetJob.ModelQueue queue = new AssetJob.ModelQueue(
        () -> ++loaded[0] <= 1788, () -> ++loaded[1] <= 31, () -> ++loaded[2] <= 200);
    for (int slots = 0; slots < 90; slots++) assertTrue(queue.advance());
    assertArrayEquals(new int[] {30, 30, 30}, loaded);
  }

  @Test public void unavailableEffectsRetryWithoutBlockingReadyActorsOrScenery() {
    boolean[] ready = {false};
    StringBuilder sent = new StringBuilder();
    AssetJob.ModelQueue queue = new AssetJob.ModelQueue(
        () -> { sent.append('A'); return true; },
        () -> { if (!ready[0]) return false; sent.append('E'); return true; },
        () -> { sent.append('S'); return true; });
    for (int i = 0; i < 4; i++) assertTrue(queue.advance());
    ready[0] = true;
    for (int i = 0; i < 3; i++) assertTrue(queue.advance());
    assertEquals("ASASAES", sent.toString());
    assertFalse(new AssetJob.ModelQueue(() -> false, () -> false, () -> false).advance());
  }
}
