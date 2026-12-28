package se.sandr.killcam;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;

final class PovTrack {
  static final int MAGIC = 0x504f5601;
  static final int MAX_FILE = 256 * 1024, MAX_RAW = 512 * 1024;
  static final int CAM = 0,
      POINTER = 1,
      CLICKS = 2,
      ACTION = 3,
      VITAL = 4,
      BAG = 5,
      GEAR = 6,
      PANEL = 7,
      ICONS = 8,
      MENU = 9,
      DEST = 10,
      MINIMAP = 11,
      LAYOUT = 12,
      SOUND = 13,
      PROJECTILE = 14,
      DRAG = 15,
      STATUS = 16,
      DROPS = 17,
      BUFFS = 18,
      OPTIONS = 19,
      HOVER = 20,
      DOTS = 21,
      TOOLTIP = 22,
      COUNT = 23;
  private static final int[] END_CHANNEL = {MINIMAP, LAYOUT, SOUND, PROJECTILE, DRAG, COUNT};

  private static int blocks(int version) {
    return Math.max(3, version + 1);
  }

  private static final class Channel {
    final int width, limit, group, minimum, step;
    final boolean event, display;

    private Channel(int width, int limit, int group, int minimum, int step,
        boolean event, boolean display) {
      this.width = width;
      this.limit = limit;
      this.group = group;
      this.minimum = minimum;
      this.step = step;
      this.event = event;
      this.display = display;
    }

    boolean accepts(int length) {
      return length == 0 ? !event : length >= minimum && length <= width
          && (length - minimum) % step == 0;
    }
  }

  private static Channel display(int width, int limit, int group) {
    return new Channel(width, limit, group, width, 1, false, true);
  }

  private static Channel displayEvent(int width, int limit, int group) {
    return new Channel(width, limit, group, width, 1, true, true);
  }

  private static Channel displayRows(int width, int limit, int group, int minimum, int step) {
    return new Channel(width, limit, group, minimum, step, false, true);
  }

  private static Channel localRows(int width, int limit, int group, int minimum, int step) {
    return new Channel(width, limit, group, minimum, step, false, false);
  }

  private static final Channel[] SCHEMA = new Channel[COUNT];
  static {
    SCHEMA[CAM] = display(12, 1024, 0);
    SCHEMA[POINTER] = display(3, 1152, 1);
    SCHEMA[CLICKS] = displayEvent(3, 256, 1);
    SCHEMA[ACTION] = displayEvent(6, 256, 1);
    SCHEMA[VITAL] = display(16, 900, 2);
    SCHEMA[BAG] = display(56, 240, 2);
    SCHEMA[GEAR] = display(22, 240, 2);
    SCHEMA[PANEL] = display(6, 520, 2);
    SCHEMA[ICONS] = displayRows(6 * 144, 160, 2, 6, 6);
    SCHEMA[MENU] = displayRows(5 + 3 * 16, 240, 2, 5, 3);
    SCHEMA[DEST] = display(2, 720, 2);
    SCHEMA[MINIMAP] = display(2, 1024, 0);
    SCHEMA[LAYOUT] = display(PovLayout.SIZE, 768, 2);
    SCHEMA[SOUND] = displayEvent(4, 512, 3);
    SCHEMA[PROJECTILE] = displayEvent(8, 4096, 4);
    SCHEMA[DRAG] = display(4, 240, 5);
    SCHEMA[STATUS] = display(8, 420, 5);
    SCHEMA[DROPS] = displayRows(PovNumbers.MAX, 900, 5, PovNumbers.STEP, PovNumbers.STEP);
    SCHEMA[BUFFS] = displayRows(PovNumbers.MAX, 240, 5, PovNumbers.STEP, PovNumbers.STEP);
    SCHEMA[OPTIONS] = displayRows(1 + 3 * 16, 240, 5, 4, 3);
    SCHEMA[HOVER] = display(6, 800, 5);
    SCHEMA[DOTS] = localRows(2 * ReplayCrowd.PLAYER_LIMIT, 128, 5, 2, 2);
    SCHEMA[TOOLTIP] = displayRows(PovBooks.MAX, 300, 5, 8, 3);
  }
  static final int[] WIDTHS = Arrays.stream(SCHEMA).mapToInt(c -> c.width).toArray();
  static final int[] LIMITS = Arrays.stream(SCHEMA).mapToInt(c -> c.limit).toArray();
  static final int[] NONE = new int[0];

  static boolean shareable(int channel) {
    return SCHEMA[channel].display;
  }

  private static final int MAX_CELLS = 180000;

  static final class Row {
    final int t;
    final int[] v;

    Row(int t, int[] v) {
      this.t = t;
      this.v = v;
    }
  }

  final List<List<Row>> channels = new ArrayList<>();
  int[] sizes = new int[3];
  int headerBytes = 4 + 4 + 3 * 4;
  int bytes;

  PovTrack() {
    for (int i = 0; i < COUNT; i++) channels.add(new ArrayList<>());
  }

  static boolean event(int ch) {
    return SCHEMA[ch].event;
  }

  List<Row> rows(int channel) {
    return channels.get(channel);
  }

  int index(int channel, int t) {
    return ReplayClip.lastAt(rows(channel), t, e -> e.t);
  }

  Row row(int channel, int t) {
    int i = index(channel, t);
    return i < 0 ? null : rows(channel).get(i);
  }

  int[] at(int channel, int t) {
    Row r = row(channel, t);
    return r == null ? NONE : r.v;
  }

  int lastObservation() {
    int last = 0;
    for (var rows : channels)
      if (!rows.isEmpty()) last = Math.max(last, rows.get(rows.size() - 1).t);
    return last;
  }

  int total(int ch) {
    return rows(ch).size();
  }

  boolean hasCamera() {
    return rows(CAM).stream().anyMatch(row -> row.v.length == WIDTHS[CAM]);
  }

  static final class Sample {
    final int t;
    private final PovTrack tape;
    private final Row[] rows = new Row[COUNT];
    private int resolved;

    Sample(PovTrack tape, int t) { this.tape = tape; this.t = t; }

    void syncHealth(ReplayClip clip) {
      if (clip == null || clip.pov != tape) return;
      Row recorded = row(VITAL);
      if (recorded == null || recorded.v.length != WIDTHS[VITAL]) return;
      var stats = clip.levels.atSample(t);
      int prayer = recorded.v[2], maxPrayer = recorded.v[3];
      if (stats != null && !stats.usePrayerOrb(recorded)) {
        int base = stats.state.base(ReplayLevels.PRAYER);
        if (base >= 1 && base <= 99) {
          prayer = stats.state.current(ReplayLevels.PRAYER);
          maxPrayer = base;
        }
      }
      ReplayClip.Health hp = clip.frames.isEmpty() ? null : clip.healthAt(t);
      if ((hp == null || recorded.v[0] == hp.hp && recorded.v[1] == hp.max)
          && recorded.v[2] == prayer && recorded.v[3] == maxPrayer) return;
      int[] values = recorded.v.clone();
      if (hp != null) {
        values[0] = hp.hp;
        values[1] = hp.max;
      }
      values[2] = prayer;
      values[3] = maxPrayer;
      rows[VITAL] = new Row(recorded.t, values);
    }

    Row row(int channel) {
      int bit = 1 << channel;
      if ((resolved & bit) == 0) {
        rows[channel] = tape.row(channel, t);
        resolved |= bit;
      }
      return rows[channel];
    }

    int[] at(int channel) {
      Row row = row(channel);
      return row == null ? NONE : row.v;
    }
  }

  Sample sample(int t) { return new Sample(this, t); }

  static final class Snapshot {
    private final int[] values = new int[WIDTHS[VITAL]];
    private int length;

    Snapshot begin() { length = 0; return this; }
    Snapshot field(int value) { values[length++] = value; return this; }
    void store(Buffer target, int channel, long t) { target.putPrefix(channel, t, values, length); }
  }

  static final class Buffer {
    private static final int RETAIN = 20000;

    private static final class Saved {
      final long t;
      final int[] data;

      Saved(long t, int[] data) {
        this.t = t;
        this.data = data;
      }
    }

    private final List<Deque<Saved>> input = new ArrayList<>();
    private final int[] shortRow = new int[3];
    private boolean closed;

    Buffer() {
      for (int i = 0; i < COUNT; i++) input.add(new ArrayDeque<>());
    }

    void put(int channel, long t, int... data) { putPrefix(channel, t, data, data.length); }

    synchronized void put(int channel, long t, int a, int b) {
      shortRow[0] = a; shortRow[1] = b;
      putPrefix(channel, t, shortRow, 2);
    }

    synchronized void put(int channel, long t, int a, int b, int c) {
      shortRow[0] = a; shortRow[1] = b; shortRow[2] = c;
      putPrefix(channel, t, shortRow, 3);
    }

    void clear(long t, int... channels) {
      for (int channel : channels) put(channel, t, NONE);
    }

    synchronized void putPrefix(int channel, long t, int[] data, int length) {
      if (closed || length > data.length || !legal(channel, length)) return;
      var q = input.get(channel);
      if (channel >= DRAG && length == 0 && q.isEmpty()) return;
      if (!q.isEmpty()) {
        Saved last = q.peekLast();
        if (t < last.t) t = last.t;
        if (!event(channel) && last.data.length == length
            && Arrays.equals(last.data, 0, length, data, 0, length)) return;
        if (!event(channel) && t == last.t) q.removeLast();
      }
      while (q.size() >= LIMITS[channel]) q.removeFirst();
      while (!q.isEmpty() && q.peekFirst().t < t - RETAIN) {
        Saved expired = q.removeFirst();
        if (!event(channel) && (q.isEmpty() || q.peekFirst().t > t - RETAIN)) {
          q.addFirst(expired);
          break;
        }
      }
      q.addLast(new Saved(t, length == 0 ? NONE : Arrays.copyOf(data, length)));
    }

    synchronized void close() {
      closed = true;
      for (var q : input) q.clear();
    }

    synchronized PovTrack take(long start, int earliest) {
      if (closed) return null;
      PovTrack track = new PovTrack();
      long begin = start + earliest, end = start + ReplayClip.LENGTH;
      for (int ch = 0; ch < COUNT; ch++) {
        Saved initial = null;
        List<Row> out = track.rows(ch);
        for (Saved sample : input.get(ch)) {
          if (sample.t > end) break;
          if (sample.t <= begin && !event(ch)) {
            initial = sample;
            continue;
          }
          if (sample.t < begin) continue;
          if (initial != null) {
            out.add(new Row(earliest, initial.data));
            initial = null;
          }
          out.add(new Row((int) (sample.t - start), sample.data));
        }
        if (initial != null) out.add(new Row(earliest, initial.data));
      }
      return track.hasCamera() ? track : null;
    }
  }

  private static boolean legal(int ch, int len) {
    return SCHEMA[ch].accepts(len);
  }

  static int crc(byte[] data) {
    CRC32 crc = new CRC32();
    crc.update(data);
    return (int) crc.getValue();
  }

  private static void writeInt(OutputStream out, int n) throws IOException {
    ReplayCodec.writeUnsigned(out, Integer.toUnsignedLong(n));
  }

  private static int readInt(ReplayCodec.ByteSource bytes) throws IOException {
    return (int) ReplayCodec.readUnsigned(bytes, 32);
  }

  private static int bound(ReplayCodec.ByteSource in, int max) throws IOException {
    int n = readInt(in);
    if (n < 0 || n > max) throw new IOException("POV bound");
    return n;
  }

  private static int channel(int ch, List<Row> rows, int cells, OutputStream out,
      ReplayCodec.ByteSource in) throws IOException {
    boolean reading = in != null;
    int count = reading ? bound(in, LIMITS[ch]) : rows.size(), time = 0;
    if (!reading) writeInt(out, count);
    int[] old = NONE;
    for (int i = 0; i < count; i++) {
      Row row = reading ? null : rows.get(i);
      int now = reading ? time + bound(in, ReplayClip.LENGTH - time) : row.t;
      int length = reading ? bound(in, WIDTHS[ch]) : row.v.length;
      if ((cells += length) > MAX_CELLS || !legal(ch, length)
          || now < time || now > ReplayClip.LENGTH) throw new IOException("POV sample bounds");
      int[] value = reading ? Arrays.copyOf(old, length) : row.v;
      if (reading) {
        int next = 0;
        for (int step; (step = bound(in, length - next)) != 0; ) {
          next += step;
          int n = readInt(in);
          value[next - 1] += (n >>> 1) ^ -(n & 1);
        }
        PovSchema.validate(ch, value);
        rows.add(new Row(now, value));
      } else {
        if (ch >= SOUND) PovSchema.validate(ch, value);
        writeInt(out, now - time);
        writeInt(out, length);
        int next = 0;
        for (int j = 0; j < length; j++) {
          int diff = value[j] - (j < old.length ? old[j] : 0);
          if (diff == 0) continue;
          writeInt(out, 1 + j - next);
          next = j + 1;
          writeInt(out, (diff << 1) ^ (diff >> 31));
        }
        writeInt(out, 0);
      }
      time = now;
      old = value;
    }
    return cells;
  }

  private static List<Row> fitCounters(List<Row> rows, int budget) {
    for (int interval = 40; interval <= 160; interval *= 2) {
      List<Row> result = new ArrayList<>();
      Row last = null;
      int used = 0;
      for (int k = 0; k < rows.size(); k++) {
        Row row = rows.get(k);
        if (last != null
            && k + 1 < rows.size()
            && row.t - last.t < interval
            && sameValues(row.v, last.v)) continue;
        if ((used += row.v.length) > budget) break;
        result.add(row);
        last = row;
      }
      if (used <= budget) return result;
    }
    return List.of();
  }

  private static boolean sameValues(int[] a, int[] b) {
    if (a.length != b.length) return false;
    for (int i = 0; i < a.length; i += PovNumbers.STEP)
      if (a[i] != b[i] || (a[i] > 0 && a[i + 4] != b[i + 4])) return false;
    return true;
  }

  byte[] encode(byte[] base) throws IOException { return encodeWithin(base, MAX_FILE); }

  byte[] encode(byte[] base, boolean withSound) throws IOException {
    return encode(base, withSound, true, hasDetails(), MAX_FILE);
  }

  private static final class Block extends DeflaterOutputStream {
    Block(OutputStream target) {
      super(target);
    }

    int inputBytes() {
      return def.getTotalIn();
    }
  }

  private boolean hasDetails() {
    for (int ch = DRAG; ch < COUNT; ch++)
      if (rows(ch).stream().anyMatch(row -> row.v.length != 0)) return true;
    return false;
  }

  byte[] encodeWithin(byte[] base, int limit) throws IOException {
    return encode(base, true, true, hasDetails(), Math.min(limit, MAX_FILE));
  }

  byte[] encode(byte[] base, boolean withSound, boolean withPaths, boolean details) throws IOException {
    return encode(base, withSound, withPaths, details, MAX_FILE);
  }

  private byte[] encode(byte[] base, boolean withSound, boolean withPaths, boolean details, int limit)
      throws IOException {
    withSound &= total(SOUND) != 0;
    withPaths &= total(PROJECTILE) != 0;
    int version = details ? 5 : withPaths ? 4 : withSound ? 3
        : total(LAYOUT) > 0 ? 2 : total(MINIMAP) > 0 ? 1 : 0;
    int channelCount = END_CHANNEL[version];
    sizes = new int[blocks(version)];
    headerBytes = 8 + sizes.length * 4;
    ByteArrayOutputStream packed = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(packed);
    out.writeInt(MAGIC + version);
    out.writeInt(crc(base));
    int cells = 0, rawBytes = 0;
    List<Row> xp = rows(DROPS), buffs = rows(BUFFS);
    for (int group = 0; group < sizes.length; group++) {
      if (group == 3 || group == 4) {
        boolean sound = group == 3;
        int channel = sound ? SOUND : PROJECTILE;
        if ((sound ? withSound : withPaths)
            && (cells + total(channel) * WIDTHS[channel] > MAX_CELLS || total(channel) > LIMITS[channel]))
          return encode(base, withSound && !sound, withPaths && sound, details, limit);
      }
      if (group == 5) {
        int left = MAX_CELLS - cells, dropCells = 0, buffCells = 0;
        for (int ch = DRAG; ch < COUNT; ch++) {
          if (total(ch) > LIMITS[ch]) return encode(base, withSound, withPaths, false, limit);
          for (Row r : rows(ch)) {
            if (ch == DROPS) dropCells += r.v.length;
            else if (ch == BUFFS) buffCells += r.v.length;
            else if ((left -= r.v.length) < 0) return encode(base, withSound, withPaths, false, limit);
          }
        }
        if (dropCells + buffCells > left) {
          int dropShare = (int) ((long) left * dropCells / (dropCells + buffCells));
          xp = fitCounters(xp, dropShare);
          buffs = fitCounters(buffs, left - dropShare);
        }
      }
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      try (Block z = new Block(body)) {
        for (int ch = 0; ch < channelCount; ch++)
          if (SCHEMA[ch].group == group) {
            boolean disabled = ch == SOUND && !withSound || ch == PROJECTILE && !withPaths;
            List<Row> samples = disabled ? List.of() : ch == DROPS ? xp : ch == BUFFS ? buffs : rows(ch);
            cells = channel(ch, samples, cells, z, null);
          }
        rawBytes += z.inputBytes();
      }
      sizes[group] = body.size();
      out.writeInt(sizes[group]);
      body.writeTo(out);
    }
    bytes = packed.size();
    if (bytes > limit || rawBytes > MAX_RAW) {
      if (details) return encode(base, withSound, withPaths, false, limit);
      if (withPaths) return encode(base, withSound, false, false, limit);
      if (withSound) return encode(base, false, false, false, limit);
      throw new IOException("POV limit");
    }
    return packed.toByteArray();
  }

  static PovTrack decode(byte[] payload, byte[] base) throws IOException {
    if (payload == null) return null;
    if (payload.length > MAX_FILE || payload.length < 8) throw new IOException("POV size");
    PovTrack tape = new PovTrack();
    ByteBuffer input = ByteBuffer.wrap(payload);
    int version = input.getInt() - MAGIC;
    if (version < 0 || version >= END_CHANNEL.length || input.getInt() != crc(base))
      throw new IOException("POV source mismatch");
    int channelCount = END_CHANNEL[version];
    tape.sizes = new int[blocks(version)];
    tape.headerBytes = 8 + tape.sizes.length * 4;
    int cells = 0, budget = MAX_RAW;
    for (int group = 0; group < tape.sizes.length; group++) {
      if (input.remaining() < 4) throw new IOException("POV block");
      int size = tape.sizes[group] = input.getInt();
      if (size < 1 || size > input.remaining()) throw new IOException("POV block");
      ByteBuffer section = ReplayCodec.inflate(payload, input.position(), size, budget, false);
      input.position(input.position() + size);
      budget -= section.remaining();
      ReplayCodec.ByteSource data = () -> section.hasRemaining() ? section.get() & 255 : -1;
      for (int ch = 0; ch < channelCount; ch++)
        if (SCHEMA[ch].group == group) cells = channel(ch, tape.rows(ch), cells, null, data);
      if (section.hasRemaining()) throw new IOException("POV trailing section");
    }
    if (input.hasRemaining()) throw new IOException("POV trailing data");
    tape.bytes = payload.length;
    return tape;
  }

  static PovTrack playable(byte[] extra, byte[] base) throws IOException {
    PovTrack tape = decode(extra, base);
    if (tape == null || !tape.hasCamera()) throw new IOException("Missing replay camera");
    return tape;
  }

  static void attach(ReplayClip clip, RecentDeaths.Death entry) {
    if (entry == null || entry.playbackPov() == null) return;
    try {
      clip.pov = playable(entry.playbackPov(), entry.data);
    } catch (IOException | RuntimeException unavailable) {
      clip.pov = null;
    }
  }

  String summary(int base) {
    return String.format(
        Locale.ROOT,
        "Real View | %,d B -> %,d B (+%,d B, +%.1f%%)",
        base,
        base + bytes,
        bytes,
        bytes * 100.0 / base);
  }

}
