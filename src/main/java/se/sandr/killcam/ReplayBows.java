package se.sandr.killcam;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.gameval.AnimationID;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.ReplayCrowd.Frame;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayCrowd.Shot;
import se.sandr.killcam.ReplayPrecision.Spot;

final class ReplayBows {
  private static final int MAX_GAP = 180, RELEASE = 5, TOLERANCE = 10;
  final List<ReplayFlightIndex.Event> inferred = new ArrayList<>();
  private final Map<Shot, Spot> releases = new IdentityHashMap<>();
  private final Map<Spot, Integer> ends = new IdentityHashMap<>();

  ReplayBows(ReplayClip clip, List<ReplayFlightIndex.Event> observations) {
    this(clip, observations, new ReplayFlightIndex(clip));
  }

  ReplayBows(ReplayClip clip, List<ReplayFlightIndex.Event> observations, ReplayFlightIndex shots) {
    var frames = clip.crowd.frames;
    for (int i = 0; i + 1 < frames.size(); i++) {
      var last = frames.get(i);
      var next = frames.get(i + 1);
      if (next.time <= last.time
          || next.time - last.time > MAX_GAP
          || clip.sceneAt(last.time) != clip.sceneAt(next.time)) continue;
      for (Member archer : last.members) {
        ActorData a = archer.actor;
        if (archer.model >= 0 || a.seq != AnimationID.HUMAN_BOW || a.spots == null) continue;
        for (Spot held : a.spots) {
          if (held.frame != RELEASE) continue;
          int effect = ReplayLaunch.singleArrow(held.id);
          if (effect < 0) continue;
          Member after = member(next, archer.key);
          if (after == null || !stationary(archer, after) || hasArrow(after, held.id, 0)) continue;
          boolean recorded = false;
          for (var event : shots.effect(effect)) {
            if (Math.abs(event.start - next.time) > 450) continue;
            Shot shot = event.crowd();
            if (shot == null) {
              recorded = true;
              continue;
            }
            if (event.scene != clip.sceneAt(last.time)) continue;
            recorded = true;
            if (shot.fromX == a.x
                && shot.fromY == a.y
                && !shot.npcShot
                && event.start >= last.time
                && event.start <= next.time + 80
                && faces(a, shot.toX, shot.toY)
                && !stacked(clip, last, archer)) {
              releases.put(shot, held);
              ends.put(held, event.start);
            }
          }
          int observedRelease = -1;
          for (var path : observations) {
            if (path.effect != effect
                || path.scene != clip.sceneAt(last.time)
                || Math.abs(path.launch - next.time) > 450) continue;
            recorded = true;
            var first = path.first();
            if (first.t < last.time
                || first.t >= next.time
                || !path.complete(clip)
                || stacked(clip, last, archer)) continue;
            var local = clip.frames.get(clip.frameAt(first.t)).state.actor;
            float dx = centerX(local) + first.v[PovProjectiles.X] / 128f - centerX(a);
            float dy = centerY(local) + first.v[PovProjectiles.Y] / 128f - centerY(a);
            if (Math.hypot(dx, dy) <= .8 && aligned(a.yaw, first.v[PovProjectiles.YAW]))
              observedRelease = observedRelease == -1 ? first.t : -2;
          }
          if (observedRelease >= 0) ends.put(held, observedRelease);
          if (recorded
              || clip.publicTrack
              || clip.fromRelay
              || clip.frames.isEmpty()
              || inferred.size() + clip.crowd.shots.size() >= ReplayCrowd.MAX_SHOTS) continue;
          Member target = confirmed(clip, i, archer, held);
          if (target == null) continue;
          ActorData b = target.actor;
          int distance = Math.max(Math.abs(a.x - b.x), Math.abs(a.y - b.y));
          Shot arrow =
              new Shot(next.time, effect, 0, (distance + 1) * 100, a.x, a.y, b.x, b.y)
                  .tracking(target.key);
          inferred.add(ReplayFlightIndex.Event.crowd(clip, arrow, ReplayFlightIndex.Kind.BOW));
          releases.put(arrow, held);
        }
      }
    }
  }

  private static Member confirmed(ReplayClip clip, int index, Member archer, Spot held) {
    var frames = clip.crowd.frames;
    Member target = null;
    for (int j = index + 1; j >= 0 && j >= index - 4; j--) {
      Frame frame = frames.get(j);
      if (j <= index
          && (frames.get(j + 1).time - frame.time > MAX_GAP
              || clip.sceneAt(frame.time) != clip.sceneAt(frames.get(index).time))) return null;
      Member source = member(frame, archer.key);
      if (source == null || !stationary(archer, source) || stacked(clip, frame, source))
        return null;
      Member only = target(clip, frame, source);
      if (only == null || target != null && !stationary(target, only)) return null;
      target = only;
      if (j > index) continue;
      if (source.actor.seq != AnimationID.HUMAN_BOW || !hasArrow(source, held.id, RELEASE - 1))
        return null;
      if (j < index && !hasArrow(source, held.id, RELEASE)) return target;
    }
    return null;
  }

  private static boolean hasArrow(Member m, int id, int minFrame) {
    if (m.actor.spots != null)
      for (var spot : m.actor.spots)
        if (spot.id == id && spot.frame >= minFrame && spot.frame <= RELEASE) return true;
    return false;
  }

  private static boolean stationary(Member a, Member b) {
    return a.key == b.key
        && a.model == b.model
        && a.actor.x == b.actor.x
        && a.actor.y == b.actor.y
        && (a.actor.motion == null && b.actor.motion == null
            || a.actor.motion != null
                && b.actor.motion != null
                && a.actor.motion.x == b.actor.motion.x
                && a.actor.motion.y == b.actor.motion.y);
  }

  private static boolean stacked(ReplayClip clip, Frame frame, Member source) {
    if (clip.frames.isEmpty()) return true;
    var state = clip.frames.get(clip.frameAt(frame.time)).state;
    if (!state.visible
        || sameTile(state.actor, source.actor)
        || state.npc != null && sameTile(state.npc.actor, source.actor)) return true;
    for (var m : frame.members) if (m != source && sameTile(m.actor, source.actor)) return true;
    return false;
  }

  private static boolean sameTile(ActorData a, ActorData b) {
    return a.x == b.x && a.y == b.y;
  }

  private static Member member(Frame frame, int key) {
    for (var m : frame.members) if (m.key == key) return m;
    return null;
  }

  private static Member target(ReplayClip clip, Frame frame, Member source) {
    var state = clip.frames.get(clip.frameAt(frame.time)).state;
    ActorData a = source.actor;
    if (faces(a, state.actor)) return null;
    if (state.npc != null && faces(a, state.npc.actor)) return null;
    Member only = null;
    int npcs = 0, players = 0;
    for (var m : frame.members) {
      if (m.model < 0) players++;
      else npcs++;
      if (players >= ReplayCrowd.PLAYER_LIMIT || npcs >= ReplayCrowd.NPC_LIMIT) return null;
      if (m == source || !faces(a, m.actor)) continue;
      if (only != null || m.model < 0 || !faces(m.actor, a)) return null;
      only = m;
    }
    return only;
  }

  private static float centerX(ActorData a) {
    return a.motion == null ? a.x : a.preciseX() - .5f;
  }

  private static float centerY(ActorData a) {
    return a.motion == null ? a.y : a.preciseY() - .5f;
  }

  private static boolean faces(ActorData actor, ActorData candidate) {
    return faces(actor, centerX(candidate), centerY(candidate));
  }

  private static boolean faces(ActorData actor, float x, float y) {
    float dx = x - centerX(actor), dy = y - centerY(actor);
    if ((dx == 0 && dy == 0) || Math.max(Math.abs(dx), Math.abs(dy)) > 10) return false;
    int direction = (int) Math.round(Math.atan2(-dx, -dy) / ReplayMotion.ANGLE);
    return aligned(actor.yaw, direction);
  }

  private static boolean aligned(int yaw, int direction) {
    return Math.abs(((yaw - direction + 1024) & 2047) - 1024) <= TOLERANCE;
  }

  boolean released(Spot spot, int time) {
    Integer end = ends.get(spot);
    return end != null && time >= end;
  }

  int[] anchor(
      Shot shot, ReplayArenaPlayback arena, Map<Integer, ReplayMesh> meshes, ReplayMesh flying) {
    Spot drawn = releases.get(shot);
    if (drawn == null || flying == null) return null;
    ReplayMesh held = arena.actorEffect(drawn, meshes);
    if (held == null || held.vertices.length == 0 || flying.vertices.length == 0) return null;
    int height = drawn.height + Math.round(center(flying, 1) - center(held, 1));
    int offset = Math.round(center(flying, 2) - center(held, 2));
    return height > 0 && height <= 256 && offset >= 0 && offset <= 96
        ? new int[] {height, offset}
        : null;
  }

  private static float center(ReplayMesh mesh, int axis) {
    float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
    for (int j = axis; j < mesh.vertices.length; j += 3) {
      min = Math.min(min, mesh.vertices[j]);
      max = Math.max(max, mesh.vertices[j]);
    }
    return (min + max) / 2;
  }
}
