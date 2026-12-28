package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;

final class ReplayLevels {
  static final int COUNT = 24;
  static final int PRAYER = 12;
  @AllArgsConstructor
  static final class State {
    final byte[] levels;
    final int total;
    int base(int i) { return levels[2*i] & 255; }
    int current(int i) { return levels[2*i+1] & 255; }
  }

  @AllArgsConstructor
  static final class Sample {
    final int time;
    final State state;

    boolean usePrayerOrb(PovTrack.Row vital) {
      return vital != null && vital.v.length == PovTrack.WIDTHS[PovTrack.VITAL]
          && vital.v[2] >= 0 && vital.v[2] <= 255 && vital.v[3] >= 1 && vital.v[3] <= 99
          && (vital.t > time || state.base(PRAYER) < 1 || state.base(PRAYER) > 99);
    }
  }
  private final List<Sample> samples = new ArrayList<>();

  void observe(int time, State state) {
    if (state == null) return;
    int last = samples.size()-1;
    if (last >= 0 && samples.get(last).time == time) samples.remove(last--);
    State previous = last < 0 ? null : samples.get(last).state;
    if (previous != null && previous.total == state.total && Arrays.equals(previous.levels, state.levels)) return;
    samples.add(new Sample(time, state));
  }

  State at(int time) {
    var sample = atSample(time);
    return sample == null ? null : sample.state;
  }

  Sample atSample(int time) {
    int index = ReplayClip.lastAt(samples, time, sample -> sample.time);
    return index < 0 ? null : samples.get(index);
  }

  boolean empty() { return samples.isEmpty(); }

  byte[] encode() {
    if (empty()) return new byte[0];
    ByteBuffer out = ByteBuffer.allocate(samples.size() * (7 + COUNT*2));
    State before = null;
    for (Sample sample : samples) {
      State s = sample.state;
      int mask = 0;
      for (int i=0;i<COUNT;i++)
        if (before == null || s.base(i) != before.base(i) || s.current(i) != before.current(i)) mask |= 1 << i;
      out.putShort((short)sample.time).putShort((short)s.total);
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
      if (input.remaining() < 7 || samples.size() >= ReplayClip.MAX_FRAMES) throw new IOException("Invalid skill block");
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
      samples.add(new Sample(time, previous));
      last = time;
    }
  }
}
