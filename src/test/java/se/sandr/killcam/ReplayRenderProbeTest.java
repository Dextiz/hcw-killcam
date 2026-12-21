package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import org.junit.Test;

/** Repeated fixed inputs for the isolated comparison, not a RuneLite FPS benchmark. */
public class ReplayRenderProbeTest {
  @Test public void compareIdenticalInputs() {
    ReplayClip clip = ReplayFixture.multiPvpClip(243);
    ReplayScene scene = new ReplayScene(clip);
    ReplayMesh mesh = simpleMesh();
    for (CacheRequest.Pose pose : scene.assets().poses) scene.meshes.put(pose.id,mesh);
    ReplayPlayback playback = new ReplayPlayback(clip,0);
    ReplayWindow window = new ReplayWindow(()->new java.awt.Dimension(1280,720),null,p->{},n->{},(id,c,a,b)->{});
    window.open(1,clip);
    java.awt.image.BufferedImage canvas = new java.awt.image.BufferedImage(1280,720,java.awt.image.BufferedImage.TYPE_INT_RGB);
    java.awt.Graphics2D g=canvas.createGraphics();
    window.render(g);
    ReplayRaster raster = new ReplayRaster();
    CRC32 crc = new CRC32();
    long[] samples = new long[1000];
    for(int i=-500;i<samples.length;i++){
      long start = System.nanoTime();
      scene.renderPixels(raster,1,100+Math.floorMod(i*40,9400),playback);
      window.frame(raster.header.array(),raster);
      long cost = System.nanoTime()-start;
      if(i>=0) {
        samples[i]=cost;
        if(i%10==0)crc.update(raster.packedFrame());
      }
    }
    org.junit.Assert.assertEquals("Baseline RGB and playback header", 682482311L, crc.getValue());
    Arrays.sort(samples);
    g.dispose();
    window.end();
    System.out.printf("render 1000 p50=%d ns p95=%d ns crc=%d%n",samples[499],samples[949],crc.getValue());
  }

  private ReplayMesh simpleMesh() {
    ByteBuffer data = ByteBuffer.allocate(112);
    data.putInt(4).putInt(2);
    for (int[] vertex : new int[][] {{-40,0,0},{40,0,0},{40,-150,0},{-40,-150,0}})
      for (int coordinate : vertex) data.putFloat(coordinate);
    for (int[] face : new int[][] {{0,1,2},{0,2,3}}) {
      for (int index : face) data.putInt(index);
      data.putInt(0x6844).putInt(0).putInt(-1).putInt(0);
    }
    return new ReplayMesh(data.flip());
  }
}
