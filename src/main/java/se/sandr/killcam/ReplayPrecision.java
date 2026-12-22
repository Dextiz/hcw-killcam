package se.sandr.killcam;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import lombok.AllArgsConstructor;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;

/** Visible player bars and motion in the exact order of the filtered crowd. */
final class ReplayPrecision {
  static final String HEADER = "HCW-Actor-Motion";
  static final String BARS_HEADER = "HCW-Player-Bars";
  static final int BAR_WIDTH = 30;
  // These masks cannot be a single death type. The real category is in the first block.
  static final int MOTION = 7, BARS = 5, BARS_AND_MOTION = 3;
  static final int MAX_SPOTS = 3;
  private static final int MAX_ACTORS = ReplayCrowd.MAX_SNAPSHOTS * ReplayCrowd.ACTOR_LIMIT;
  private static final int ACTOR_BYTES = 7 + MAX_SPOTS * 6;
  private static final int PREFIX = 3;

  @AllArgsConstructor
  static final class Spot {
    final int id, frame, height;
  }

  static byte[] encode(ReplayClip clip, int kind, int room) {
    if (room <= PREFIX) return new byte[0];
    int count = 0;
    boolean detailed = false, dense = false;
    for (var frame : clip.crowd.frames) {
      count += frame.members.length;
      dense |= frame.members.length > 2 * ReplayCrowd.STANDARD_PER_TYPE;
      for (var member : frame.members)
        detailed |= member.actor.motion != null || member.actor.spots != null;
    }
    if (!detailed || count > MAX_ACTORS) return new byte[0];
    ByteBuffer out = ByteBuffer.allocate(count * ACTOR_BYTES);
    byte[] block = new byte[Math.min(Math.min(room, 65535), out.capacity() + 128)];
    Deflater zip = new Deflater(Deflater.BEST_SPEED);
    try {
      write(clip, out, null);
      byte[] full = pack(zip, out, block, kind);
      if (full != null) return full;
      if (!dense) return new byte[0];

      // If the full extension won't fit, keep continuous tracks for a smaller set. All actors
      // retain their base animations and tile positions. Keep spot effects across both teams.
      var focus = clip.crowd.frames.get(0);
      for (var frame : clip.crowd.frames) {
        if (frame.time > clip.eventTime()) break;
        if (frame.members.length > 0) focus = frame;
      }
      BitSet keep = new BitSet();
      for (int cap : new int[]{ReplayCrowd.PLAYER_LIMIT, 20, 5, 1}) {
        if (cap >= focus.members.length) continue;
        keep.clear();
        if (clip.publicTrack)
          for (var m : focus.members) if (m.key == 0 && m.model < 0) keep.set(0);
        for (int type = 0; type < 2; type++)
          for (var m : focus.members) {
            if (keep.cardinality() >= cap) break;
            if ((m.model < 0) == (type == 0)) keep.set(m.key);
          }
        out.clear();
        write(clip, out, keep);
        if (out.position() == count) break;
        byte[] subset = pack(zip, out, block, kind);
        if (subset != null) return subset;
      }
      return new byte[0];
    } finally {
      zip.end();
    }
  }

  private static void write(ReplayClip clip, ByteBuffer out, BitSet keep) {
    for (var frame : clip.crowd.frames) {
      for (var member : frame.members) {
        ActorData actor = member.actor;
        MotionData m = keep == null || keep.get(member.key) ? actor.motion : null;
        int n = actor.spots == null ? 0 : Math.min(MAX_SPOTS, actor.spots.length);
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

  private static byte[] pack(Deflater zip, ByteBuffer out, byte[] block, int kind) {
    zip.reset();
    zip.setInput(out.array(), 0, out.position());
    zip.finish();
    int n = zip.deflate(block, PREFIX, block.length - PREFIX);
    if (!zip.finished()) return null;
    ByteBuffer.wrap(block).put((byte)kind).putShort((short)n);
    return Arrays.copyOf(block, PREFIX + n);
  }

  // One byte per player pose in the filtered roster. A hit between poses also carries
  // the previous fill and the delay to impact, so seeking never shows damage early.
  static byte[] encodeBars(ReplayClip clip, int kind) throws IOException {
    int count = 0;
    boolean visible = false;
    for (var frame : clip.crowd.frames) for (var m : frame.members) {
      if (m.model >= 0) continue;
      validateBar(m.actor.playerBar, m.actor.barDelay, m.actor.previousBar);
      count++;
      visible |= m.actor.playerBar >= 0;
    }
    if (!visible) return new byte[0];
    if (count > ReplayCrowd.MAX_SNAPSHOTS * ReplayCrowd.PLAYER_LIMIT) throw new IOException("Player bar count");
    ByteBuffer out = ByteBuffer.allocate(count * 3);
    for (var frame : clip.crowd.frames) for (var m : frame.members) {
      if (m.model >= 0) continue;
      ActorData a = m.actor;
      out.put((byte)((a.playerBar + 1) | (a.barDelay > 0 ? 128 : 0)));
      if (a.barDelay > 0) out.put((byte)a.barDelay).put((byte)(a.previousBar + 1));
    }
    Deflater zip = new Deflater(Deflater.BEST_SPEED);
    try {
      byte[] block = pack(zip, out, new byte[out.position() + 128], kind);
      if (block == null) throw new IOException("Cannot encode player bars");
      return block;
    } finally {
      zip.end();
    }
  }

  private static void validateBar(int fill, int delay, int previous) throws IOException {
    if (fill < -1 || fill > BAR_WIDTH || delay < 0 || delay >= ReplayCrowd.SAMPLE_MS
        || delay > 0 && (fill < 0 || previous < -1 || previous > BAR_WIDTH))
      throw new IOException("Invalid player bar");
  }

  private static ByteBuffer unpack(ByteBuffer input, ReplayClip clip, int limit) throws IOException {
    if (input.remaining() < PREFIX || input.get() != clip.kind) throw new IOException("Motion category");
    int n = input.getShort() & 65535;
    if (n == 0 || n > input.remaining() || clip.crowd.frames.isEmpty()) throw new IOException("Motion length");
    Inflater decoder = new Inflater();
    try {
      decoder.setInput(input.array(), input.position(), n);
      input.position(input.position() + n);
      byte[] raw = new byte[limit + 1];
      int size = decoder.inflate(raw);
      if (!decoder.finished() || decoder.getRemaining() != 0 || size >= raw.length)
        throw new IOException("Motion overflow");
      return ByteBuffer.wrap(raw, 0, size);
    } catch (DataFormatException e) {
      throw new IOException("Invalid motion data", e);
    } finally {
      decoder.end();
    }
  }

  static void read(ByteBuffer input, ReplayClip clip, int tag) throws IOException {
    int count = 0, players = 0;
    for (var frame : clip.crowd.frames) for (var m : frame.members) {
      count++;
      if (m.model < 0) players++;
    }
    ByteBuffer bars = tag == MOTION ? null : unpack(input, clip, players * 3);
    if (bars != null && (players == 0 || bars.remaining() < players)) throw new IOException("Player bar count");
    ByteBuffer data = tag == BARS ? null : unpack(input, clip, Math.min(MAX_ACTORS, count) * ACTOR_BYTES);
    try {
      for (var frame : clip.crowd.frames) {
        for (int i = 0; i < frame.members.length; i++) {
          var member = frame.members[i];
          int flags = data == null ? 0 : data.get() & 255;
          int code = bars != null && member.model < 0 ? bars.get() & 255 : 0;
          int bar = (code & 127) - 1;
          int delay = code >= 128 ? bars.get() & 255 : 0;
          if (code >= 128 && delay == 0) throw new IOException("Invalid bar delay");
          int previous = delay > 0 ? (bars.get() & 255) - 1 : 0;
          validateBar(bar, delay, previous);
          if (flags == 0 && bar < 0) continue;
          int effects = flags >>> 3;
          if (effects > MAX_SPOTS || (flags & 6) != 0 && (flags & 1) == 0)
            throw new IOException("Motion flags");
          // Unchanged base samples share their actor. Never mutate a previous observation.
          ActorData a = member.actor.withBar(bar, delay, previous);
          if ((flags & 1) != 0) {
            int x = data.get(), y = data.get();
            if (x < 0 || y < 0) throw new IOException("Invalid sub-tile coordinates");
            int movement = (flags & 4) == 0 ? -1 : data.getShort() & 65535;
            a.motion = new MotionData(x, y, movement, movement < 0 ? 0 : data.getShort() & 65535, (flags & 2) != 0);
          }
          if (effects > 0) {
            a.spots = new Spot[effects];
            for (int j = 0; j < effects; j++) {
              var spot = new Spot(data.getShort() & 65535, data.getShort() & 65535, data.getShort());
              if (Math.abs(spot.height) > 4096) throw new IOException("Invalid spot height");
              a.spots[j] = spot;
            }
          }
          frame.members[i] = new ReplayCrowd.Member(member.key, member.model, a);
        }
      }
      if (data != null && data.hasRemaining() || bars != null && bars.hasRemaining())
        throw new IOException("Trailing actor data");
    } catch (BufferUnderflowException e) {
      throw new IOException("Invalid motion data", e);
    }
  }

  static boolean present(byte[] wire) {
    return wire.length >= 7 && (wire[0] == ReplayDetails.SHARED || wire[0] == ReplayDetails.PRIVATE)
        && ((wire[1] & 7) == MOTION || (wire[1] & 7) == BARS || (wire[1] & 7) == BARS_AND_MOTION);
  }

  static boolean hasBars(byte[] wire) {
    return present(wire) && (wire[1] & 7) != MOTION;
  }

  static byte[] withoutBars(byte[] wire) {
    return hasBars(wire) ? stripBlock(wire, (wire[1] & 7) == BARS ? wire[4] : MOTION) : wire;
  }

  static byte[] strip(byte[] wire) {
    byte[] motion = withoutBars(wire);
    return present(motion) ? stripBlock(motion, motion[4]) : motion;
  }

  private static byte[] stripBlock(byte[] wire, int kind) {
    int remove = PREFIX + (ByteBuffer.wrap(wire).getShort(5) & 65535);
    int size = ByteBuffer.wrap(wire).getShort(2) & 65535;
    if (remove > size || size + 4 >= wire.length) throw new IllegalArgumentException("Invalid motion prefix");
    if (remove == size && kind == ReplayDetails.HCW && (wire[1] & ~7) == 0)
      return ReplayDetails.inner(wire);
    byte[] result = new byte[wire.length - remove];
    ByteBuffer.wrap(result).put(wire[0]).put((byte)((wire[1] & ~7) | kind)).putShort((short)(size - remove))
        .put(wire, 4 + remove, wire.length - 4 - remove);
    return result;
  }

  private ReplayPrecision() {}
}
