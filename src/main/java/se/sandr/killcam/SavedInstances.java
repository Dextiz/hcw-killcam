package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import static se.sandr.killcam.ReplayInstance.*;
import static se.sandr.killcam.ReplayCodec.*;

final class SavedInstances {
  private static final int BRIDGES = SIDE * SIDE / 8;
  private static final int MAP = 3 + BRIDGES + 4 * (COUNT * 4 + 1 + GRID * GRID * 2);
  private static final int RAW = 3 + (ReplayClip.MAX_SCENE_CHANGES + 1) * MAP + ReplayLoot.MAX * ReplayLoot.STRIDE;
  static final int LIMIT = RAW + 256;

  static byte[] encodeShared(ReplayClip clip, byte[] base) {
    return clip.isOwnRecording() && ReplayDetails.week(base) ? pack(clip, base, 4) : null;
  }

  static byte[] encode(ReplayClip clip, byte[] base) {
    return pack(clip, base, 5);
  }

  private static byte[] pack(ReplayClip clip, byte[] base, int version) {
    if (clip.origin == null) return null;
    int mask = 0, count = clip.loot.drops.size();
    for (int i = 0; i <= clip.sceneChanges.size(); i++)
      if (clip.location(i).instance != null) mask |= 1 << i;
    if (mask == 0 && count == 0) return null;
    var out = ByteBuffer.allocate(3 + Integer.bitCount(mask) * MAP + count * ReplayLoot.STRIDE);
    out.put((byte)mask);
    for (int i = 0; i <= clip.sceneChanges.size(); i++) {
      var m = clip.location(i).instance;
      if (m == null) continue;
      out.put((byte)(m.radius | (m.ordinary() ? 128 : 0)));
      if (m.bridges == null) out.putShort((short)-1);
      else {
        byte[] bits = m.bridges.toByteArray();
        out.putShort((short)bits.length).put(bits);
      }
      for (int z = 0; z < 4; z++) {
        if (!m.ordinary()) for (int chunk : m.chunks[z]) out.putInt(chunk);
        var heights = m.heights[z];
        out.put((byte)(heights == null ? 0 : 1));
        if (heights != null) for (short h : heights) out.putShort(h);
      }
    }
    out.putShort((short)count);
    clip.loot.writeScene(out);
    try (var zip = new Block(true, out.position() + 256)) {
      int n = zip.encode(out, 5);
      if (n < 0) return null;
      byte[] bytes = Arrays.copyOf(zip.bytes, n);
      ByteBuffer.wrap(bytes).put((byte)version).putInt(checksum(base, bytes, 5));
      return bytes;
    }
  }

  static boolean restoreShared(ReplayClip clip, byte[] base, byte[] data) {
    return ReplayDetails.week(base) && unpack(clip, base, data, 4);
  }

  static boolean restore(ReplayClip clip, byte[] base, byte[] data) {
    return unpack(clip, base, data, 5);
  }

  private static boolean unpack(ReplayClip clip, byte[] base, byte[] data, int version) {
    if (data == null || data.length <= 5 || data.length > LIMIT || data[0] != version
        || ByteBuffer.wrap(data).getInt(1) != checksum(base, data, 5)) return false;
    try {
      var in = inflate(data, 5, data.length - 5, RAW, true);
      int mask = in.get() & 255;
      var locations = new ReplayClip.Location[clip.sceneChanges.size() + 1];
      if (mask >> locations.length != 0) return false;
      for (int i = 0; i < locations.length; i++) {
        var loc = clip.location(i);
        locations[i] = loc;
        if ((mask & 1 << i) == 0) continue;
        int code = in.get() & 255, n = in.getShort();
        boolean ordinary = loc.chunks == null;
        if (code != (ReplayGround.RADIUS | (ordinary ? 128 : 0)) || n > BRIDGES || n < -1
            || loc.plane == 3 && n != -1) return false;
        byte[] bridges = n < 0 ? null : new byte[n];
        if (bridges != null) in.get(bridges);
        var bits = bridges == null ? null : BitSet.valueOf(bridges);
        var m = new ReplayInstance(loc.x, loc.y, loc.plane, bits, ReplayGround.RADIUS, ordinary);
        for (int z = 0; z < 4; z++) {
          if (!ordinary) for (int j = 0; j < COUNT; j++) {
            int c = in.getInt();
            if (c == -1 ? z == loc.plane + 1 && m.hasBridge(j) : c >>> 26 != 0) return false;
            m.chunks[z][j] = c;
          }
          int present = in.get();
          if (present == 0) continue;
          if (present != 1) return false;
          m.heights[z] = new short[GRID * GRID];
          for (int j = 0; j < GRID * GRID; j++) m.heights[z][j] = in.getShort();
        }
        m.copyLegacy();
        if (!Arrays.equals(loc.chunks, m.legacy)) return false;
        locations[i] = new ReplayClip.Location(loc.time, loc.plane, loc.x, loc.y, loc.chunks, m);
      }
      var loot = new ReplayLoot();
      loot.readDrops(in, clip, in.getShort() & 65535, ReplayLoot.SIDE);
      loot.finish();
      if (in.hasRemaining() || !loot.includes(clip.loot)) return false;
      clip.origin = locations[0];
      for (int i = 1; i < locations.length; i++) clip.sceneChanges.set(i - 1, locations[i]);
      clip.loot.drops.clear();
      clip.loot.drops.addAll(loot.drops);
      return true;
    } catch (IOException | RuntimeException invalid) {
      return false;
    }
  }
}
