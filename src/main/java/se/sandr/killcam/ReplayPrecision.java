package se.sandr.killcam;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;

/** Optional sub-tile and animation tracks in the exact order of the filtered crowd. */
final class ReplayPrecision {
  static final String HEADER = "HCW-Actor-Motion";
  static final int MAX_SPOTS = 3;
  private static final int RAW_LIMIT = ReplayCrowd.MAX_SNAPSHOTS * ReplayCrowd.ACTOR_LIMIT * (7 + MAX_SPOTS * 6);
  private static final int PREFIX = 3;

  static final class Spot {
    final int id, frame, height;
    Spot(int id, int frame, int height) {
      this.id = id;
      this.frame = frame;
      this.height = height;
    }
  }

  static byte[] encode(ReplayClip clip, int kind, int room) {
    int count = 0;
    boolean detailed = false, dense = false;
    for (var frame : clip.crowd.frames) {
      count += frame.members.length;
      dense |= frame.members.length > 2 * ReplayCrowd.STANDARD_PER_TYPE;
      for (var member : frame.members)
        detailed |= member.actor.motion != null || member.actor.spots != null;
    }
    if (!detailed || room <= PREFIX || count > ReplayCrowd.MAX_SNAPSHOTS * ReplayCrowd.ACTOR_LIMIT) return new byte[0];
    ByteBuffer out = ByteBuffer.allocate(count * (7 + MAX_SPOTS * 6));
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

  static void read(ByteBuffer input, ReplayClip clip) throws IOException {
    if (input.remaining() < PREFIX || input.get() != clip.kind) throw new IOException("Motion category");
    int n = input.getShort() & 65535;
    if (n == 0 || n > input.remaining() || clip.crowd.frames.isEmpty()) throw new IOException("Motion length");
    Inflater decoder = new Inflater();
    try {
      decoder.setInput(input.array(), input.position(), n);
      input.position(input.position() + n);
      int count = 0;
      for (var frame : clip.crowd.frames) count += frame.members.length;
      byte[] raw = new byte[Math.min(RAW_LIMIT, count * (7 + MAX_SPOTS * 6)) + 1];
      int size = decoder.inflate(raw);
      if (!decoder.finished() || decoder.getRemaining() != 0 || size >= raw.length)
        throw new IOException("Motion overflow");
      ByteBuffer data = ByteBuffer.wrap(raw, 0, size);
      for (var frame : clip.crowd.frames) {
        for (int i = 0; i < frame.members.length; i++) {
          var member = frame.members[i];
          int flags = data.get() & 255;
          if (flags == 0) continue;
          int effects = flags >>> 3;
          if (effects > MAX_SPOTS || (flags & 6) != 0 && (flags & 1) == 0)
            throw new IOException("Motion flags");
          // Unchanged base samples share their actor. Never mutate a previous observation.
          ActorData a = new ActorData(), old = member.actor;
          a.x = old.x; a.y = old.y; a.yaw = old.yaw; a.seq = old.seq; a.frame = old.frame;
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
      if (data.hasRemaining()) throw new IOException("Trailing motion data");
    } catch (DataFormatException | BufferUnderflowException e) {
      throw new IOException("Invalid motion data", e);
    } finally {
      decoder.end();
    }
  }

  // A single death can never have category mask 7. Extended entries carry the true category at byte 4.
  static boolean present(byte[] wire) {
    return wire.length >= 7 && (wire[0] == ReplayDetails.SHARED || wire[0] == ReplayDetails.PRIVATE)
        && (wire[1] & 7) == 7;
  }

  static byte[] strip(byte[] wire) {
    if (!present(wire)) return wire;
    int remove = PREFIX + (ByteBuffer.wrap(wire).getShort(5) & 65535);
    int size = ByteBuffer.wrap(wire).getShort(2) & 65535;
    if (remove > size || size + 4 >= wire.length) throw new IllegalArgumentException("Invalid motion prefix");
    if (remove == size && wire[4] == ReplayDetails.HCW && (wire[1] & ~7) == 0)
      return ReplayDetails.inner(wire);
    byte[] result = new byte[wire.length - remove];
    ByteBuffer.wrap(result).put(wire[0]).put((byte)((wire[1] & ~7) | wire[4])).putShort((short)(size - remove))
        .put(wire, 4 + remove, wire.length - 4 - remove);
    return result;
  }

  private ReplayPrecision() {}
}
