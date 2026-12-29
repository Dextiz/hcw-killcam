package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;
import static se.sandr.killcam.ReplayCodec.check;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

@lombok.RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
final class RealViewPacket {
  static final String HEADER = "HCW-Real-View", SCENE_HEADER = "HCW-Scene", INDEX_HEADER = "HCW-Scene-Index";
  static final int PREFIX = 16;
  private static final int MAGIC = 0x48435232, SCENE_MAGIC = 0x48435233, SCENE_PREFIX = 24;
  static final int MAX_PACKET = SCENE_PREFIX + ReplayCodec.LOCAL_LIMIT + MAX_FILE + SavedInstances.LIMIT;
  final byte[] base, companion, scene;
  private final ReplayClip expanded;

  private RealViewPacket(byte[] base, byte[] companion) { this(base, companion, null, null); }

  static byte[] encodeScene(byte[] base, ReplayClip source) {
    var scene = SavedInstances.encodeShared(source, base);
    byte[] view = source.hasRealView() ? publicView(base, source.pov, MAX_FILE) : null;
    return join(base, view, scene);
  }

  static byte[] join(byte[] base, byte[] view, byte[] scene) { return packet(base, view, scene, true); }

  static byte[] join(byte[] base, byte[] view) { return packet(base, view, null, false); }

  private static byte[] packet(byte[] base, byte[] view, byte[] scene, boolean allowScene) {
    int v = view == null ? 0 : view.length, s = scene == null ? 0 : scene.length;
    boolean wide = allowScene && (s > 0 || base.length + (v == 0 ? 0 : PREFIX + v) > ReplayCodec.LIMIT);
    if (!wide && view == null) return base;
    var out = ByteBuffer.allocate((wide ? SCENE_PREFIX : PREFIX) + base.length + v + s);
    out.putInt(wide ? SCENE_MAGIC : MAGIC).putInt(base.length);
    if (wide) out.putInt(v);
    out.putInt(crc(base)).putInt(v == 0 ? 0 : crc(view));
    if (wide) out.putInt(s == 0 ? 0 : crc(scene));
    out.put(base);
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

  static boolean hasCamera(byte[] wire) {
    return wire.length >= PREFIX && (ByteBuffer.wrap(wire).getInt() == MAGIC || hasSceneCamera(wire));
  }

  private static byte[] part(ByteBuffer in, int n, int checksum, boolean strict) throws IOException {
    if (n == 0 && checksum == 0) return null;
    var bytes = new byte[n];
    in.get(bytes);
    if (crc(bytes) != checksum) {
      check(!strict, "Damaged replay component");
      return null;
    }
    return bytes;
  }

  private static RealViewPacket unpack(byte[] packet, boolean incoming) throws IOException {
    boolean extended = expanded(packet), strict = extended && !incoming;
    check(packet != null && packet.length >= 2 && packet.length <= (extended ? MAX_PACKET : ReplayCodec.LIMIT),
        "Bad replay length");
    var in = ByteBuffer.wrap(packet);
    if (!extended && (in.remaining() < 4 || in.getInt(0) != MAGIC)) return new RealViewPacket(packet, null);
    check(in.remaining() >= (extended ? SCENE_PREFIX : PREFIX), "Incomplete replay header");
    in.getInt();
    int b = in.getInt(), v = extended ? in.getInt() : packet.length - PREFIX - b;
    int bc = in.getInt(), vc = in.getInt(), sc = extended ? in.getInt() : 0;
    check(b >= 2 && b <= ReplayCodec.LOCAL_LIMIT && v >= 0 && v <= MAX_FILE && b + v <= in.remaining()
        && in.remaining() - b - v <= SavedInstances.LIMIT, "Invalid replay lengths");
    byte[] base = part(in, b, bc, true);
    if (!extended && incoming && !ReplayDetails.week(base)) return new RealViewPacket(base, null);
    byte[] view = part(in, v, vc, strict);
    if (!extended) return new RealViewPacket(base, camera(base, view, false));
    check(ReplayDetails.week(base), "Scene needs a shared track");
    return validated(base, view, part(in, in.remaining(), sc, strict), strict);
  }

  private static byte[] camera(byte[] base, byte[] view, boolean strict) throws IOException {
    if (view == null) return null;
    try {
      requirePublic(view, base);
      return view;
    } catch (IOException | RuntimeException invalid) {
      if (strict) throw new IOException("Invalid public camera", invalid);
      return null;
    }
  }

  static RealViewPacket saved(byte[] base, byte[] view, byte[] scene) throws IOException {
    check(base.length >= 2 && (base.length <= ReplayCodec.LIMIT || ReplayDetails.week(base)),
        "Invalid saved replay length");
    return validated(base, view, scene, false);
  }

  private static RealViewPacket validated(byte[] base, byte[] view, byte[] scene, boolean strict) throws IOException {
    ReplayClip clip = decodePublic(base);
    if (!ReplayDetails.week(base)) return new RealViewPacket(base, null, null, clip);
    if (scene != null && !SavedInstances.restoreShared(clip, base, scene)) {
      check(!strict, "Invalid public scene");
      scene = null;
    }
    view = camera(base, view, strict);
    return new RealViewPacket(base, view, scene, clip);
  }

  ReplayClip publicClip() throws IOException { return expanded != null ? expanded : decodePublic(base); }

  private static ReplayClip decodePublic(byte[] base) throws IOException {
    var clip = ReplayCodec.decode(base);
    check(ReplayCodec.validRelayPayload(clip), "Invalid public replay payload");
    return clip;
  }

  static byte[] encode(byte[] base, PovTrack recording, int budget) {
    int room = Math.min(ReplayCodec.LIMIT, budget) - PREFIX - base.length;
    return join(base, publicView(base, recording, room));
  }

  private static byte[] publicView(byte[] base, PovTrack recording, int room) {
    if (room <= 0 || recording == null || !recording.hasCamera()) return null;
    try {
      return camera(base, forDisplay(recording).encodeWithin(base, room), false);
    } catch (IOException | RuntimeException unavailable) {
      return null;
    }
  }

  static PovTrack forDisplay(PovTrack source) {
    var out = new PovTrack();
    for (int channel = 0; channel < COUNT; channel++) {
      if (!shareable(channel)) continue;
      int[] previous = null;
      var display = out.reserve(channel, source.total(channel));
      for (Row row : source.rows(channel)) {
        var values = PovSchema.visible(channel, row.v);
        if (channel != POINTER && !event(channel) && Arrays.equals(previous, values)) continue;
        display.add(values == row.v ? row : new Row(row.t, values));
        previous = values;
      }
    }
    return out;
  }

  static RealViewPacket read(byte[] packet) throws IOException { return unpack(packet, false); }

  static RealViewPacket received(byte[] bytes) throws IOException { return unpack(bytes, true); }

  RecentDeaths.Death entry(UUID id, ReplayClip clip, long at, long expires, boolean visible) {
    clip.fromRelay = true;
    var death = new RecentDeaths.Death(id, clip, base, at, expires, visible);
    death.attach(this);
    return death;
  }
}
