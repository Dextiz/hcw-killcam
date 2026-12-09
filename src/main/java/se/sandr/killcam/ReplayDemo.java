package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;

/** A recording bundled as event data so players can try playback before recording a death. */
final class ReplayDemo {
  private ReplayDemo() {}

  static ReplayClip load(int cacheRevision) throws IOException {
    try (InputStream input = ReplayDemo.class.getResourceAsStream("obor-demo.hcw")) {
      if (input == null) throw new IOException("Obor replay is missing");
      ReplayClip clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LIMIT + 1));
      // The bundled demo can use the current cache. Live replays remain tied to their own revision.
      clip.revision = cacheRevision;
      return clip;
    }
  }
}
