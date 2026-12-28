package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
enum ReplayDemo {
  GAUNTLET("gauntlet", "Demo CG"),
  DOOM("doom", "Demo Doom"),
  OBOR("obor", "Demo Obor");

  private static final ReplayDemo[] ROTATION = values();
  private final String command;
  final String displayName;

  static ReplayDemo named(String command) {
    if ("cg".equalsIgnoreCase(command)) return GAUNTLET;
    if ("delve".equalsIgnoreCase(command)) return DOOM;
    for (ReplayDemo demo : ROTATION) if (demo.command.equalsIgnoreCase(command)) return demo;
    return null;
  }

  static ReplayDemo first() { return ROTATION[0]; }

  ReplayDemo next() { return ROTATION[(ordinal() + 1) % ROTATION.length]; }

  UUID id() { return UUID.nameUUIDFromBytes(("hcw-demo/" + command).getBytes(StandardCharsets.US_ASCII)); }

  ReplayClip load(int cacheRevision) throws IOException {
    ReplayClip clip = load(command, cacheRevision);
    clip.playedId = id();
    return clip;
  }

  static ReplayClip load(String command, int cacheRevision) throws IOException {
    try (InputStream input = ReplayDemo.class.getResourceAsStream(command + "-demo.hcw")) {
      if (input == null) throw new IOException("Bundled replay is missing: " + command);
      ReplayClip clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LOCAL_LIMIT + 1));
      clip.revision = cacheRevision;
      clip.test = true;
      return clip;
    }
  }
}
