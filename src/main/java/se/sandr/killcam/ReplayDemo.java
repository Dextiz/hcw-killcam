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
  OBOR("obor", "Demo Obor"),
  ENTRANA("entrana", "Demo Entrana");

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
    ReplayClip clip = this == ENTRANA ? duel(command, cacheRevision) : load(command, cacheRevision);
    clip.demo = this;
    clip.playedId = id();
    return clip;
  }

  static ReplayClip deathCam(ReplayClip pk) throws IOException {
    ReplayClip death = duel("entrana-death", pk.revision);
    if (pk.demo != ENTRANA || death.pkVictim != null || !death.name.equals(pk.pkVictim)
        || death.sharedNames.uniqueSlot(pk.name) < 0 || pk.sharedNames.uniqueSlot(death.name) < 0
        || !ReplayPair.sameScene(pk, death))
      throw new IOException("Mismatched Entrana cameras");
    return death;
  }

  private static ReplayClip duel(String name, int revision) throws IOException {
    RealViewPacket packet = RealViewPacket.read(resource(name));
    ReplayClip clip = packet.publicClip();
    if (packet.companion == null) throw new IOException("Missing Entrana camera");
    clip.pov = PovTrack.playable(packet.companion, packet.base);
    clip.revision = revision;
    clip.demo = ENTRANA;
    clip.test = true;
    return clip;
  }

  static ReplayClip load(String command, int cacheRevision) throws IOException {
    ReplayClip clip = ReplayCodec.decode(resource(command));
    clip.revision = cacheRevision;
    clip.test = true;
    return clip;
  }

  private static byte[] resource(String command) throws IOException {
    try (InputStream input = ReplayDemo.class.getResourceAsStream(command + "-demo.hcw")) {
      if (input == null) throw new IOException("Bundled replay is missing: " + command);
      return input.readNBytes(ReplayCodec.LOCAL_LIMIT + 1);
    }
  }
}
