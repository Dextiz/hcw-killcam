package se.sandr.killcam;

import static se.sandr.killcam.ReplayMotion.angle;
import static se.sandr.killcam.ReplayMotion.clamp;
import static se.sandr.killcam.ReplayMotion.mix;

/** Reconstruct tile crossings once, then use the same path for models and homing shots. */
final class ReplayCrowdMotion {
  final Sample[][] frames;

  ReplayCrowdMotion(ReplayClip clip) {
    frames = new Sample[clip.crowd.frames.size()][];
    ReplayCrowd.Frame previous = null;
    for (int i = 0; i < frames.length; i++) {
      ReplayCrowd.Frame frame = clip.crowd.frames.get(i);
      if (previous != null && (frame.time <= previous.time || frame.time - previous.time > 600
          || clip.sceneAt(frame.time) != clip.sceneAt(previous.time))) previous = null;
      frames[i] = new Sample[frame.members.length];
      for (int j = 0; j < frame.members.length; j++) {
        ReplayCrowd.Member member = frame.members[j];
        int prior = previous == null ? -1 : previousIndex(previous, member);
        frames[i][j] = new Sample(frame.time, member, prior, prior < 0 ? null : frames[i - 1][prior]);
      }
      previous = frame;
    }
  }

  private static int previousIndex(ReplayCrowd.Frame frame, ReplayCrowd.Member member) {
    for (int i = 0; i < frame.members.length; i++) {
      ReplayCrowd.Member other = frame.members[i];
      if (member.key == other.key && member.model == other.model
          && Math.abs(member.actor.x - other.actor.x) <= 2 && Math.abs(member.actor.y - other.actor.y) <= 2)
        return i;
    }
    return -1;
  }

  static final class Sample {
    final int previousIndex;
    private final int time, yaw;
    private final float fineX, fineY;
    private final Tile tile;
    private Sample next;

    Sample(int time, ReplayCrowd.Member member, int previousIndex, Sample previous) {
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
