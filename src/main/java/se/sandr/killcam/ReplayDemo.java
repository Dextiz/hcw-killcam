package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;

/** Bundled event replays available without a recorded death. */
enum ReplayDemo {
  OBOR("obor"),
  DOOM("doom"),
  DRAGON("dragon");

  private static final ReplayDemo[] ROTATION = values();
  private final String command;

  ReplayDemo(String command) { this.command = command; }

  static ReplayDemo named(String command) {
    if ("delve".equalsIgnoreCase(command)) return DOOM;
    for (ReplayDemo demo : ROTATION) if (demo.command.equalsIgnoreCase(command)) return demo;
    return null;
  }

  ReplayDemo next() { return ROTATION[(ordinal() + 1) % ROTATION.length]; }

  ReplayClip load(int cacheRevision) throws IOException {
    try (InputStream input = ReplayDemo.class.getResourceAsStream(command + "-demo.hcw")) {
      if (input == null) throw new IOException("Bundled replay is missing: " + command);
      ReplayClip clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LIMIT + 1));
      // The bundled demo can use the current cache. Live replays remain tied to their own revision.
      clip.revision = cacheRevision;
      clip.test = true;
      return clip;
    }
  }
}
