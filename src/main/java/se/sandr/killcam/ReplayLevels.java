package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;

/** Recorder's skill levels in the 8 x 3 Skills tab order. No XP or other actors. */
final class ReplayLevels {
  static final int COUNT = 24;
  @AllArgsConstructor
  static final class State {
    final byte[] levels; // base, current
    final int total;
    int base(int i) { return levels[2*i] & 255; }
    int current(int i) { return levels[2*i+1] & 255; }
  }

  @AllArgsConstructor
  private static final class Frame {
    final int time;
    final State state;
  }

  private final List<Frame> frames = new ArrayList<>();

  void observe(int time, State state) {
    if (state == null) return;
    int last = frames.size() - 1;
    if (last >= 0 && frames.get(last).time == time) frames.remove(last--);
    if (last >= 0) {
      State previous = frames.get(last).state;
      if (previous.total == state.total && Arrays.equals(state.levels, previous.levels)) return;
    }
    frames.add(new Frame(time, state));
  }

  State at(int time) {
    int index = ReplayClip.lastAt(frames, time, f -> f.time);
    return index < 0 ? null : frames.get(index).state;
  }

  boolean empty() { return frames.isEmpty(); }

  byte[] encode() {
    if (empty()) return new byte[0];
    ByteBuffer out = ByteBuffer.allocate(frames.size() * (7 + COUNT*2));
    State before = null;
    for (Frame frame : frames) {
      State s = frame.state;
      int mask = 0;
      for (int i=0;i<COUNT;i++)
        if (before == null || s.base(i) != before.base(i) || s.current(i) != before.current(i)) mask |= 1 << i;
      out.putShort((short)frame.time).putShort((short)s.total);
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
      if (input.remaining() < 7 || frames.size() >= ReplayClip.MAX_FRAMES) throw new IOException("Invalid skill block");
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
      frames.add(new Frame(time, previous));
      last = time;
    }
  }
}
