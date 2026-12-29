package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.check;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import lombok.AllArgsConstructor;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.ReplayCodec.Block;
import static se.sandr.killcam.ReplayCrowd.*;
import static java.lang.Math.*;

final class ReplayPrecision {
  static final String HEADER = "HCW-Actor-Motion", BARS_HEADER = "HCW-Player-Bars";
  static final int BAR_WIDTH = 30, MOTION = 7, BARS = 5, BARS_AND_MOTION = 3;
  static final int MAX_SPOTS = 3;
  private static final int MAX_ACTORS = MAX_SNAPSHOTS * ACTOR_LIMIT, ACTOR_BYTES = 7 + MAX_SPOTS * 6;
  private static final int PREFIX = 3;

  @AllArgsConstructor
  @lombok.EqualsAndHashCode
  static final class Spot {
    final int id, frame, height;
  }

  private static final byte[] EMPTY = new byte[0];

  static byte[] encode(ReplayClip clip, int kind, int room, boolean bars) throws IOException {
    if (room <= PREFIX) return EMPTY;
    int count = 0, bytes = 0;
    boolean dense = false, present = false;
    Frame focus = null;
    for (var frame : clip.crowd.frames) {
      if (focus == null || frame.time <= clip.eventTime() && frame.members.length > 0) focus = frame;
      dense |= frame.members.length > 2 * STANDARD_PER_TYPE;
      for (var member : frame.members) {
        ActorData actor = member.actor;
        if (bars) {
          if (member.model >= 0) continue;
          validateBar(actor.playerBar, actor.barDelay, actor.previousBar);
          present |= actor.playerBar >= 0;
          if (actor.barDelay > 0) bytes += 2;
        } else {
          present |= actor.motion != null || actor.spots != null;
          if (actor.motion != null) bytes += actor.motion.movement < 0 ? 2 : 6;
          if (actor.spots != null) bytes += 6 * min(MAX_SPOTS, actor.spots.length);
        }
        count++;
      }
    }
    if (!present) return EMPTY;
    if (bars) check(count <= MAX_SNAPSHOTS * PLAYER_LIMIT, "Player bar count");
    else if (count > MAX_ACTORS) return EMPTY;
    var out = ByteBuffer.allocate(count + bytes);
    try (var block = new Block(false, min(min(room, 65535), out.capacity() + 128))) {
      BitSet keep = null;
      for (int cap : new int[]{0, PLAYER_LIMIT, 20, 5, 1}) {
        if (cap > 0) {
          if (cap >= focus.members.length) continue;
          keep = new BitSet();
          if (clip.publicTrack)
            for (var actor : focus.members) if (actor.key == 0 && actor.model < 0) keep.set(0);
          for (int type = 0; type < 2; type++)
            for (var actor : focus.members) {
              if (keep.cardinality() >= cap) break;
              if ((actor.model < 0) == (type == 0)) keep.set(actor.key);
            }
        }
        write(clip, out.clear(), keep, bars);
        if (cap > 0 && out.position() == count) break;
        int n = block.encode(out, PREFIX);
        if (n > 0) {
          ByteBuffer.wrap(block.bytes).put((byte)kind).putShort((short)(n - PREFIX));
          return Arrays.copyOf(block.bytes, n);
        }
        check(!bars, "Cannot encode player bars");
        if (!dense) break;
      }
      return EMPTY;
    }
  }

  private static void write(ReplayClip clip, ByteBuffer out, BitSet keep, boolean bars) {
    for (var frame : clip.crowd.frames) {
      for (var member : frame.members) {
        ActorData actor = member.actor;
        if (bars) {
          if (member.model >= 0) continue;
          out.put((byte)((actor.playerBar + 1) | (actor.barDelay > 0 ? 128 : 0)));
          if (actor.barDelay > 0) out.put((byte)actor.barDelay).put((byte)(actor.previousBar + 1));
          continue;
        }
        MotionData m = keep == null || keep.get(member.key) ? actor.motion : null;
        int n = actor.spots == null ? 0 : min(MAX_SPOTS, actor.spots.length);
        out.put((byte)(n << 3 | (m == null ? 0 : 1 | (m.action ? 2 : 0) | (m.movement >= 0 ? 4 : 0))));
        if (m != null) {
          out.put((byte)m.x).put((byte)m.y);
          if (m.movement >= 0) out.putShort((short)m.movement).putShort((short)m.frame);
        }
        for (int i = 0; i < n; i++) {
          Spot spot = actor.spots[i];
          out.putShort((short)spot.id).putShort((short)spot.frame).putShort((short)spot.height);
        }
      }
    }
  }

  private static void validateBar(int fill, int delay, int previous) throws IOException {
    check(fill >= -1 && fill <= BAR_WIDTH && delay >= 0 && delay < SAMPLE_MS
        && (delay == 0 || fill >= 0 && previous >= -1 && previous <= BAR_WIDTH), "Invalid player bar");
  }

  private final ByteBuffer bars, data;

  ReplayPrecision(ByteBuffer input, int kind, int tag) throws IOException {
    bars = tag == MOTION ? null
        : unpack(input, kind, MAX_SNAPSHOTS * PLAYER_LIMIT * 3);
    data = tag == BARS ? null : unpack(input, kind, MAX_ACTORS * ACTOR_BYTES);
  }

  private static ByteBuffer unpack(ByteBuffer input, int kind, int limit) throws IOException {
    check(input.remaining() >= PREFIX && input.get() == kind, "Motion category");
    int n = input.getShort() & 65535;
    check(n > 0 && n <= input.remaining(), "Motion length");
    ByteBuffer result = ReplayCodec.inflate(input.array(), input.position(), n, limit, false);
    input.position(input.position() + n);
    return result;
  }

  void apply(Member member) throws IOException {
    int flags = data == null ? 0 : data.get() & 255;
    int code = bars != null && member.model < 0 ? bars.get() & 255 : 0;
    int bar = (code & 127) - 1;
    int delay = code >= 128 ? bars.get() & 255 : 0;
    check(code < 128 || delay > 0, "Invalid bar delay");
    int previous = delay > 0 ? (bars.get() & 255) - 1 : 0;
    validateBar(bar, delay, previous);
    if (flags == 0 && bar < 0) return;
    int effects = flags >>> 3;
    check(effects <= MAX_SPOTS && ((flags & 6) == 0 || (flags & 1) != 0), "Motion flags");
    ActorData a = member.actor;
    a.playerBar = bar;
    a.barDelay = delay;
    a.previousBar = previous;
    if ((flags & 1) != 0) {
      int x = data.get(), y = data.get();
      check(x >= 0 && y >= 0, "Invalid sub-tile coordinates");
      int movement = (flags & 4) == 0 ? -1 : data.getShort() & 65535;
      a.motion = new MotionData(x, y, movement, movement < 0 ? 0 : data.getShort() & 65535, (flags & 2) != 0);
    }
    if (effects > 0) {
      a.spots = new Spot[effects];
      for (int j = 0; j < effects; j++) {
        var spot = new Spot(data.getShort() & 65535, data.getShort() & 65535, data.getShort());
        check(abs(spot.height) <= 4096, "Invalid spot height");
        a.spots[j] = spot;
      }
    }
  }

  void finish(ReplayClip clip) throws IOException {
    check(!clip.crowd.frames.isEmpty() && (data == null || !data.hasRemaining())
        && (bars == null || bars.position() > 0 && !bars.hasRemaining()), "Mismatched actor data");
  }

  static boolean present(byte[] wire) {
    return wire.length >= 7 && ReplayDetails.envelope(wire)
        && ((wire[1] & 7) == MOTION || (wire[1] & 7) == BARS || (wire[1] & 7) == BARS_AND_MOTION);
  }

  static boolean hasBars(byte[] wire) { return present(wire) && (wire[1] & 7) != MOTION; }

  static byte[] withoutBars(byte[] wire) {
    return hasBars(wire) ? stripBlock(wire, (wire[1] & 7) == BARS ? wire[4] : MOTION) : wire;
  }

  private static byte[] stripBlock(byte[] wire, int kind) {
    int remove = PREFIX + (ByteBuffer.wrap(wire).getShort(5) & 65535);
    int size = ReplayDetails.detailsLength(wire);
    if (remove > size || size + 4 >= wire.length) throw new IllegalArgumentException("Invalid motion prefix");
    if (remove == size && kind == ReplayDetails.HCW && (wire[1] & ~7) == 0)
      return ReplayDetails.inner(wire);
    var result = new byte[wire.length - remove];
    ByteBuffer.wrap(result).put(wire[0]).put((byte)((wire[1] & ~7) | kind)).putShort((short)(size - remove))
        .put(wire, 4 + remove, wire.length - 4 - remove);
    return result;
  }

}
