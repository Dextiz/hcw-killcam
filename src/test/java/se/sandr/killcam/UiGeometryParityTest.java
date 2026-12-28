package se.sandr.killcam;

import static org.junit.Assert.assertEquals;
import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import org.junit.Test;

public class UiGeometryParityTest {
  @Test public void preserveEveryCameraWindowGeometry() throws Exception {
    MessageDigest hash = MessageDigest.getInstance("SHA-256");
    int[] dims = {1,16,49,50,51,120,200,354,503,765,950,1274,1920,3840,16384};
    double[] areas = {0,.25,1,1.5,10,20,41.125,65,85,100,121};
    PovLayout modern = PovLayout.legacy(960,640,new int[0],false);
    PovLayout classic = PovLayout.legacy(1274,964,new int[0],true);
    for (int w : dims) for (int h : dims) for (double area : areas) {
      Rectangle canvas = new Rectangle(-7,13,w,h);
      add(hash,ReplayWindow.replayBounds(canvas,true,area));
      add(hash,ReplayWindow.replayBounds(canvas,false,area));
      add(hash,ReplayWindow.clientBounds(canvas,area,null));
      add(hash,ReplayWindow.clientBounds(canvas,area,modern));
      add(hash,ReplayWindow.clientBounds(canvas,area,classic));
    }
    StringBuilder actual = new StringBuilder();
    for (byte b : hash.digest()) actual.append(String.format("%02x",b));
    assertEquals("f1ec7bf766708345daf9516190925241dc4fefe8ab5617b9f95924bfbd8d700b", actual.toString());
  }

  private static void add(MessageDigest hash, Rectangle r) {
    hash.update(ByteBuffer.allocate(16).putInt(r.x).putInt(r.y).putInt(r.width).putInt(r.height).array());
  }
}
