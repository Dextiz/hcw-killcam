package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayArena.Impact;
import se.sandr.killcam.ReplayCrowd.Shot;

/** Normalize recorded and recovered flights once, without changing the saved wire format. */
final class ReplayFlightIndex {
  static final int NONE = Integer.MIN_VALUE, LOCAL = -1;
  static int memberRef(int key) { return -2 - key; }
  static int memberKey(int ref) { return ref < LOCAL && ref != NONE ? -2 - ref : -1; }

  @lombok.RequiredArgsConstructor
  static final class Event {
    final Object wire;
    final ActorData anchor;
    final int time, effect, scene, start, end, from, to, backup, fromX, fromY, toX, toY, impactHeight;
    final boolean outgoing, hand;
    int impactCount, aligned;

    int duration() { return end - start; }
    int playDuration() { return aligned > 0 ? aligned : duration(); }
    int member() { return memberKey(to); }
    int npc() { return to >= 0 ? to : -1; }
    boolean overlaps(int duration) { return end > 0 && start <= duration; }
    boolean recovered() { return wire == null; }
    boolean matches(int scene, int effect, int release) {
      return !recovered() && this.scene == scene && this.effect == effect && outgoing
          && ReplayCasts.sameRelease(start, duration(), release);
    }

    static Event base(ReplayClip clip, ReplayClip.Frame frame) {
      var state = frame.state;
      var shot = state.shot;
      var npc = state.npc;
      boolean target = npc != null && Math.abs(npc.actor.x - state.actor.x - shot.dx) <= 1
          && Math.abs(npc.actor.y - state.actor.y - shot.dy) <= 1;
      int ref = target ? ReplayImpacts.identity(npc) : NONE;
      int start = frame.time + shot.delay;
      return new Event(frame, state.actor, frame.time, shot.id, clip.sceneAt(frame.time), start, start + shot.duration,
          shot.outgoing ? LOCAL : ref, shot.outgoing ? ref : LOCAL,
          shot.outgoing && target && npc.crowdKey >= 0 ? memberRef(npc.crowdKey) : NONE,
          shot.outgoing ? 0 : shot.dx, shot.outgoing ? 0 : shot.dy,
          shot.outgoing ? shot.dx : 0, shot.outgoing ? shot.dy : 0, 0, shot.outgoing, shot.outgoing);
    }

    static Event crowd(ReplayClip clip, Shot shot) {
      var state = clip.frames.isEmpty() ? null : clip.frames.get(clip.frameAt(shot.time)).state;
      boolean caster = shot.target >= 0 && !shot.npcShot && state != null && state.visible
          && state.actor.x == shot.fromX && state.actor.y == shot.fromY;
      int target = shot.target == Shot.LOCAL ? LOCAL : shot.target >= 0 ? memberRef(shot.target) : NONE;
      int start = shot.time + shot.delay;
      return new Event(shot, null, shot.time, shot.effect, clip.sceneAt(shot.time), start, start + shot.duration,
          caster ? LOCAL : NONE, target, NONE, shot.fromX, shot.fromY, shot.toX, shot.toY, 0, target != LOCAL, false);
    }

    static Event cast(ReplayClip clip, int start, int end, Impact cast, int npc, int member, int height) {
      return new Event(null, clip.frames.get(clip.frameAt(start)).state.actor, Math.max(0, start),
          ReplayCasts.travel(cast.id), clip.sceneAt(start), start, end, NONE,
          member >= 0 ? memberRef(member) : npc, NONE, 0, 0, 0, 0, height, true, true);
    }

    Event echo(int end) {
      return new Event(wire, anchor, time, effect, scene, start, end, from, to, backup,
          fromX, fromY, toX, toY, impactHeight, outgoing, hand);
    }
  }

  final List<Event> events = new ArrayList<>();
  ReplayFlightIndex(ReplayClip clip) {
    for (var frame : clip.frames)
      if (frame.state.shot != null && frame.state.shot.id >= 0) events.add(Event.base(clip, frame));
    for (var shot : clip.crowd.shots) events.add(Event.crowd(clip, shot));
  }

  boolean recorded(int scene, int effect, int release) {
    for (var event : events)
      if (event.matches(scene, effect, release)) return true;
    return false;
  }
}
