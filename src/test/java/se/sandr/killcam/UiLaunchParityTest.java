package se.sandr.killcam;

import static org.junit.Assert.*;
import java.security.MessageDigest;
import org.junit.Test;

public class UiLaunchParityTest {
  @Test public void allSpotAnimationMappingsStayCompatible() throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    int held = 0, arrows = 0;
    for (int id = -1; id <= 65536; id++) {
      boolean isHeld = ReplayLaunch.held(id);
      int travel = ReplayLaunch.singleArrow(id);
      if (isHeld) held++;
      if (travel >= 0) arrows++;
      digest.update((byte) (isHeld ? 1 : 0));
      for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (travel >>> shift));
    }
    StringBuilder actual = new StringBuilder();
    for (byte b : digest.digest()) actual.append(String.format("%02x", b));
    assertEquals(141, held);
    assertEquals(31, arrows);
    assertEquals("c99d23df7d47a2d8fc558a80820c2b40083c81eac3c84859c5a1d29f1cdfa533", actual.toString());
  }
}
