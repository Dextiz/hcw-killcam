package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import se.sandr.killcam.ReplayMotion.Flight;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.PovTrack.Row;
import static se.sandr.killcam.PovProjectiles.*;

final class ReplayFlightIndex {
  static final int NONE = Integer.MIN_VALUE, LOCAL = -1;
  static int memberRef(int key) { return -2 - key; }
  static int memberKey(long ref) { return ref < LOCAL && ref != NONE ? -2 - (int)ref : -1; }

  enum Kind { RECORDED, MEASURED, CAST, BOW }

  @lombok.RequiredArgsConstructor
  static final class Geometry {
    final ActorData anchor;
    final int time, fromX, fromY, toX, toY;
    final boolean hand;
  }

  @lombok.RequiredArgsConstructor
  static final class Event {
    final Kind kind;
    private final Object wire;
    final List<Row> trace;
    final Geometry geometry;
    final int effect, scene, start, launch;
    final long from, to;
    final int backup, impactHeight, nominalDuration;
    boolean invalid;
    int impactCount, alignedDuration;

    static Event base(ReplayClip clip, ReplayClip.Frame frame) {
      var state = frame.state;
      var shot = state.shot;
      var npc = state.npc;
      boolean target = npc != null && state.actor != null && Math.abs(npc.actor.x - state.actor.x - shot.dx) <= 1
          && Math.abs(npc.actor.y - state.actor.y - shot.dy) <= 1;
      long ref = target ? ReplayImpacts.recipient(clip, frame, frame.time + shot.delay + shot.duration) : NONE;
      Geometry geometry = new Geometry(state.actor, frame.time, shot.outgoing ? 0 : shot.dx,
          shot.outgoing ? 0 : shot.dy, shot.outgoing ? shot.dx : 0, shot.outgoing ? shot.dy : 0, shot.outgoing);
      return new Event(Kind.RECORDED, frame, null, geometry, shot.id, clip.sceneAt(frame.time),
          frame.time + shot.delay, frame.time + shot.delay,
          shot.outgoing ? LOCAL : ref, shot.outgoing ? ref : LOCAL,
          shot.outgoing && target && npc.crowdKey >= 0 ? memberRef(npc.crowdKey) : NONE,
          0, shot.duration);
    }

    static Event crowd(ReplayClip clip, ReplayCrowd.Shot shot, Kind kind) {
      int from = NONE;
      if (shot.target >= 0 && !shot.npcShot && !clip.frames.isEmpty()) {
        var state = clip.frames.get(clip.frameAt(shot.time)).state;
        if (state.visible && state.actor.x == shot.fromX && state.actor.y == shot.fromY) from = LOCAL;
      }
      int to = shot.target == ReplayCrowd.Shot.LOCAL ? LOCAL : shot.target >= 0 ? memberRef(shot.target) : NONE;
      return new Event(kind, shot, null, new Geometry(null, shot.time,
          shot.fromX, shot.fromY, shot.toX, shot.toY, false), shot.effect, clip.sceneAt(shot.time),
          shot.time + shot.delay, shot.time + shot.delay, from, to, NONE, 0, shot.duration);
    }

    static Event measured(int scene, Row first) {
      var event = new Event(Kind.MEASURED, null, new ArrayList<>(), null, first.v[EFFECT], scene,
          first.t, first.t - first.v[AGE] * CYCLE, NONE, NONE, NONE, 0, 0);
      event.trace.add(first);
      return event;
    }

    static Event cast(ReplayClip clip, int start, int end, int effect, long npc, int member, int height) {
      ActorData actor = clip.frames.get(clip.frameAt(start)).state.actor;
      return new Event(Kind.CAST, null, null, new Geometry(actor, Math.max(0, start), 0, 0, 0, 0, true),
          effect, clip.sceneAt(start),
          start, start, NONE, member >= 0 ? memberRef(member) : npc, NONE, height, end - start);
    }

    Event echo(int end) {
      return new Event(kind, wire, trace, geometry, effect, scene, start, launch, from, to, backup,
          impactHeight, end - start);
    }

    Row first() { return trace.get(0); }
    Row last() { return trace.get(trace.size() - 1); }

    void append(int scene, Row row) {
      Row before = last();
      if (this.scene != scene || effect != row.v[EFFECT] || row.v[AGE] <= before.v[AGE]
          || row.v[AGE] - before.v[AGE] > 8 || row.t - before.t > 180) {
        invalid = true;
        return;
      }
      if (before.t == row.t) trace.set(trace.size() - 1, row);
      else trace.add(row);
    }

    boolean complete(ReplayClip clip) {
      return (first().v[AGE] <= 2 || start <= clip.availableFrom + 40)
          && (last().v[LIFE] - last().v[AGE] <= 2 || end() >= clip.duration - 40);
    }

    Object identity() { return wire; }
    ReplayCrowd.Shot crowd() { return wire instanceof ReplayCrowd.Shot ? (ReplayCrowd.Shot) wire : null; }
    int duration() { return trace == null ? nominalDuration : last().t - start; }
    int end() { return start + duration(); }
    int assetDuration() { return trace == null ? nominalDuration : last().v[LIFE] * CYCLE; }
    int playDuration() { return alignedDuration > 0 ? alignedDuration : duration(); }
    boolean overlaps(int duration) { return end() > 0 && start <= duration; }
    boolean outgoing() { return to != LOCAL; }
    int member() { return memberKey(to); }
    long npc() { return to >= 0 ? to : -1; }
    boolean sameRelease(int scene, int release) {
      return this.scene == scene && outgoing() && ReplayCasts.sameRelease(start, duration(), release);
    }
  }

  final List<Event> all = new ArrayList<>();
  private final Map<Integer, List<Event>> byEffect = new HashMap<>();

  ReplayFlightIndex(ReplayClip clip) {
    for (var frame : clip.frames)
      if (frame.state.shot != null && frame.state.shot.id >= 0) add(Event.base(clip, frame));
    for (var shot : clip.crowd.shots) add(Event.crowd(clip, shot, Kind.RECORDED));
  }

  private void add(Event event) {
    all.add(event);
    byEffect.computeIfAbsent(event.effect, key -> new ArrayList<>()).add(event);
  }

  List<Event> effect(int id) { return byEffect.getOrDefault(id, List.of()); }

  static void mergeMeasured(ReplayClip clip, Event event, Flight nativeFlight,
      List<Flight> flights, boolean[] used) {
    boolean complete = event.complete(clip);
    int launch = event.launch, length = event.assetDuration();
    int match = -1;
    double best = Double.POSITIVE_INFINITY;
    for (int i = 0; i < used.length; i++) {
      Flight old = flights.get(i);
      if ((used[i] && complete) || old.scene != event.scene || old.spot != event.effect) continue;
      int dt = Math.abs(old.start - launch);
      if (old.inferredCast()) {
        if (!complete || !ReplayCasts.sameRelease(launch, length, old.start)
            || Math.abs(old.start + old.duration - launch - length) > 180) continue;
        float[] end = old.at(old.duration), observed = nativeFlight.at(nativeFlight.duration);
        if (Math.hypot(end[0] - observed[0], end[1] - observed[1]) > 1.25) continue;
      } else if (dt > 140 || Math.abs(old.duration - length) > 180) continue;
      int mid = nativeFlight.start + nativeFlight.duration / 2;
      float[] a = old.at(mid - old.start), b = nativeFlight.at(mid - nativeFlight.start);
      double distance = Math.hypot(a[0] - b[0], a[1] - b[1]);
      if (distance > 3 && !old.inferredCast()) continue;
      double score = dt + Math.abs(old.duration - length) * .25 + 40 * distance;
      if (score < best) {
        best = score;
        match = i;
      }
    }
    if (match < 0) flights.add(nativeFlight);
    else if (complete) {
      used[match] = true;
      flights.set(match, nativeFlight);
    }
  }
}
