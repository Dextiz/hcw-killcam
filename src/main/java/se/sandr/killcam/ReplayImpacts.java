package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;

final class ReplayImpacts {
  private static final int WINDOW = 120;
  private ReplayImpacts() {}

  private static final long MODEL = 1L << 34, KEY_MASK = (1L << 17) - 1;

  static long identity(KillCamRuntime.NpcData npc) {
    if (npc.index < 0 && npc.crowdKey < 0) return MODEL + npc.id;
    return ((npc.index + 1L) << 17) | (npc.crowdKey + 1L);
  }

  static boolean same(long a, long b) {
    if (a == b) return true;
    if (a < 0 || b < 0 || a >= MODEL || b >= MODEL) return false;
    long indexA = a >> 17, indexB = b >> 17, keyA = a & KEY_MASK, keyB = b & KEY_MASK;
    boolean index = indexA != 0 && indexB != 0, key = keyA != 0 && keyB != 0;
    return (index || key) && (!index || indexA == indexB) && (!key || keyA == keyB);
  }

  static boolean same(KillCamRuntime.NpcData a, KillCamRuntime.NpcData b) {
    return a != null && b != null && same(identity(a), identity(b));
  }

  static long recipient(ReplayClip clip, ReplayClip.Frame frame, int until) {
    var npc = frame.state.npc;
    long id = identity(npc);
    if ((npc.index < 0) == (npc.crowdKey < 0)) return id;
    int scene = clip.sceneAt(frame.time);
    for (int i = clip.frameAt(frame.time) + 1; i < clip.frames.size(); i++) {
      var next = clip.frames.get(i);
      if (next.time > until || !next.state.visible || clip.sceneAt(next.time) != scene
          || !same(npc, next.state.npc)) break;
      long other = identity(next.state.npc);
      if (other != id) return other;
    }
    return id;
  }

  static void align(ReplayClip clip, ReplayFlightIndex shots) {
    List<ReplayFlightIndex.Event> arrivals = new ArrayList<>();
    for (var event : shots.all) {
      event.impactCount = event.alignedDuration = 0;
      if (event.kind == ReplayFlightIndex.Kind.RECORDED && event.to != ReplayFlightIndex.NONE)
        arrivals.add(event);
    }
    if (arrivals.isEmpty()) return;
    arrivals.sort(java.util.Comparator.comparingInt(ReplayFlightIndex.Event::end));
    int first = 0;
    for (var frame : clip.frames) {
      int[] hit = frame.state.hit;
      if (hit == null) continue;
      int style = ReplayClip.hitsplatId(hit);
      if (style != ReplaySprites.BLOCK_ME && style != ReplaySprites.DAMAGE_ME) continue;
      if (ReplayClip.npcHit(hit) && frame.state.npc == null) continue;
      long target = frame.state.hitPlayer >= 0 ? ReplayFlightIndex.memberRef(frame.state.hitPlayer)
          : ReplayClip.npcHit(hit) ? identity(frame.state.npc) : -1;
      int scene = clip.sceneAt(frame.time);
      while (first < arrivals.size() && arrivals.get(first).end() < frame.time-WINDOW) first++;
      ReplayFlightIndex.Event match = null;
      int count = 0;
      for (int i=first; i<arrivals.size(); i++) {
        var candidate = arrivals.get(i);
        if (candidate.end() > frame.time+WINDOW) break;
        if (candidate.scene != scene || !same(target, candidate.to) || frame.time <= candidate.start
            || frame.time-candidate.start > 5000) continue;
        count++;
        match = candidate;
        if (++candidate.impactCount > 1) candidate.alignedDuration = 0;
      }
      if (count == 1 && match.impactCount == 1) match.alignedDuration = frame.time - match.start;
    }
  }

}
