package se.sandr.killcam;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Align only unambiguous projectile/ordinary hitsplat pairs. Never invent damage or a new shot. */
final class ReplayImpacts {
  private static final int WINDOW = 120; // six client cycles
  private final Map<Object, Integer> ends = new IdentityHashMap<>();

  private static final class Candidate {
    final Object shot;
    final int start, end, scene, npc;
    int hits;
    Candidate(Object shot, int start, int duration, int scene, int npc) {
      this.shot = shot;
      this.start = start;
      end = start + duration;
      this.scene = scene;
      this.npc = npc;
    }
  }

  // Two NPCs of the same type can trade places. Prefer the actual instance or scene key.
  static int identity(KillCamRuntime.NpcData npc) {
    return npc.index >= 0 ? 65536 + npc.index : npc.crowdKey >= 0 ? 131072 + npc.crowdKey : npc.id;
  }

  ReplayImpacts(ReplayClip clip) {
    List<Candidate> arrivals = new ArrayList<>();
    for (var frame : clip.frames) {
      var shot = frame.state.shot;
      if (shot == null || shot.id < 0) continue;
      var npc = frame.state.npc;
      if (shot.outgoing && (npc == null || Math.abs(npc.actor.x-frame.state.actor.x-shot.dx)>1
          || Math.abs(npc.actor.y-frame.state.actor.y-shot.dy)>1)) continue;
      arrivals.add(new Candidate(frame,frame.time+shot.delay,shot.duration,clip.sceneAt(frame.time),
          shot.outgoing ? identity(npc) : -1));
    }
    for (var shot : clip.crowd.shots) if (shot.target != ReplayCrowd.Shot.TILE)
      arrivals.add(new Candidate(shot,shot.time+shot.delay,shot.duration,clip.sceneAt(shot.time),
          shot.target == ReplayCrowd.Shot.LOCAL ? -1 : -2-shot.target));
    if (arrivals.isEmpty()) return;
    arrivals.sort(java.util.Comparator.comparingInt(c -> c.end));
    int first = 0;
    for (var frame : clip.frames) {
      int[] hit = frame.state.hit;
      if (hit == null) continue;
      int style = ReplayClip.hitsplatId(hit);
      if (style != ReplaySprites.BLOCK_ME && style != ReplaySprites.DAMAGE_ME) continue;
      if (ReplayClip.npcHit(hit) && frame.state.npc == null) continue;
      int target = frame.state.hitPlayer >= 0 ? -2-frame.state.hitPlayer
          : ReplayClip.npcHit(hit) ? identity(frame.state.npc) : -1;
      int scene = clip.sceneAt(frame.time);
      while (first < arrivals.size() && arrivals.get(first).end < frame.time-WINDOW) first++;
      Candidate match = null;
      int count = 0;
      for (int i=first; i<arrivals.size(); i++) {
        Candidate candidate = arrivals.get(i);
        if (candidate.end > frame.time+WINDOW) break;
        if (candidate.scene != scene || target != candidate.npc || frame.time <= candidate.start
            || frame.time-candidate.start > 5000) continue;
        count++;
        match = candidate;
        if (++candidate.hits > 1) ends.remove(candidate.shot);
      }
      if (count == 1 && match.hits == 1) ends.put(match.shot, frame.time);
    }
  }

  int duration(Object shot, int start, int original) {
    return ends.getOrDefault(shot, start + original) - start;
  }
}
