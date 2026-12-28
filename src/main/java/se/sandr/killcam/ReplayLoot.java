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
import lombok.AllArgsConstructor;

final class ReplayLoot {
  static final int RADIUS = ReplayGround.RADIUS, SIDE = ReplayGround.SIDE, MAX = 4096;
  static final int WIRE_SIDE = 41;
  private static final int INSET = (SIDE - WIRE_SIDE) / 2;
  static final int STRIDE = 14;
  private static final byte[] EMPTY = new byte[0];
  final List<Drop> drops = new ArrayList<>();
  private final List<Drop> outer = new ArrayList<>();

  static int sceneTile(int wireTile) {
    return (wireTile / WIRE_SIDE + INSET) * SIDE + wireTile % WIRE_SIDE + INSET;
  }

  @AllArgsConstructor
  static final class Stack {
    final int x, y, id;
    final long amount;
  }

  @AllArgsConstructor
  static final class Drop {
    final int tile, id;
    final long amount;
    final int start;
    int end;

    boolean visible(int time) { return start <= time && time < end; }
    int key() { return tile << 16 | id; }
    int wireTile() {
      int x = tile / SIDE - INSET, y = tile % SIDE - INSET;
      return x < 0 || y < 0 || x >= WIRE_SIDE || y >= WIRE_SIDE ? -1 : x * WIRE_SIDE + y;
    }

    void write(ByteBuffer out, int index) {
      out.putShort((short)start).putShort((short)end).putShort((short)index)
          .putShort((short)id).putShort((short)(amount >>> 32)).putInt((int)amount);
    }

    int distance() {
      int x = tile / SIDE - RADIUS, y = tile % SIDE - RADIUS;
      return x * x + y * y;
    }
  }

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
          d = new Drop(tile, s.id, s.amount, time, clip.duration + 1);
          List<Drop> layer = d.wireTile() < 0 ? clip.loot.outer : clip.loot.drops;
          if (layer.size() >= MAX) continue;
          layer.add(d);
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
    Comparator<Drop> nearest = Comparator.comparingInt(Drop::distance).thenComparingInt(d -> d.tile);
    if (!outer.isEmpty()) {
      outer.removeIf(d -> d.start == d.end);
      outer.sort(nearest);
      drops.addAll(outer.subList(0, Math.min(outer.size(), MAX - drops.size())));
      outer.clear();
    }
    drops.sort(nearest);
  }

  int outerCount() {
    int n = 0;
    for (Drop d : drops) if (d.wireTile() < 0) n++;
    return n;
  }

  void writeScene(ByteBuffer out) {
    for (Drop d : drops) d.write(out, d.tile);
  }

  boolean includes(ReplayLoot base) {
    int i = 0;
    for (Drop d : drops) {
      if (i == base.drops.size()) break;
      Drop b = base.drops.get(i);
      if (d.key() == b.key() && d.amount == b.amount && d.start == b.start && d.end == b.end) i++;
    }
    return i == base.drops.size();
  }

  byte[] encode(int room) {
    if (room < STRIDE + 4 || drops.isEmpty() || drops.size() > MAX) return EMPTY;
    ByteBuffer raw = ByteBuffer.allocate(STRIDE * drops.size());
    for (Drop d : drops) {
      int tile = d.wireTile();
      if (tile >= 0) d.write(raw, tile);
    }
    int count = raw.position() / STRIDE;
    if (count == 0) return EMPTY;
    Deflater zip = new Deflater(Deflater.BEST_SPEED, true);
    try {
      byte[] packed = new byte[raw.position()];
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
        int next = Math.min(count * (room - 4) / n, count * 15 / 16);
        while (next > 0 && raw.getShort((next - 1) * STRIDE + 4) == raw.getShort(next * STRIDE + 4)) next--;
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
    readDrops(ByteBuffer.wrap(bytes), clip, count, WIRE_SIDE);
    finish();
  }

  void readDrops(ByteBuffer raw, ReplayClip clip, int count, int side) throws IOException {
    if (count < 0 || count > MAX || raw.remaining() < count * STRIDE) throw new IOException("Bad item count");
    Map<Integer, Integer> ends = new HashMap<>();
    for (int i = 0; i < count; i++) {
      int start = raw.getShort(), end = raw.getShort(), tile = raw.getShort(), id = raw.getShort() & 65535;
      long amount = (long)(raw.getShort() & 65535) << 32 | (raw.getInt() & 0xffffffffL);
      if (start < clip.availableFrom || end <= start || end > clip.duration + 1
          || clip.sceneAt(start) != clip.sceneAt(end - 1) || tile < 0 || tile >= side * side
          || id > ReplayItems.MAX_ID || amount < 1 || amount > (long)MAX * Integer.MAX_VALUE)
        throw new IOException("Invalid ground item");
      Drop d = new Drop(side == SIDE ? tile : sceneTile(tile), id, amount, start, end);
      Integer previous = ends.put(d.key(), end);
      if (previous != null && previous > start) throw new IOException("Overlapping ground items");
      drops.add(d);
    }
  }
}
