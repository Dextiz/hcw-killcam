package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import se.sandr.killcam.ReplayFlightIndex.Event;

/** Align only unambiguous projectile/ordinary hitsplat pairs. Never invent damage or a new shot. */
final class ReplayImpacts {
  private static final int WINDOW = 120; // six client cycles
  // Two NPCs of the same type can trade places. Prefer the actual instance or scene key.
  static int identity(KillCamRuntime.NpcData npc) {
    return npc.index >= 0 ? 65536 + npc.index : npc.crowdKey >= 0 ? 131072 + npc.crowdKey : npc.id;
  }

  static void align(ReplayClip clip, List<Event> events) {
    List<Event> arrivals = new ArrayList<>();
    for (Event event : events) {
      event.aligned = event.impactCount = 0;
      if (!event.recovered() && event.to != ReplayFlightIndex.NONE) arrivals.add(event);
    }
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
      Event match = null;
      int count = 0;
      for (int i=first; i<arrivals.size(); i++) {
        Event candidate = arrivals.get(i);
        if (candidate.end > frame.time+WINDOW) break;
        if (candidate.scene != scene || target != candidate.to || frame.time <= candidate.start
            || frame.time-candidate.start > 5000) continue;
        count++;
        match = candidate;
        if (++candidate.impactCount > 1) candidate.aligned = 0;
      }
      if (count == 1 && match.impactCount == 1) match.aligned = frame.time - match.start;
    }
  }

}
