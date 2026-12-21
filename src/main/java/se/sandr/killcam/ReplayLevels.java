package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Recorder's skill levels in the 8 x 3 Skills tab order. No XP or other actors. */
final class ReplayLevels {
  static final int COUNT = 24;
  static final class State {
    final byte[] levels; // base, current
    final int total;
    State(byte[] levels, int total) { this.levels = levels; this.total = total; }
    int base(int i) { return levels[2*i] & 255; }
    int current(int i) { return levels[2*i+1] & 255; }
  }

  private final List<Integer> times = new ArrayList<>();
  private final List<State> states = new ArrayList<>();

  void observe(int time, State state) {
    if (state == null) return;
    int last = times.size()-1;
    if (last >= 0 && times.get(last) == time) {
      times.remove(last);
      states.remove(last--);
    }
    if (last >= 0 && states.get(last).total == state.total
        && Arrays.equals(state.levels, states.get(last).levels)) return;
    times.add(time);
    states.add(state);
  }

  State at(int time) {
    int lo = 0, hi = times.size();
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (times.get(mid) <= time) lo = mid + 1;
      else hi = mid;
    }
    return lo == 0 ? null : states.get(lo-1);
  }

  boolean empty() { return states.isEmpty(); }

  byte[] encode() {
    if (empty()) return new byte[0];
    ByteBuffer out = ByteBuffer.allocate(states.size() * (7 + COUNT*2));
    State before = null;
    for (int n=0; n<states.size(); n++) {
      State s = states.get(n);
      int mask = 0;
      for (int i=0;i<COUNT;i++)
        if (before == null || s.base(i) != before.base(i) || s.current(i) != before.current(i)) mask |= 1 << i;
      out.putShort(times.get(n).shortValue()).putShort((short)s.total);
      out.put((byte)(mask >> 16)).putShort((short)mask);
      for (int i=0;i<COUNT;i++) if ((mask & (1<<i)) != 0) out.put(s.levels, i*2, 2);
      before = s;
    }
    return Arrays.copyOf(out.array(), out.position());
  }

  void read(ByteBuffer input, int start, int end) throws IOException {
    State previous = null;
    int last = start-1;
    while (input.hasRemaining()) {
      if (input.remaining() < 7 || states.size() >= ReplayClip.MAX_FRAMES) throw new IOException("Invalid skill block");
      int time = input.getShort() & 65535, total = input.getShort() & 65535;
      int mask = ((input.get() & 255) << 16) | (input.getShort() & 65535);
      if (time <= last || time > end || total < 1 || total > 3000 || (previous == null && mask != 0xffffff)
          || input.remaining() < 2*Integer.bitCount(mask)) throw new IOException("Invalid skill change");
      byte[] values = previous == null ? new byte[COUNT*2] : previous.levels.clone();
      for (int i=0;i<COUNT;i++) if ((mask & (1<<i)) != 0) {
        input.get(values, i*2, 2);
        if (values[2*i]<1 || values[2*i]>99) throw new IOException("Invalid skill level");
      }
      previous = new State(values,total);
      states.add(previous);
      times.add(time);
      last = time;
    }
  }
}
