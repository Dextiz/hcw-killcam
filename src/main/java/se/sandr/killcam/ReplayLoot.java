package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.check;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import lombok.AllArgsConstructor;
import se.sandr.killcam.ReplayCodec.Block;

final class ReplayLoot {
  static final int RADIUS = ReplayGround.RADIUS, SIDE = ReplayGround.SIDE, MAX = 4096, WIRE_SIDE = 41;
  private static final int INSET = (SIDE - WIRE_SIDE) / 2;
  static final int STRIDE = 14;
  private static final byte[] EMPTY = new byte[0];
  private static final Comparator<Drop> NEAREST = Comparator.comparingInt(Drop::distance).thenComparingInt(d -> d.tile);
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
    private final Map<Integer, Drop> active = new HashMap<>();

    void observe(ReplayClip clip, int time, List<Stack> stacks) {
      var base = clip.location(clip.sceneAt(time));
      if (last == stacks && previous == base) return;
      // Mark old intervals closed. A matching stack below keeps the interval open.
      for (var drop : active.values()) drop.end = time;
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
          active.put(key, d);
        } else d.end = clip.duration + 1;
      }
      active.values().removeIf(drop -> drop.end == time);
      previous = base;
      last = stacks;
    }
  }

  void finish() {
    drops.removeIf(d -> d.start == d.end);
    if (!outer.isEmpty()) {
      outer.removeIf(d -> d.start == d.end);
      outer.sort(NEAREST);
      drops.addAll(outer.subList(0, Math.min(outer.size(), MAX - drops.size())));
      outer.clear();
    }
    drops.sort(NEAREST);
  }

  void writeScene(ByteBuffer out) { for (Drop d : drops) d.write(out, d.tile); }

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
    var raw = ByteBuffer.allocate(STRIDE * drops.size());
    for (Drop d : drops) {
      int tile = d.wireTile();
      if (tile >= 0) d.write(raw, tile);
    }
    int count = raw.position() / STRIDE;
    if (count == 0) return EMPTY;
    try (Block block = new Block(true, raw.position())) {
      while (count > 0) {
        int size = count * STRIDE, n = block.encode(raw.position(size), 0);
        boolean compressed = n >= 0 && n < size;
        if (!compressed) n = size;
        if (n + 4 <= room)
          return ByteBuffer.allocate(n + 4).putShort((short)count).putShort((short)n)
              .put(compressed ? block.bytes : raw.array(), 0, n).array();
        int next = Math.min(count * (room - 4) / n, count * 15 / 16);
        while (next > 0 && raw.getShort((next - 1) * STRIDE + 4) == raw.getShort(next * STRIDE + 4)) next--;
        count = next;
      }
      return EMPTY;
    }
  }

  void read(ByteBuffer in, ReplayClip clip) throws IOException {
    check(in.remaining() >= 4, "Missing ground items");
    int count = in.getShort() & 65535, n = in.getShort() & 65535;
    check(count >= 1 && count <= MAX && n >= 1 && n <= count * STRIDE && n <= in.remaining(),
        "Bad ground item length");
    var items = in.slice().limit(n);
    int size = count * STRIDE;
    readDrops(n == size ? items : ReplayCodec.inflate(items, size, true, size + 1), clip, count, WIRE_SIDE);
    in.position(in.position() + n);
    finish();
  }

  void readDrops(ByteBuffer raw, ReplayClip clip, int count, int side) throws IOException {
    check(count >= 0 && count <= MAX && raw.remaining() >= count * STRIDE, "Bad item count");
    Map<Integer, Integer> ends = new HashMap<>();
    for (int i = 0; i < count; i++) {
      int start = raw.getShort(), end = raw.getShort(), tile = raw.getShort(), id = raw.getShort() & 65535;
      long amount = (long)(raw.getShort() & 65535) << 32 | (raw.getInt() & 0xffffffffL);
      check(start >= clip.availableFrom && end > start && end <= clip.duration + 1
          && clip.sceneAt(start) == clip.sceneAt(end - 1) && tile >= 0 && tile < side * side
          && id <= ReplayItems.MAX_ID && amount >= 1 && amount <= (long)MAX * Integer.MAX_VALUE,
          "Invalid ground item");
      Drop d = new Drop(side == SIDE ? tile : sceneTile(tile), id, amount, start, end);
      Integer previous = ends.put(d.key(), end);
      check(previous == null || previous <= start, "Overlapping ground items");
      drops.add(d);
    }
  }
}
