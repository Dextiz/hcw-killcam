package se.sandr.killcam;

/** One continuous occurrence of a pose, regardless of how many samples repeat it. */
final class ReplayTween {
  private static final int MAX_BLEND_MS = 600;
  final int mesh, time;
  ReplayTween next, bridge, filled;
  boolean checked;

  ReplayTween at(int now) {
    if (filled == null) return this;
    ReplayTween pose = filled;
    while (pose.next != next && pose.next.time <= now) pose = pose.next;
    return pose;
  }

  ReplayTween target() { return next != null ? next : bridge; }

  ReplayTween(int mesh, int time) {
    this.mesh = mesh;
    this.time = time;
  }

  static ReplayTween append(ReplayTween previous, int mesh, int time) {
    if (previous != null && previous.mesh == mesh) return previous;
    ReplayTween pose = new ReplayTween(mesh, time);
    if (previous != null) previous.next = pose;
    return pose;
  }

  float fraction(int now) {
    if (next == null && bridge != null && bridge.time > time) {
      int start = Math.max(time, bridge.time - 60);
      float t = ReplayMotion.clamp((now - start) / (float)(bridge.time - start), 0, 1);
      return t * t * (3 - 2 * t);
    }
    if (next == null || next.time <= time) return 0;
    int start = Math.max(time, next.time - MAX_BLEND_MS);
    return ReplayMotion.clamp((now - start) / (float)(next.time - start), 0, 1);
  }
}
