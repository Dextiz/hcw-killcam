package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** One interval per visible tile/item/quantity, in the coordinates of the current replay scene. */
final class ReplayLoot {
  static final int RADIUS = 20, SIDE = RADIUS * 2 + 1, MAX = 4096;
  private static final int STRIDE = 14;
  private static final byte[] EMPTY = new byte[0];
  final List<Drop> drops = new ArrayList<>();

  static final class Stack {
    final int x, y, id;
    final long amount;

    Stack(int x, int y, int id, long amount) {
      this.x = x;
      this.y = y;
      this.id = id;
      this.amount = amount;
    }
  }

  static final class Drop {
    final int tile, id, start;
    final long amount;
    int end;

    Drop(int tile, int id, long amount, int start, int end) {
      this.tile = tile;
      this.id = id;
      this.amount = amount;
      this.start = start;
      this.end = end;
    }

    boolean visible(int time) { return start <= time && time < end; }
    int key() { return tile << 16 | id; }
    int distance() {
      int x = tile / SIDE - RADIUS, y = tile % SIDE - RADIUS;
      return x * x + y * y;
    }
  }

  /** Construct on the worker once the death tile and all respawns are known. */
  static final class Recorder {
    private List<Stack> last = List.of();
    private ReplayClip.Location previous;
    private Map<Integer, Drop> active = Map.of();

    void observe(ReplayClip clip, int time, List<Stack> stacks) {
      ReplayClip.Location base = clip.location(clip.sceneAt(time));
      if (last == stacks && previous == base) return;
      Map<Integer, Drop> next = new HashMap<>();
      for (Stack s : stacks) {
        int x = s.x - base.x + RADIUS, y = s.y - base.y + RADIUS;
        if (x < 0 || y < 0 || x >= SIDE || y >= SIDE) continue;
        int tile = x * SIDE + y, key = tile << 16 | s.id;
        Drop d = previous == base ? active.get(key) : null;
        if (d == null || d.amount != s.amount) {
          if (clip.loot.drops.size() >= MAX) continue;
          d = new Drop(tile, s.id, s.amount, time, clip.duration + 1);
          clip.loot.drops.add(d);
        }
        next.put(key, d);
      }
      for (Drop d : active.values()) {
        if (next.get(d.key()) != d) d.end = time;
      }
      active = next;
      previous = base;
      last = stacks;
    }
  }

  void finish() {
    drops.removeIf(d -> d.start == d.end);
    drops.sort(Comparator.comparingInt(Drop::distance).thenComparingInt(d -> d.tile));
  }

  // Optional data never displaces a death. If the track is unusually dense keep the nearest
  // complete tiles. Every interval carries its own end, including when a stack was removed.
  byte[] encode(int room) {
    if (room < STRIDE + 4 || drops.isEmpty() || drops.size() > MAX) return EMPTY;
    ByteBuffer raw = ByteBuffer.allocate(STRIDE * drops.size());
    for (Drop d : drops) {
      raw.putShort((short)d.start).putShort((short)d.end).putShort((short)d.tile)
          .putShort((short)d.id).putShort((short)(d.amount >>> 32)).putInt((int)d.amount);
    }
    int count = drops.size();
    Deflater zip = new Deflater(Deflater.BEST_SPEED, true);
    try {
      byte[] packed = new byte[raw.capacity()];
      while (count > 0) {
        int size = count * STRIDE;
        zip.reset();
        zip.setInput(raw.array(), 0, size);
        zip.finish();
        int n = zip.deflate(packed);
        boolean compressed = zip.finished() && n < size;
        if (!compressed) n = size;
        if (n + 4 <= room)
          return ByteBuffer.allocate(n + 4).putShort((short)count).putShort((short)n)
              .put(compressed ? packed : raw.array(), 0, n).array();
        // Limit compression retries even for data which compresses irregularly.
        int next = Math.min(count * (room - 4) / n, count * 15 / 16);
        while (next > 0 && drops.get(next - 1).tile == drops.get(next).tile) next--;
        count = next;
      }
      return EMPTY;
    } finally {
      zip.end();
    }
  }

  void read(ByteBuffer in, ReplayClip clip) throws IOException {
    if (in.remaining() < 4) throw new IOException("Missing ground items");
    int count = in.getShort() & 65535, n = in.getShort() & 65535;
    if (count < 1 || count > MAX || n < 1 || n > count * STRIDE || n > in.remaining())
      throw new IOException("Bad ground item length");
    byte[] bytes = new byte[count * STRIDE];
    if (n == bytes.length) in.get(bytes);
    else {
      Inflater zip = new Inflater(true);
      try {
        ByteBuffer packed = in.slice();
        packed.limit(n);
        zip.setInput(packed);
        if (zip.inflate(bytes) != bytes.length || !zip.finished() || zip.getRemaining() != 0)
          throw new IOException("Incomplete ground items");
        in.position(in.position() + n);
      } catch (DataFormatException ex) {
        throw new IOException("Invalid ground items", ex);
      } finally {
        zip.end();
      }
    }
    ByteBuffer raw = ByteBuffer.wrap(bytes);
    Map<Integer, Integer> ends = new HashMap<>();
    for (int i = 0; i < count; i++) {
      int start = raw.getShort(), end = raw.getShort(), tile = raw.getShort(), id = raw.getShort() & 65535;
      long amount = (long)(raw.getShort() & 65535) << 32 | (raw.getInt() & 0xffffffffL);
      if (start < clip.availableFrom || end <= start || end > clip.duration + 1
          || clip.sceneAt(start) != clip.sceneAt(end - 1) || tile < 0 || tile >= SIDE * SIDE
          || id > ReplayItems.MAX_ID || amount < 1 || amount > (long)MAX * Integer.MAX_VALUE)
        throw new IOException("Invalid ground item");
      Drop d = new Drop(tile, id, amount, start, end);
      Integer previous = ends.put(d.key(), end);
      if (previous != null && previous > start) throw new IOException("Overlapping ground items");
      drops.add(d);
    }
    finish();
  }
}
