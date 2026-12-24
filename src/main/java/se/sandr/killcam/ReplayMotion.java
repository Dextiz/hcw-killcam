package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.ReplayClip.Frame;
import se.sandr.killcam.ReplayClip.Location;
import se.sandr.killcam.ReplayFlightIndex.Event;
import static se.sandr.killcam.ReplayFlightIndex.*;

final class ReplayMotion {
  static final int EFFECT_STEP = 20;
  static final float ANGLE = (float) Math.PI / 1024;
  private final List<Step> steps = new ArrayList<>();
  private final ReplayClip clip;
  private final boolean npc;

  private static final class Step {
    final ActorData from, to;
    final int crossing, gait;
    int start, end, phase;

    Step(ActorData from, ActorData to, int crossing, int start, int end, int gait) {
      this.from = from;
      this.to = to;
      this.crossing = crossing;
      this.start = start;
      this.end = end;
      this.gait = gait;
    }
  }

  ReplayMotion(ReplayClip clip, boolean npc) {
    this.clip = clip;
    this.npc = npc;
    Frame previous = null;
    int since = 0;
    Step last = null;
    for (int i = 0; i < clip.frames.size(); i++) {
      Frame next = clip.frames.get(i);
      if (i + 1 < clip.frames.size() && clip.frames.get(i + 1).time == next.time) continue;
      Frame a = previous;
      previous = next;
      if (a == null) continue;
      ActorData from = null, to = null;
      boolean alive = false;
      if (a.state.visible && next.state.visible && clip.sceneAt(a.time) == clip.sceneAt(next.time)) {
        if (npc) {
          NpcData first = a.state.npc, second = next.state.npc;
          if (first != null && second != null && first.id == second.id && first.hp != 0
              && ReplayImpacts.identity(first) == ReplayImpacts.identity(second)) {
            from = first.actor;
            to = second.actor;
            alive = second.hp != 0;
          }
        } else if (a.state.hp > 0) {
          from = a.state.actor;
          to = next.state.actor;
          alive = next.state.hp > 0;
        }
      }
      if (from != null && from.motion == null && to.motion == null) {
        int tiles = Math.max(Math.abs(from.x - to.x), Math.abs(from.y - to.y));
        if (tiles == 0 && alive) continue;
        if (tiles >= 1 && tiles <= 2 && next.time - a.time <= 700) {
          int crossing = next.time - Math.min(10, (next.time - a.time) / 2);
          boolean running = tiles == 2 || (!npc && (from.seq == 824 || to.seq == 824));
          int half = (running ? 160 : 300) * tiles;
          Step step = new Step(from, to, crossing, Math.max(since, crossing - half),
              alive ? Math.min(clip.duration, crossing + half) : next.time, running ? 2 : 1);
          if (last != null && last.end >= step.start) {
            int middle = (last.crossing + step.crossing) / 2;
            last.end = middle;
            step.start = middle;
          }
          steps.add(step);
          last = step;
          if (alive) continue;
        }
      }
      if (last != null) last.end = Math.min(last.end, next.time);
      last = null;
      since = next.time;
    }
    last = null;
    for (Step step : steps) {
      step.phase = last != null && last.end == step.start && last.gait == step.gait
          ? last.phase : step.start;
      last = step;
    }
  }

  void addPoseTimes(Set<Integer> times) {
    for (Step step : steps) {
      times.add(step.start);
      times.add(step.end);
    }
  }

  private Step step(int time) {
    int lo = 0, hi = steps.size();
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      if (steps.get(mid).start <= time) lo = mid + 1;
      else hi = mid;
    }
    if (lo == 0) return null;
    Step step = steps.get(lo - 1);
    return time < step.end ? step : null;
  }

  void gait(CacheRequest.Pose pose, int time) {
    Step step = step(time);
    if (step != null) {
      pose.gait = step.gait;
      pose.gait_elapsed = time - step.phase;
    }
  }

  float[] position(int time, ActorData actor, Location location) {
    if (actor.motion != null) {
      int index = clip.frameAt(time);
      ActorData next = nextObserved(index, actor);
      float x = actor.preciseX(), y = actor.preciseY();
      if (next != null) {
        float t = observedBlend(time, index);
        x = mix(x, next.preciseX(), t);
        y = mix(y, next.preciseY(), t);
      }
      return new float[] {x - location.x + ReplayGround.RADIUS, y - location.y + ReplayGround.RADIUS};
    }
    Step step = step(time);
    float x = actor.x, y = actor.y;
    if (step != null) {
      float fraction = time < step.crossing
          ? .5f * (time - step.start) / (step.crossing - step.start)
          : .5f + .5f * (time - step.crossing) / (step.end - step.crossing);
      x = mix(step.from.x, step.to.x, fraction);
      y = mix(step.from.y, step.to.y, fraction);
    }
    return new float[] {x + ReplayGround.RADIUS + .5f - location.x,
        y + ReplayGround.RADIUS + .5f - location.y};
  }

  float observedYaw(int time, ActorData actor) {
    int index = clip.frameAt(time);
    if (!npc && actor.motion == null && index + 1 < clip.frames.size()) {
      var current = clip.frames.get(index);
      var next = clip.frames.get(index + 1);
      if (clip.sceneAt(current.time) == clip.sceneAt(next.time))
        return angle(actor.yaw, next.state.actor.yaw, blend(current, next, time));
    }
    ActorData next = nextObserved(index, actor);
    return next == null ? actor.yaw : angle(actor.yaw, next.yaw, observedBlend(time, index));
  }

  private float observedBlend(int time, int index) {
    Frame current = clip.frames.get(index), next = clip.frames.get(index + 1);
    return (float) (time - current.time) / (next.time - current.time);
  }

  private ActorData nextObserved(int index, ActorData actor) {
    if (actor.motion == null || index + 1 >= clip.frames.size()) return null;
    Frame current = clip.frames.get(index), next = clip.frames.get(index + 1);
    int gap = next.time - current.time;
    if (gap <= 0 || gap > 620 || !current.state.visible || !next.state.visible
        || clip.sceneAt(current.time) != clip.sceneAt(next.time)) return null;
    ActorData other = next.state.actor;
    if (npc) {
      NpcData a = current.state.npc, b = next.state.npc;
      if (a == null || b == null || a.actor != actor || ReplayImpacts.identity(a) != ReplayImpacts.identity(b))
        return null;
      other = b.actor;
    } else if (current.state.actor != actor) return null;
    if (other.motion == null) return null;
    float dx = Math.abs(actor.preciseX() - other.preciseX()), dy = Math.abs(actor.preciseY() - other.preciseY());
    // A real step can travel up to 16 local units per client cycle.
    float maximumStep = Math.min(2, Math.max(16, gap * (16f / 20)) / 128);
    return Math.max(dx, dy) <= maximumStep ? other : null;
  }

  static float clamp(float value, float min, float max) {
    return Math.max(min, Math.min(max, value));
  }

  static float mix(float a, float b, float t) { return a + (b - a) * t; }

  static float angle(float a, float b, float t) {
    float delta = b - a + 1024;
    return a + (delta - 2048 * (float) Math.floor(delta / 2048) - 1024) * t;
  }

  static float blend(Frame a, Frame b, int time) {
    return b.time > a.time && b.state.visible ? (float) (time - a.time) / (b.time - a.time) : 0;
  }

  static final class Flight {
    final int scene, spot, start, duration;
    private static final int WIDTH = 5;
    private final float[] samples;

    Flight(ReplayClip clip, Event event, ReplayGround ground, ReplayMotion player,
        ReplayMotion opponent, ReplayCrowdMotion crowd) {
      scene = event.scene;
      spot = event.effect;
      start = event.start;
      duration = event.playDuration();
      Location location = clip.location(scene);
      float[] origin = event.anchor == null ? null : player.position(event.time, event.anchor, location);
      // Preserve the original floating-point translation for absolute crowd tiles.
      float[] source = event.anchor == null ? tile(event.fromX, event.fromY, location)
          : new float[]{origin[0] + event.fromX, origin[1] + event.fromY};
      float[] target = event.anchor == null ? tile(event.toX, event.toY, location)
          : new float[]{origin[0] + event.toX, origin[1] + event.toY};
      float[] caster = tracked(clip, player, opponent, crowd, location, start, scene, event.from);
      if (caster != null) source = caster;
      IntFunction<float[]> follow = age -> {
        float[] point = tracked(clip, player, opponent, crowd, location, start + age, scene, event.to);
        return point == null ? tracked(clip, player, opponent, crowd, location, start + age, scene, event.backup) : point;
      };
      float[] first = follow.apply(0);
      if (first != null || event.recovered()) target = first;
      int height = event.hand || caster != null && event.anchor == null
          ? ReplayCasts.fromHand(clip, player, start, scene, spot, source) : ReplayTrident.launchHeight(spot);
      samples = trajectory(source, target, follow, ground, duration, height, event.recovered() ? event.impactHeight
          : arrival(clip, target, follow, event.anchor == null ? event.member() : -1));
    }

    private static float[] tile(int x, int y, Location location) {
      return new float[]{x - location.x + ReplayGround.RADIUS + .5f, y - location.y + ReplayGround.RADIUS + .5f};
    }

    private static float[] tracked(ReplayClip clip, ReplayMotion player, ReplayMotion opponent, ReplayCrowdMotion crowd,
        Location loc, int time, int scene, int ref) {
      if (ref == NONE) return null;
      return ref < LOCAL ? memberAt(clip, opponent, crowd, loc, time, scene, memberKey(ref))
          : actorAt(clip, ref == LOCAL ? player : opponent, loc, time, scene, ref);
    }

    private int arrival(ReplayClip clip, float[] target, IntFunction<float[]> follow, int member) {
      if (!ReplayTrident.projectile(spot)) return 90;
      float[] end = follow == null ? null : follow.apply(duration);
      return ReplayTrident.arrivalHeight(clip, spot, scene, start + duration, end == null ? target : end, member);
    }

    private static float[] memberAt(ReplayClip clip, ReplayMotion opponent, ReplayCrowdMotion crowd, Location loc,
        int time, int scene, int key) {
      if (time < 0 || time > clip.duration || clip.sceneAt(time) != scene) return null;
      var primary = clip.frames.get(clip.frameAt(time)).state.npc;
      if (primary != null && primary.crowdKey == key)
        return opponent.position(time,primary.actor,loc);
      int index = clip.crowd.frameAt(time);
      if (index < 0) return null;
      var frame = clip.crowd.frames.get(index);
      if (clip.sceneAt(frame.time) != scene) return null;
      int i = crowd.memberIndex(index, frame, key);
      if (i < 0) return null;
      var motion = crowd.frames[index][i];
      return new float[]{motion.x(time) - loc.x + ReplayGround.RADIUS + .5f,
          motion.y(time) - loc.y + ReplayGround.RADIUS + .5f};
    }

    private static float[] trajectory(float[] source, float[] target, IntFunction<float[]> targetAt,
        ReplayGround ground, int duration, int launchHeight, int endHeight) {
      float x = source[0], y = source[1], z = height(ground, source, launchHeight);
      float lift = clamp(10.88f * (float) Math.hypot(target[0] - x, target[1] - y), 12, 75);
      float vz = (height(ground, target, endHeight) - z + 4 * lift) / duration;
      float[] samples = new float[WIDTH * ((duration + EFFECT_STEP - 1) / EFFECT_STEP + 1)];
      float yaw = 0, pitch = 0;
      for (int i = 0, age = 0; age < duration; i++, age += EFFECT_STEP) {
        float[] moving = targetAt == null ? null : targetAt.apply(Math.min(age + EFFECT_STEP, duration));
        if (moving != null) target = moving;
        float remaining = duration - age;
        float dt = Math.min(EFFECT_STEP, remaining);
        float vx = (target[0] - x) / remaining, vy = (target[1] - y) / remaining;
        float acceleration = 2 * (height(ground, target, endHeight) - z - vz * remaining) / (remaining * remaining);
        // Projectile heads point along model -Z. ReplayRaster uses positive world height.
        yaw = (float) Math.atan2(-vx, -vy) / ANGLE;
        pitch = (float) Math.atan2(-vz, 128 * Math.hypot(vx, vy));
        write(samples, i * WIDTH, x, y, z, yaw, pitch);
        x += vx * dt;
        y += vy * dt;
        z += vz * dt + .5f * acceleration * dt * dt;
        vz += acceleration * dt;
      }
      write(samples, samples.length - WIDTH, x, y, z, yaw, pitch);
      return samples;
    }

    private static float height(ReplayGround ground, float[] point, int offset) {
      return offset + (ground == null ? 0 : ground.height(point[0], point[1]));
    }

    private static float[] actorAt(ReplayClip clip, ReplayMotion path, Location loc,
        int time, int scene, int npc) {
      int at = Math.max(0, Math.min(clip.duration, time));
      if (clip.sceneAt(at) != scene || npc == -2) return null;
      KillCamRuntime.State state = clip.frames.get(clip.frameAt(at)).state;
      if (!state.visible) return null;
      if (npc == -1) return path.position(at, state.actor, loc);
      return state.npc != null && ReplayImpacts.identity(state.npc) == npc ? path.position(at, state.npc.actor, loc) : null;
    }

    private static void write(float[] data, int i, float x, float y, float z, float yaw, float pitch) {
      data[i] = x;
      data[i+1] = y;
      data[i+2] = z;
      data[i+3] = yaw;
      data[i+4] = pitch;
    }

    float[] at(int age) {
      age = Math.max(0, Math.min(age, duration));
      int index = Math.min(age / EFFECT_STEP, samples.length / WIDTH - 2);
      int a = index * WIDTH, b = a + WIDTH;
      float t = (float) (age - index * EFFECT_STEP) / Math.min(EFFECT_STEP, duration - index * EFFECT_STEP);
      return new float[] {mix(samples[a],samples[b],t), mix(samples[a+1],samples[b+1],t),
          mix(samples[a+2],samples[b+2],t), angle(samples[a+3],samples[b+3],t), mix(samples[a+4],samples[b+4],t)};
    }
  }
}
