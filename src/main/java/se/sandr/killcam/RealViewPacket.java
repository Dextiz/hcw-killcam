package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;

final class RealViewPacket {
  static final String HEADER = "HCW-Real-View";
  static final String SCENE_HEADER = "HCW-Scene";
  static final String INDEX_HEADER = "HCW-Scene-Index";
  static final int PREFIX = 16;
  private static final int MAGIC = 0x48435232;
  private static final int SCENE_MAGIC = 0x48435233, SCENE_PREFIX = 24;
  static final int MAX_PACKET = SCENE_PREFIX + ReplayCodec.LOCAL_LIMIT + PovTrack.MAX_FILE + SavedInstances.LIMIT;
  final byte[] base, companion, scene;
  private final ReplayClip expanded;
  private final boolean repackItems;

  private RealViewPacket(byte[] base, byte[] companion) {
    this(base, companion, null, null, false);
  }

  private RealViewPacket(byte[] base, byte[] companion, byte[] scene, ReplayClip expanded, boolean repackItems) {
    this.base = base;
    this.companion = companion;
    this.scene = scene;
    this.expanded = expanded;
    this.repackItems = repackItems;
  }

  static byte[] encodeScene(byte[] base, ReplayClip source) {
    byte[] scene = SavedInstances.encodeShared(source, base);
    byte[] view = null;
    if (source.hasRealView()) {
      try {
        byte[] scrubbed = forDisplay(source.pov).encode(base);
        requirePublic(scrubbed, base);
        view = scrubbed;
      } catch (IOException | RuntimeException unavailable) {
      }
    }
    return join(base, view, scene);
  }

  static byte[] join(byte[] base, byte[] view, byte[] scene) {
    int v = view == null ? 0 : view.length, s = scene == null ? 0 : scene.length;
    if (s == 0 && base.length + (v == 0 ? 0 : PREFIX + v) <= ReplayCodec.LIMIT) return join(base, view);
    var out = ByteBuffer.allocate(SCENE_PREFIX + base.length + v + s);
    out.putInt(SCENE_MAGIC).putInt(base.length).putInt(v)
        .putInt(crc(base)).putInt(v == 0 ? 0 : crc(view)).putInt(s == 0 ? 0 : crc(scene)).put(base);
    if (v != 0) out.put(view);
    if (s != 0) out.put(scene);
    return out.array();
  }

  static boolean expanded(byte[] bytes) {
    return bytes != null && bytes.length >= 4 && ByteBuffer.wrap(bytes).getInt() == SCENE_MAGIC;
  }

  static boolean hasSceneCamera(byte[] wire) {
    return expanded(wire) && wire.length >= SCENE_PREFIX && ByteBuffer.wrap(wire).getInt(8) > 0;
  }

  private static byte[] part(ByteBuffer in, int n, int checksum, boolean strict) throws IOException {
    if (n == 0 && checksum == 0) return null;
    byte[] bytes = new byte[n];
    in.get(bytes);
    if (crc(bytes) != checksum) {
      if (strict) throw new IOException("Damaged replay component");
      return null;
    }
    return bytes;
  }

  private static RealViewPacket readScene(byte[] bytes, boolean strict) throws IOException {
    if (bytes.length < SCENE_PREFIX || bytes.length > MAX_PACKET) throw new IOException("Invalid scene packet");
    var in = ByteBuffer.wrap(bytes);
    in.getInt();
    int b = in.getInt(), v = in.getInt();
    int bc = in.getInt(), vc = in.getInt(), sc = in.getInt();
    if (b < 2 || b > ReplayCodec.LOCAL_LIMIT || v < 0 || v > PovTrack.MAX_FILE || b + v > in.remaining()
        || in.remaining() - b - v > SavedInstances.LIMIT) throw new IOException("Invalid scene lengths");
    byte[] base = part(in, b, bc, true), view = part(in, v, vc, strict), scene = part(in, in.remaining(), sc, strict);
    if (!ReplayDetails.week(base)) throw new IOException("Scene needs a shared track");
    return validated(base, view, scene, strict);
  }

  static RealViewPacket saved(byte[] base, byte[] view, byte[] scene) throws IOException {
    if (base.length < 2 || base.length > ReplayCodec.LIMIT && !ReplayDetails.week(base))
      throw new IOException("Invalid saved replay length");
    return validated(base, view, scene, false);
  }

  private static RealViewPacket validated(byte[] base, byte[] view, byte[] scene, boolean strict) throws IOException {
    ReplayClip clip = decodePublic(base);
    if (!ReplayDetails.week(base)) return new RealViewPacket(base, null, null, clip, false);
    int inner = clip.loot.drops.size();
    if (scene != null && !SavedInstances.restoreShared(clip, base, scene)) {
      if (strict) throw new IOException("Invalid public scene");
      scene = null;
    }
    if (view != null) {
      try {
        requirePublic(view, base);
      } catch (IOException | RuntimeException invalid) {
        if (strict) throw new IOException("Invalid public camera", invalid);
        view = null;
      }
    }
    boolean repack = scene != null && clip.loot.drops.size() - clip.loot.outerCount() > inner;
    return new RealViewPacket(base, view, scene, clip, repack);
  }

  ReplayClip publicClip() throws IOException {
    return expanded != null ? expanded : decodePublic(base);
  }

  private static ReplayClip decodePublic(byte[] base) throws IOException {
    ReplayClip clip = ReplayCodec.decode(base);
    if (!ReplayCodec.validRelayPayload(clip)) throw new IOException("Invalid public replay payload");
    return clip;
  }

  static byte[] encode(byte[] base, PovTrack recording, int budget) {
    budget = Math.min(ReplayCodec.LIMIT, budget);
    if (recording == null || !recording.hasCamera() || base.length + PREFIX >= budget) return base;
    try {
      PovTrack display = forDisplay(recording);
      int room = budget - PREFIX - base.length;
      byte[] extra = display.encodeWithin(base, room);
      requirePublic(extra, base);
      return join(base, extra);
    } catch (IOException | RuntimeException unavailable) {
      return base;
    }
  }

  static byte[] join(byte[] base, byte[] extra) {
    if (extra == null) return base;
    return ByteBuffer.allocate(PREFIX + base.length + extra.length)
        .putInt(MAGIC)
        .putInt(base.length)
        .putInt(crc(base))
        .putInt(crc(extra))
        .put(base)
        .put(extra)
        .array();
  }

  private static int[] visible(int channel, int[] v) {
    if (v.length == 0) return v;
    switch (channel) {
      case ACTION:
        return new int[] {v[0], v[1] == 0 ? 0 : 1, v[2], 0, 0, 0};
      case VITAL:
        v = v.clone();
        v[8] = v[13] = v[14] = v[15] = 0;
        break;
      case MENU:
        v = v.clone();
        v[4] = 0;
        for (int i = 6; i < v.length; i += 3) v[i] = 0;
        break;
      case HOVER:
      case OPTIONS:
        v = v.clone();
        for (int i = channel == HOVER ? 3 : 1; i < v.length; i += 3) {
          if (v[i] == PovSchema.PERSON) v[i] = v[i + 1] = v[i + 2] = 0;
        }
        break;
      default:
        break;
    }
    return v;
  }

  static PovTrack forDisplay(PovTrack source) {
    PovTrack out = new PovTrack();
    for (int channel = 0; channel < COUNT; channel++) {
      if (!shareable(channel)) continue;
      int[] previous = null;
      for (Row row : source.rows(channel)) {
        int[] values = visible(channel, row.v);
        if (channel != POINTER && !event(channel) && Arrays.equals(previous, values)) continue;
        out.rows(channel).add(new Row(row.t, values));
        previous = values;
      }
    }
    return out;
  }

  private static void requirePublic(byte[] extra, byte[] base) throws IOException {
    PovTrack tape = PovTrack.playable(extra, base);
    for (int channel = 0; channel < COUNT; channel++) {
      if (tape.total(channel) == 0) continue;
      if (!shareable(channel)) throw new IOException("Private Real View layer");
      for (Row row : tape.rows(channel)) {
        if (!Arrays.equals(visible(channel, row.v), row.v))
          throw new IOException("Private Real View fields");
        PovSchema.publicRow(channel, row.v);
      }
    }
  }

  static RealViewPacket read(byte[] packet) throws IOException {
    if (expanded(packet)) return readScene(packet, true);
    if (packet == null || packet.length < 2 || packet.length > ReplayCodec.LIMIT)
      throw new IOException("Bad replay length");
    ByteBuffer input = ByteBuffer.wrap(packet);
    if (packet.length < 4 || input.getInt() != MAGIC) return new RealViewPacket(packet, null);
    if (packet.length < PREFIX) throw new IOException("Incomplete replay header");
    int n = input.getInt(), baseCheck = input.getInt(), viewCheck = input.getInt();
    if (n < 2 || n > input.remaining()) throw new IOException("Bad base length");
    byte[] base = new byte[n];
    input.get(base);
    if (crc(base) != baseCheck) throw new IOException("Bad base replay");
    byte[] extra = new byte[input.remaining()];
    input.get(extra);
    if (extra.length >= 20 && crc(extra) == viewCheck) {
      try {
        requirePublic(extra, base);
        return new RealViewPacket(base, extra);
      } catch (IOException | RuntimeException invalid) {
      }
    }
    return new RealViewPacket(base, null);
  }

  static RealViewPacket received(byte[] bytes) throws IOException {
    if (expanded(bytes)) return readScene(bytes, false);
    RealViewPacket packet = read(bytes);
    if (packet.companion != null
        && !ReplayDetails.week(packet.base))
      return new RealViewPacket(packet.base, null);
    return packet;
  }

  byte[] compatibleBase() throws IOException {
    return base.length <= ReplayCodec.LIMIT && !repackItems ? base : ReplayCodec.battleCopy(publicClip());
  }

  RealViewPacket compatible() throws IOException {
    byte[] reduced = compatibleBase();
    if (companion == null) return new RealViewPacket(reduced, null);
    if (reduced == base && PREFIX + base.length + companion.length <= ReplayCodec.LIMIT)
      return new RealViewPacket(base, companion);
    return read(encode(reduced, PovTrack.playable(companion, base), ReplayCodec.LIMIT));
  }

  static RealViewPacket forUpload(byte[] bytes, boolean negotiated) throws IOException {
    return forUpload(bytes, negotiated, false);
  }

  static RealViewPacket forUpload(byte[] bytes, boolean negotiated, boolean scenes) throws IOException {
    if (expanded(bytes)) {
      if (!negotiated || !scenes) throw new IOException("Unnegotiated replay scene");
      return readScene(bytes, true);
    }
    RealViewPacket packet = read(bytes);
    if (packet.base != bytes
        && (!negotiated
            || packet.companion == null
            || !ReplayDetails.week(packet.base)))
      throw new IOException("Unnegotiated or invalid Real View");
    return packet;
  }

  RecentDeaths.Death entry(UUID id, ReplayClip clip, long at, long expires, boolean visible) {
    clip.fromRelay = true;
    var death = new RecentDeaths.Death(id, clip, base, at, expires, visible);
    death.attach(this);
    return death;
  }
}
