package se.sandr.killcam;

/** Independent BGR fixture representation for existing image hashes and comparisons. */
final class FrameFixture {
  static byte[] pack(ReplayRaster source) {
    byte[] result = new byte[12 + source.rgb.length * 3];
    System.arraycopy(source.header.array(), 0, result, 0, 12);
    int offset = 12;
    for (int color : source.rgb) {
      result[offset++] = (byte) color;
      result[offset++] = (byte) (color >> 8);
      result[offset++] = (byte) (color >> 16);
    }
    return result;
  }

  static ReplayRaster raster(byte[] fixture) {
    ReplayRaster result = new ReplayRaster();
    result.header.put(fixture, 0, 12);
    int offset = 12;
    for (int i = 0; i < result.rgb.length; i++) {
      result.rgb[i] = (fixture[offset++] & 255) | ((fixture[offset++] & 255) << 8)
          | ((fixture[offset++] & 255) << 16);
    }
    return result;
  }
}
