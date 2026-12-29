package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.check;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;
import lombok.RequiredArgsConstructor;

final class PovTrack {
  static final int MAGIC = 0x504f5601, MAX_FILE = 256 * 1024, MAX_RAW = 512 * 1024;
  static final int CAM = 0, POINTER = 1, CLICKS = 2, ACTION = 3, VITAL = 4, BAG = 5, GEAR = 6, PANEL = 7,
      ICONS = 8, MENU = 9, DEST = 10, MINIMAP = 11, LAYOUT = 12, SOUND = 13, PROJECTILE = 14,
      DRAG = 15, STATUS = 16, DROPS = 17, BUFFS = 18, OPTIONS = 19, HOVER = 20, DOTS = 21,
      TOOLTIP = 22, COUNT = 23;
  private static final int[] END_CHANNEL = {MINIMAP, LAYOUT, SOUND, PROJECTILE, DRAG, COUNT};

  private static final int[][] GROUPS = {
      { CAM, MINIMAP },
      { POINTER, CLICKS, ACTION },
      { VITAL, BAG, GEAR, PANEL, ICONS, MENU, DEST, LAYOUT },
      { SOUND }, { PROJECTILE },
      { DRAG, STATUS, DROPS, BUFFS, OPTIONS, HOVER, DOTS, TOOLTIP }
  };

  // Bounds in protocol order. Each row covers the same ids in both tables.
  static final int[] WIDTHS = {
      12, 3, 3, 6, 16, 56, 22, 6,                 // camera through panel
      6 * 144, 5 + 3 * 16, 2, 2, PovLayout.SIZE,  // icons through layout
      4, 8, 4, 8, PovNumbers.MAX, PovNumbers.MAX,  // sound through buffs
      1 + 3 * 16, 6, 2 * ReplayCrowd.PLAYER_LIMIT, PovBooks.MAX  // options through tooltip
  };
  static final int[] LIMITS = {
      1024, 1152, 256, 256, 900, 240, 240, 520,
      160, 240, 720, 1024, 768,
      512, 4096, 240, 420, 900, 240,
      240, 800, 128, 300
  };
  static final int[] NONE = new int[0];

  private static boolean accepts(int id, int length) {
    if (length == 0) return !event(id);
    if (length < 0 || length > WIDTHS[id]) return false;
    switch (id) {
      case ICONS: return length % 6 == 0;
      case MENU: return length >= 5 && (length - 5) % 3 == 0;
      case OPTIONS: return length >= 4 && (length - 4) % 3 == 0;
      case TOOLTIP: return length >= 8 && (length - 8) % 3 == 0;
      case DROPS:
      case BUFFS: return length % PovNumbers.STEP == 0;
      case DOTS: return length % 2 == 0;
      default: return length == WIDTHS[id];
    }
  }

  static boolean shareable(int ch) { return ch >= CAM && ch <= HOVER || ch == TOOLTIP; }

  private static final int MAX_CELLS = 180000;

  @RequiredArgsConstructor
  static final class Row {
    final int t;
    final int[] v;
  }

  private final List<ArrayList<Row>> channels = new ArrayList<>(COUNT);

  PovTrack() {
    for (int i = 0; i < COUNT; i++) channels.add(new ArrayList<>());
  }

  static boolean event(int ch) { return ch == CLICKS || ch == ACTION || ch == SOUND || ch == PROJECTILE; }

  List<Row> rows(int channel) { return channels.get(channel); }

  List<Row> reserve(int channel, int count) {
    var rows = channels.get(channel);
    rows.ensureCapacity(count);
    return rows;
  }

  int index(int channel, int t) { return ReplayClip.lastAt(rows(channel), t, e -> e.t); }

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

  int total(int ch) { return rows(ch).size(); }

  boolean hasCamera() {
    for (Row row : rows(CAM)) if (row.v.length == WIDTHS[CAM]) return true;
    return false;
  }

  @RequiredArgsConstructor
  static class Sample {
    private final PovTrack tape;
    final int t;
    private final Row[] rows = new Row[COUNT];
    private int resolved;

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

  static final class Buffer {
    private static final int RETAIN = 20000;

    @RequiredArgsConstructor
    private static final class Saved {
      final long t;
      final int[] data;
    }

    private final List<Deque<Saved>> input = new ArrayList<>(COUNT);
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

    void clear(long t, int first, int second) {
      put(first, t, NONE);
      put(second, t, NONE);
    }

    void clear(long t, int... channels) { for (int channel : channels) put(channel, t, NONE); }

    synchronized void putPrefix(int channel, long t, int[] data, int length) {
      if (closed || length > data.length || !accepts(channel, length)) return;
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
      long cutoff = t - RETAIN;
      Saved previous = null;
      while (!q.isEmpty() && q.getFirst().t < cutoff) previous = q.removeFirst();
      if (previous != null && !event(channel) && (q.isEmpty() || q.getFirst().t > cutoff))
        q.addFirst(previous);
      q.addLast(new Saved(t, length == 0 ? NONE : Arrays.copyOf(data, length)));
    }

    synchronized void close() {
      closed = true;
      for (var q : input) q.clear();
    }

    synchronized PovTrack take(long start, int earliest) {
      if (closed) return null;
      var track = new PovTrack();
      long begin = start + earliest, end = start + ReplayClip.LENGTH;
      for (int ch = 0; ch < COUNT; ch++) {
        var queue = input.get(ch);
        List<Row> out = track.reserve(ch, queue.size());
        Saved initial = null;
        for (Saved row : queue) {
          if (row.t > end) break;
          if (row.t < begin) {
            if (!event(ch)) initial = row;
            continue;
          }
          if (initial != null && row.t > begin) out.add(new Row(earliest, initial.data));
          initial = null;
          out.add(new Row((int) (row.t - start), row.data));
        }
        if (initial != null) out.add(new Row(earliest, initial.data));
      }
      return track.hasCamera() ? track : null;
    }
  }

  static int crc(byte[] data) {
    var crc = new CRC32();
    crc.update(data);
    return (int) crc.getValue();
  }

  private static final class Deltas extends BufferedOutputStream {
    int cells;

    Deltas(OutputStream block) { super(block, 2048); }

    void integer(int n) throws IOException { ReplayCodec.writeUnsigned(this, Integer.toUnsignedLong(n)); }

    void channel(int id, List<Row> rows) throws IOException {
      check(rows.size() <= LIMITS[id], "POV channel limit");
      integer(rows.size());
      int[] previous = NONE;
      int time = 0;
      for (Row row : rows) {
        int[] value = row.v;
        cells += value.length;
        check(cells <= MAX_CELLS && accepts(id, value.length) && row.t >= time
            && row.t <= ReplayClip.LENGTH, "POV sample bounds");
        if (id >= SOUND) PovSchema.check(id, value, false);
        integer(row.t - time);
        integer(value.length);
        int next = 0;
        for (int j = 0; j < value.length; j++) {
          int diff = value[j] - (j < previous.length ? previous[j] : 0);
          if (diff == 0) continue;
          integer(1 + j - next);
          next = j + 1;
          integer((diff << 1) ^ (diff >> 31));
        }
        integer(0);
        previous = value;
        time = row.t;
      }
    }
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

  private static final class Packed extends ByteArrayOutputStream {
    void patch(int offset, int value) { ByteBuffer.wrap(buf).putInt(offset, value); }
    byte[] prefix(int bytes) { return Arrays.copyOf(buf, bytes); }
  }

  private boolean hasDetails() {
    for (int ch = DRAG; ch < COUNT; ch++)
      for (Row row : rows(ch)) if (row.v.length != 0) return true;
    return false;
  }

  byte[] encodeWithin(byte[] base, int limit) throws IOException {
    return encode(base, true, true, hasDetails(), Math.min(limit, MAX_FILE));
  }

  private byte[] encode(byte[] base, boolean withSound, boolean withPaths, boolean details,
      int limit) throws IOException {
    int basic = total(LAYOUT) > 0 ? 2 : total(MINIMAP) > 0 ? 1 : 0;
    int version = basic, last = details ? 5 : withPaths && total(PROJECTILE) > 0 ? 4
        : withSound && total(SOUND) > 0 ? 3 : 2;
    List<List<Row>> selected = new ArrayList<>(channels);
    var packed = new Packed();
    var out = new DataOutputStream(packed);
    out.writeInt(MAGIC);
    out.writeInt(crc(base));
    int rawBytes = 0, accepted = 0;
    var zip = new Deflater();
    try (var body = new DeflaterOutputStream(packed, zip)) {
      var deltas = new Deltas(body);
      for (int group = 0; group <= last; group++) {
        boolean include = true;
        if (group == 3 || group == 4) {
          int ch = group == 3 ? SOUND : PROJECTILE;
          include = (group == 3 ? withSound : withPaths) && total(ch) > 0
              && total(ch) <= LIMITS[ch] && deltas.cells + total(ch) * WIDTHS[ch] <= MAX_CELLS;
          if (!include) selected.set(ch, List.of());
        }
        if (group == 5 && !fitDetails(selected, MAX_CELLS - deltas.cells)) break;
        int start = packed.size();
        out.writeInt(0);
        zip.reset();
        int end = END_CHANNEL[last == 2 ? basic : last];
        for (int ch : GROUPS[group])
          if (ch < end) deltas.channel(ch, selected.get(ch));
        deltas.flush();
        body.finish();
        rawBytes += zip.getTotalIn();
        if (rawBytes > MAX_RAW || packed.size() > limit) break;
        packed.patch(start, packed.size() - start - 4);
        if (group >= 2 && include) {
          accepted = packed.size();
          if (group > 2) version = group;
        }
      }
    } finally { zip.end(); }
    // Older versions omit the empty map/layout columns from the mandatory blocks.
    if (version < 2 && last > 2) return encode(base, false, false, false, limit);
    check(accepted > 0, "POV limit");
    packed.patch(0, MAGIC + version);
    return packed.prefix(accepted);
  }

  private boolean fitDetails(List<List<Row>> selected, int room) {
    int drops = 0, buffs = 0;
    for (int ch = DRAG; ch < COUNT; ch++) {
      if (total(ch) > LIMITS[ch]) return false;
      for (Row row : rows(ch)) {
        if (ch == DROPS) drops += row.v.length;
        else if (ch == BUFFS) buffs += row.v.length;
        else if ((room -= row.v.length) < 0) return false;
      }
    }
    if (drops + buffs > room) {
      int share = (int) ((long) room * drops / (drops + buffs));
      selected.set(DROPS, fitCounters(rows(DROPS), share));
      selected.set(BUFFS, fitCounters(rows(BUFFS), room - share));
    }
    return true;
  }

  // One cursor consumes all groups. Verification retains at most one row at a
  // time and cannot publish a partially valid track.
  private static final class Input implements ReplayCodec.ByteSource {
    ByteBuffer block;
    int cells;
    boolean camera;

    @Override public int read() { return block.hasRemaining() ? block.get() & 255 : -1; }

    int bound(int limit) throws IOException {
      long value = ReplayCodec.readUnsigned(this, 32);
      check(value >= 0 && value <= limit, "POV bound");
      return (int) value;
    }

    void channel(int id, PovTrack target) throws IOException {
      int count = bound(LIMITS[id]), time = 0;
      var rows = target == null ? null : target.reserve(id, count);
      int[] value = NONE;
      for (int i = 0; i < count; i++) {
        time += bound(ReplayClip.LENGTH - time);
        int length = bound(WIDTHS[id]);
        cells += length;
        check(cells <= MAX_CELLS && accepts(id, length), "POV sample bounds");
        if (rows != null || value.length != length) value = Arrays.copyOf(value, length);
        int index = 0;
        for (int step; (step = bound(length - index)) != 0; ) {
          index += step;
          int delta = (int) ReplayCodec.readUnsigned(this, 32);
          value[index - 1] += (delta >>> 1) ^ -(delta & 1);
        }
        PovSchema.check(id, value, rows == null);
        if (rows != null) rows.add(new Row(time, value));
        if (id == CAM && length > 0) camera = true;
      }
    }
  }

  private static boolean read(byte[] payload, byte[] base, PovTrack target) throws IOException {
    if (payload == null) return false;
    check(payload.length >= 8 && payload.length <= MAX_FILE, "POV size");
    var in = ByteBuffer.wrap(payload);
    int version = in.getInt() - MAGIC;
    check(version >= 0 && version < END_CHANNEL.length && in.getInt() == crc(base), "POV source mismatch");
    int count = Math.max(3, version + 1), budget = MAX_RAW;
    var input = new Input();
    for (int group = 0; group < count; group++) {
      check(in.remaining() >= 4, "POV block");
      int size = in.getInt();
      check(size >= 1 && size <= in.remaining(), "POV block");
      input.block = ReplayCodec.inflate(payload, in.position(), size, budget, false);
      in.position(in.position() + size);
      budget -= input.block.remaining();
      for (int id : GROUPS[group])
        if (id < END_CHANNEL[version]) input.channel(id, target);
      check(!input.block.hasRemaining(), "POV trailing section");
    }
    check(!in.hasRemaining(), "POV trailing data");
    return input.camera;
  }

  static PovTrack playable(byte[] extra, byte[] base) throws IOException {
    var track = new PovTrack();
    check(read(extra, base, track), "Missing replay camera");
    return track;
  }

  static void requirePublic(byte[] extra, byte[] base) throws IOException {
    check(read(extra, base, null), "Missing replay camera");
  }

  static void attach(ReplayClip clip, RecentDeaths.Death entry) {
    if (entry == null || entry.playbackPov() == null) return;
    try {
      clip.pov = playable(entry.playbackPov(), entry.data);
    } catch (IOException | RuntimeException unavailable) {
      clip.pov = null;
    }
  }
}
