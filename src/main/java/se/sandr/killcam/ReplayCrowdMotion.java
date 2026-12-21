package se.sandr.killcam;

import se.sandr.killcam.ReplayCrowd.Frame;
import se.sandr.killcam.ReplayCrowd.Member;
import static se.sandr.killcam.ReplayMotion.angle;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

/** Reconstruct tile crossings once, then use the same path for models and homing shots. */
final class ReplayCrowdMotion {
  final Sample[][] frames;
  private final byte[][] slots;

  ReplayCrowdMotion(ReplayClip clip) {
    frames = new Sample[clip.crowd.frames.size()][];
    slots = new byte[frames.length][];
    Frame previous = null;
    for (int i = 0; i < frames.length; i++) {
      Frame frame = clip.crowd.frames.get(i);
      if (previous != null && (frame.time <= previous.time || frame.time - previous.time > 600
          || clip.sceneAt(frame.time) != clip.sceneAt(previous.time))) previous = null;
      frames[i] = new Sample[frame.members.length];
      // Dense replays normally have compact actor keys. Never size this table by an external key.
      if (frame.members.length > 2 * ReplayCrowd.STANDARD_PER_TYPE) slots[i] = new byte[128];
      for (int j = 0; j < frame.members.length; j++) {
        Member member = frame.members[j];
        if (slots[i] != null && member.key >= 0 && member.key < slots[i].length)
          slots[i][member.key] = (byte) (j + 1);
        int prior = previous == null ? -1 : memberIndex(i - 1, previous, member.key);
        if (prior >= 0) {
          var other = previous.members[prior];
          if (member.model != other.model || Math.abs(member.actor.x - other.actor.x) > 2
              || Math.abs(member.actor.y - other.actor.y) > 2) prior = -1;
        }
        frames[i][j] = new Sample(frame.time, member, prior, prior < 0 ? null : frames[i - 1][prior]);
      }
      previous = frame;
    }
  }

  int memberIndex(int index, Frame frame, int key) {
    byte[] row = slots[index];
    if (row != null && key >= 0 && key < row.length) return row[key] - 1;
    for (int i = 0; i < frame.members.length; i++)
      if (frame.members[i].key == key) return i;
    return -1;
  }

  static final class Sample {
    final int previousIndex;
    private final int time, yaw;
    private final float fineX, fineY;
    private final Tile tile;
    private Sample next;

    Sample(int time, Member member, int previousIndex, Sample previous) {
      this.time = time;
      this.previousIndex = previousIndex;
      yaw = member.actor.yaw;
      fineX = member.actor.motion == null ? Float.NaN : member.actor.preciseX() - .5f;
      fineY = member.actor.motion == null ? Float.NaN : member.actor.preciseY() - .5f;
      if (previous != null) previous.next = this;
      Tile last = previous == null ? null : previous.tile;
      int x = member.actor.x, y = member.actor.y;
      if (last != null && last.x == x && last.y == y) {
        tile = last;
        tile.end = time;
      } else {
        tile = new Tile(x, y, time, last);
      }
    }

    float yaw(int now) {
      return next == null ? yaw : angle(yaw, next.yaw, clamp((now - time) / (float)(next.time - time), 0, 1));
    }

    private float coordinate(int now, boolean horizontal) {
      if (Float.isNaN(fineX)) return tile.coordinate(now, horizontal);
      float pos = horizontal ? fineX : fineY;
      if (next == null || Float.isNaN(next.fineX) || next.time - time > 300
          || Math.abs(next.fineX - fineX) > 1.5f || Math.abs(next.fineY - fineY) > 1.5f) return pos;
      float t = clamp((now - time) / (float)(next.time - time), 0, 1);
      return mix(pos, horizontal ? next.fineX : next.fineY, t);
    }

    float x(int now) { return coordinate(now, true); }
    float y(int now) { return coordinate(now, false); }
  }

  private static final class Tile {
    final int x, y, start;
    int end;
    final Tile previous;
    Tile next;

    Tile(int x, int y, int time, Tile previous) {
      this.x = x;
      this.y = y;
      start = end = time;
      this.previous = previous;
      if (previous != null) previous.next = this;
    }

    // Center a short run of equal tile readings. Extend each side by at most
    // one observation, so a long stationary interval stays stationary.
    int edge() { return Math.min(ReplayCrowd.SAMPLE_MS, (end - start) / 2); }

    float coordinate(int now, boolean horizontal) {
      Tile from = this, to = this;
      if (now < start + edge() && previous != null) from = previous;
      else if (now > end - edge() && next != null) to = next;
      else return horizontal ? x : y;
      int a = from.end - from.edge(), b = to.start + to.edge();
      float t = clamp((now - a) / (float)(b - a), 0, 1);
      return horizontal ? mix(from.x, to.x, t) : mix(from.y, to.y, t);
    }
  }
}
