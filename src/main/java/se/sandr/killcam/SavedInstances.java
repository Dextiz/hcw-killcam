package se.sandr.killcam;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import se.sandr.killcam.ReplayClip.Location;

final class SavedInstances {
  private static final int PREFIX = 5, LEGACY = 1, WIDE = 2, PLANES = 3, SHARED = 4, LOCAL = 5;
  private static final int FLAGS = ReplayInstance.SIDE * ReplayInstance.SIDE / 8;
  private static final int VERTICES = ReplayInstance.GRID * ReplayInstance.GRID;
  private static final int SCENE = 3 + FLAGS + 4 * (ReplayInstance.COUNT * Integer.BYTES
      + 1 + VERTICES * Short.BYTES);
  private static final int RAW = 3 + (ReplayClip.MAX_SCENE_CHANGES + 1) * SCENE + ReplayLoot.STRIDE * ReplayLoot.MAX;
  static final int LIMIT = RAW + 256;

  private SavedInstances() {}

  private static int checksum(byte[] replay, byte[] maps) {
    CRC32 crc = new CRC32();
    crc.update(replay);
    crc.update(maps, PREFIX, maps.length - PREFIX);
    return (int) crc.getValue();
  }

  static byte[] encode(ReplayClip clip, byte[] replay) {
    if (clip.fromRelay || clip.publicTrack || clip.origin == null) return null;
    return encode(clip, replay, false);
  }

  static byte[] encodeShared(ReplayClip clip, byte[] replay) {
    if (!clip.isOwnRecording() || !ReplayDetails.week(replay)) return null;
    return encode(clip, replay, true);
  }

  private static byte[] encode(ReplayClip clip, byte[] replay, boolean shared) {
    int mask = 0;
    for (int i = 0; i <= clip.sceneChanges.size(); i++)
      if (clip.location(i).instance != null) mask |= 1 << i;
    int extra = clip.loot.drops.size();
    if (extra > ReplayLoot.MAX) return null;
    if (mask == 0 && extra == 0) return null;
    var out = ByteBuffer.allocate(3 + Integer.bitCount(mask) * SCENE + extra * ReplayLoot.STRIDE);
    out.put((byte) mask);
    for (int i = 0; i <= clip.sceneChanges.size(); i++) {
      ReplayInstance map = clip.location(i).instance;
      if (map == null) continue;
      out.put((byte) (map.ordinary() ? map.radius | 128 : map.radius));
      if (map.bridges == null) out.putShort((short) -1);
      else {
        byte[] bits = map.bridges.toByteArray();
        out.putShort((short) bits.length).put(bits);
      }
      for (int z = 0; z < map.chunks.length; z++) {
        if (!map.ordinary()) for (int chunk : map.chunks[z]) out.putInt(chunk);
        short[] heights = map.heights[z];
        out.put((byte) (heights == null ? 0 : 1));
        if (heights != null) for (short h : heights) out.putShort(h);
      }
    }
    out.putShort((short) extra);
    clip.loot.writeScene(out);
    byte[] packed = new byte[out.position() + 256];
    Deflater zip = new Deflater(Deflater.BEST_SPEED, true);
    try {
      int count = ReplayCodec.compress(zip, out.array(), out.position(), packed, PREFIX);
      if (count < 0) return null;
      byte[] maps = Arrays.copyOf(packed, count);
      ByteBuffer.wrap(maps).put((byte) (shared ? SHARED : LOCAL)).putInt(checksum(replay, maps));
      return maps;
    } finally { zip.end(); }
  }

  static boolean restore(ReplayClip clip, byte[] replay, byte[] maps) {
    return !clip.fromRelay && !clip.publicTrack && restore(clip, replay, maps, false);
  }

  static boolean restoreShared(ReplayClip clip, byte[] replay, byte[] maps) {
    return maps != null && clip.publicTrack && ReplayDetails.week(replay) && ReplayCodec.validRelayPayload(clip)
        && restore(clip, replay, maps, true);
  }

  private static boolean restore(ReplayClip clip, byte[] replay, byte[] maps, boolean shared) {
    if (maps == null || maps.length <= PREFIX || maps.length > LIMIT
        || (shared ? maps[0] != SHARED : maps[0] != LOCAL && (maps[0] < LEGACY || maps[0] > PLANES))
        || ByteBuffer.wrap(maps).getInt(1) != checksum(replay, maps)) return false;
    boolean legacy = maps[0] == LEGACY;
    boolean complete = maps[0] == LOCAL || maps[0] == SHARED;
    int count = clip.sceneChanges.size() + 1;
    Location[] restored = new Location[count];
    var items = new ReplayLoot();
    try {
      var in = ReplayCodec.inflate(maps, PREFIX, maps.length - PREFIX, RAW, true);
      int mask = in.get() & 255;
      if (legacy && mask == 0 || (mask >> count) != 0) return false;
      for (int i = 0; i < count; i++) {
        if ((mask & (1 << i)) == 0) continue;
        Location loc = clip.location(i);
        int radius = legacy ? 20 : in.get() & 255;
        boolean ordinary = maps[0] >= PLANES && radius == (ReplayGround.RADIUS | 128);
        if (ordinary) radius &= 127;
        if (radius != 20 && radius != ReplayGround.RADIUS || ordinary != (loc.chunks == null)
            || !ordinary && loc.chunks.length != 25) return false;
        int n = in.getShort();
        if (n < -1 || n > FLAGS || loc.plane == 3 && n != -1) return false;
        BitSet bridges = null;
        if (n >= 0) {
          byte[] bits = new byte[n];
          in.get(bits);
          bridges = BitSet.valueOf(bits);
        }
        var map = new ReplayInstance(loc.x, loc.y, loc.plane, bridges, radius, ordinary);
        if (n > map.side * map.side / 8) return false;
        int layers = maps[0] <= WIDE ? loc.plane + (n > 0 ? 2 : 1) : map.chunks.length;
        for (int z = 0; z < map.chunks.length; z++) {
          int[] layer = map.chunks[z];
          if (z >= layers) {
            Arrays.fill(layer, -1);
            continue;
          }
          for (int j = 0; !ordinary && j < layer.length; j++) {
            int value = in.getInt();
            if (value != -1 && value >>> 26 != 0) return false;
            if (z == loc.plane + 1 && (value >= 0) != map.hasBridge(j)
                && (maps[0] <= WIDE || value == -1)) return false;
            layer[j] = value;
          }
          int present = in.get() & 255;
          if (present > 1) return false;
          if (present == 1) {
            short[] heights = map.heights[z] = new short[map.grid * map.grid];
            for (int j = 0; j < heights.length; j++) heights[j] = in.getShort();
          }
        }
        map.copyLegacy();
        if (!Arrays.equals(loc.chunks, map.legacy)) return false;
        restored[i] = new Location(loc.time, loc.plane, loc.x, loc.y, loc.chunks, map);
      }
      if (!legacy) {
        int extra = in.getShort() & 65535;
        if (mask == 0 && extra == 0) return false;
        items.readDrops(in, clip, extra, ReplayLoot.SIDE);
        if (complete) {
          items.finish();
          if (!items.includes(clip.loot)) return false;
        } else if (extra > ReplayLoot.MAX - clip.loot.drops.size() || extra != items.outerCount()
            || extra != 0 && clip.loot.outerCount() != 0) return false;
      }
      if (in.hasRemaining()) return false;
    } catch (IOException | BufferUnderflowException invalid) {
      return false;
    }
    if (restored[0] != null) clip.origin = restored[0];
    for (int i = 1; i < count; i++) if (restored[i] != null) clip.sceneChanges.set(i - 1, restored[i]);
    if (!items.drops.isEmpty()) {
      if (complete) clip.loot.drops.clear();
      clip.loot.drops.addAll(items.drops);
      if (!complete) clip.loot.finish();
    }
    return true;
  }
}
