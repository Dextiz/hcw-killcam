package se.sandr.killcam;

import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import net.runelite.api.PlayerComposition;
import org.junit.Test;

public class CaptureAppearanceTest {
  @Test public void stablePoseTrackReusesImmutableGearAndCopiesChanges() {
    int[] equipment = new int[12], colors = new int[5];
    equipment[0] = 100;
    PlayerComposition composition = (PlayerComposition) Proxy.newProxyInstance(
        PlayerComposition.class.getClassLoader(), new Class<?>[] { PlayerComposition.class },
        (proxy, method, args) -> {
          switch (method.getName()) {
            case "getEquipmentIds": return equipment;
            case "getColors": return colors;
            case "getGender": return 0;
            case "getTransformedNpcId": return -1;
            case "getColorTextureOverrides": return null;
            default: throw new AssertionError(method);
          }
        });
    CacheRequest.Look first = ReplayCrowdCapture.reuseLook(composition, null);
    for (int i = 0; i < 700; i++) assertSame(first, ReplayCrowdCapture.reuseLook(composition, first));
    equipment[0] = 200;
    colors[0] = 3;
    CacheRequest.Look next = ReplayCrowdCapture.reuseLook(composition, first);
    assertNotSame(first, next);
    assertEquals(100, first.slots[0]);
    assertEquals(0, first.colors[0]);
    assertEquals(200, next.slots[0]);
    assertEquals(3, next.colors[0]);
    assertSame(next, ReplayCrowdCapture.reuseLook(composition, next));
  }
}
