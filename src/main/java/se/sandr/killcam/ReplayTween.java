package se.sandr.killcam;

import se.sandr.killcam.KillCamRuntime.ActorData;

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

  static ReplayTween link(ReplayTween previous, ActorData a, ActorData b, int mesh, int time, boolean alive) {
    if (previous != null && a != null) {
      if (sameSequences(a, b)) return append(previous, mesh, time);
      if (alive && crossfade(a, b)) return previous.bridge = append(null, mesh, time);
    }
    return append(null, mesh, time);
  }

  static boolean nearby(ActorData a, ActorData b) {
    return Math.abs(a.x - b.x) <= 2 && Math.abs(a.y - b.y) <= 2;
  }

  static boolean sameSequences(ActorData a, ActorData b) {
    if (a.seq != b.seq) return false;
    if (a.motion == null || b.motion == null) return a.motion == b.motion;
    return a.motion.action == b.motion.action && a.motion.movement == b.motion.movement;
  }

  private static boolean crossfade(ActorData a, ActorData b) {
    if (a.seq == 836 || b.seq == 836 || b.seq < 0) return false;
    return b.motion != null ? !b.motion.action : b.seq == 808 || b.seq == 813 || b.seq == 819
        || b.seq == 824 || b.seq >= 1205 && b.seq <= 1210;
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
