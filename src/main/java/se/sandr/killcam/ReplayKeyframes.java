package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Resolve short, forward-only gaps against the cache after all recorded poses have priority. */
final class ReplayKeyframes {
  private static final int LIMIT = 96;
  private final List<Gap> gaps = new ArrayList<>();
  private final List<CacheRequest.Pose> extra = new ArrayList<>();
  private final Map<List<Integer>, CacheRequest.Pose> known = new HashMap<>();

  private static List<Integer> key(CacheRequest.Pose p, int frame) {
    return List.of(p.look, p.npc, p.seq, frame, p.movement, p.movementFrame, p.action ? 1 : 0);
  }

  void collect(CacheRequest request, ReplayTween[] primary, ReplayTween[][] crowd) {
    gaps.clear();
    known.clear();
    extra.clear();
    Map<Integer, CacheRequest.Pose> poses = new HashMap<>();
    for (var p : request.poses) {
      // The legacy main track is already advanced by the client's AnimationController.
      if (!p.observed && p.id < ReplayScene.CROWD_MESH_START) continue;
      poses.put(p.id, p);
      known.putIfAbsent(key(p, p.frame), p);
    }
    for (ReplayTween pose : primary) add(pose, poses);
    for (ReplayTween[] row : crowd) for (ReplayTween pose : row) add(pose, poses);
    if (!extra.isEmpty()) {
      int n = request.poses.length;
      request.poses = java.util.Arrays.copyOf(request.poses, n + extra.size());
      for (int i = 0; i < extra.size(); i++) request.poses[n + i] = extra.get(i);
    }
    known.clear();
    extra.clear();
  }

  private void add(ReplayTween pose, Map<Integer, CacheRequest.Pose> poses) {
    if (pose == null || pose.next == null || pose.checked) return;
    pose.checked = true;
    int duration = pose.next.time - pose.time;
    if (duration < 30 || duration > 600) return;
    var a = poses.get(pose.mesh);
    var b = poses.get(pose.next.mesh);
    if (a == null || b == null || a.seq < 0 || a.seq != b.seq || a.action != b.action
        || a.look != b.look || a.npc != b.npc || a.movement != b.movement) return;
    int steps = b.frame - a.frame;
    if (steps < 2 || steps > 6 || steps * 10 > duration) return;
    var segment = new CacheRequest.Pose[steps];
    segment[0] = a;
    for (int i = 1; i < steps; i++) {
      int frame = a.frame + i;
      List<Integer> key = key(a, frame);
      var p = known.get(key);
      if (p == null) {
        if (extra.size() >= LIMIT) return;
        p = new CacheRequest.Pose();
        p.id = ReplayMeshId.KEYFRAME.key(extra.size());
        p.look = a.look;
        p.npc = a.npc;
        p.seq = a.seq;
        p.frame = frame;
        p.observed = a.observed;
        p.action = a.action;
        p.movement = a.movement;
        p.movementFrame = a.movementFrame;
        known.put(key, p);
        extra.add(p);
      }
      segment[i] = p;
    }
    gaps.add(new Gap(pose, segment));
  }

  void resolve(Map<Integer, ReplayMesh> meshes) {
    for (Gap gap : gaps) gap.resolve(meshes);
    gaps.clear();
  }

  private static final class Gap {
    final ReplayTween start;
    final CacheRequest.Pose[] segment;
    Gap(ReplayTween start, CacheRequest.Pose[] segment) {
      this.start = start;
      this.segment = segment;
    }

    void resolve(Map<Integer, ReplayMesh> meshes) {
      ReplayMesh base = meshes.get(start.mesh);
      if (base == null || !base.compatible(meshes.get(start.next.mesh))) return;
      int total = 0;
      for (var p : segment) {
        if (!base.compatible(meshes.get(p.id))) return;
        total += p.cycles;
      }
      // Normalize native frame lengths to the two observed timestamps, without shifting a hit.
      ReplayTween current = new ReplayTween(start.mesh, start.time);
      ReplayTween first = current;
      int elapsed = 0;
      for (int i = 1; i < segment.length; i++) {
        elapsed += segment[i - 1].cycles;
        int time = start.time + Math.round((start.next.time - start.time) * (elapsed / (float)total));
        if (time <= current.time || time >= start.next.time) return;
        current.next = new ReplayTween(segment[i].id, time);
        current = current.next;
      }
      current.next = start.next;
      start.filled = first;
    }
  }
}
