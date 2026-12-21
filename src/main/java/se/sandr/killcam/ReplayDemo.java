package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;

/** Bundled event replays available without a recorded death. */
enum ReplayDemo {
  GAUNTLET("gauntlet", "Demo CG"),
  DOOM("doom", "Demo Doom"),
  OBOR("obor", "Demo Obor");

  private static final ReplayDemo[] ROTATION = values();
  private final String command;
  final String displayName;

  ReplayDemo(String command, String displayName) {
    this.command = command;
    this.displayName = displayName;
  }

  static ReplayDemo named(String command) {
    if ("cg".equalsIgnoreCase(command)) return GAUNTLET;
    if ("delve".equalsIgnoreCase(command)) return DOOM;
    for (ReplayDemo demo : ROTATION) if (demo.command.equalsIgnoreCase(command)) return demo;
    return null;
  }

  static ReplayDemo first() { return ROTATION[0]; }

  ReplayDemo next() { return ROTATION[(ordinal() + 1) % ROTATION.length]; }

  ReplayClip load(int cacheRevision) throws IOException {
    return load(command,cacheRevision);
  }

  static ReplayClip loadBattle(int cacheRevision) throws IOException {
    return load("battle",cacheRevision);
  }

  private static ReplayClip load(String command, int cacheRevision) throws IOException {
    try (InputStream input = ReplayDemo.class.getResourceAsStream(command + "-demo.hcw")) {
      if (input == null) throw new IOException("Bundled replay is missing: " + command);
      ReplayClip clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LOCAL_LIMIT + 1));
      // The bundled demo can use the current cache. Live replays remain tied to their own revision.
      clip.revision = cacheRevision;
      clip.test = true;
      return clip;
    }
  }
}
