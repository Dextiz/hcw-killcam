package se.sandr.killcam;

import java.nio.ByteBuffer;

final class PackedFrames {
  private PackedFrames() {}

  static byte[] encode(ReplayRaster source) {
    int w = ReplayRaster.WIDTH, h = ReplayRaster.HEIGHT;
    ByteBuffer out = ByteBuffer.allocate(12 + w*h*3).put(source.header.array());
    byte[] bytes = out.array();
    int offset = out.position();
    for (int i=0; i<w*h; i++) {
      int pixel = source.width==w && source.height==h ? source.rgb[i]
          : source.rgb[(i/w*source.height/h)*source.width+(i%w)*source.width/w];
      bytes[offset++] = (byte)pixel;
      bytes[offset++] = (byte)(pixel >> 8);
      bytes[offset++] = (byte)(pixel >> 16);
    }
    return bytes;
  }

  static void display(ReplayWindow window, byte[] bytes) {
    if (bytes.length != 12 + ReplayRaster.WIDTH*ReplayRaster.HEIGHT*3) return;
    ReplayRaster source = new ReplayRaster();
    source.header.put(bytes,0,12);
    ByteBuffer pixels = ByteBuffer.wrap(bytes,12,bytes.length-12);
    for (int i=0; i<ReplayRaster.WIDTH*ReplayRaster.HEIGHT; i++)
      source.rgb[i] = (pixels.get() & 255) | ((pixels.get() & 255) << 8) | ((pixels.get() & 255) << 16);
    window.frame(source.header.array(),source);
  }

  interface Listener extends ReplayEngine.Listener {
    void frame(byte[] bytes);
    @Override default void frame(ReplayRaster source) { frame(encode(source)); }
  }
}
