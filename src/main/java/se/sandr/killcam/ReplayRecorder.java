package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.KillCamRuntime.State;

/** Keeps the pre-death buffer and releases real deaths only after RuneLite sees the loss dialog. */
final class ReplayRecorder {
  private static final long CONFIRM_WINDOW = 60000;
  private final Deque<Observation> history = new ArrayDeque<>();
  private final List<ReplayClip.Location> sceneChanges = new ArrayList<>();
  private Observation marker;
  private boolean left;
  private long confirmedAt = -1, pendingAt = -1;
  private ReplayClip pendingDeath;

  private static final class Observation {
    final long time;
    final Sample sample;
    final State state;

    Observation(long time, Sample sample, State state) {
      this.time = time;
      this.sample = sample;
      this.state = state;
    }

    ReplayClip.Location location(int offset) {
      return new ReplayClip.Location(offset, sample.plane, state.actor.x, state.actor.y, sample.chunks);
    }
  }

  void confirm(long now, long death) {
    if (now >= death && now - death <= CONFIRM_WINDOW
        && ((marker != null && marker.time == death)
            || (pendingDeath != null && pendingAt == death))) confirmedAt = death;
  }

  private void resetCapture() {
    history.clear();
    marker = null;
    sceneChanges.clear();
    left = false;
  }

  void reset() {
    resetCapture();
    pendingDeath = null;
    pendingAt = confirmedAt = -1;
  }

  void leave(long now) {
    if (marker == null) {
      resetCapture();
    } else if (!left) {
      Observation last = history.peekLast();
      if (last != null)
        history.addLast(new Observation(now, last.sample, snapshot(last.state, last.state.hp, false, true)));
      left = true;
    }
  }

  void sample(long now, Sample sample) {
    boolean normalCapture = sample.hcw;
    if (!normalCapture && marker == null) return;
    Observation last = history.peekLast();
    if (last != null) {
      ActorData actor = sample.state.actor, previous = last.state.actor;
      int distance = Math.max(Math.abs(actor.x - previous.x), Math.abs(actor.y - previous.y));
      boolean respawn = marker != null && last.state.hp == 0
          && sample.state.hp > 0 && distance > 2;
      if (!sample.name.equals(last.sample.name) || sample.revision != last.sample.revision
          || sample.world != last.sample.world || sample.plane != last.sample.plane
          || distance > 24 || respawn) {
        leave(now);
        if (!normalCapture && !left) return;
      }
    }
    boolean death = sample.death && normalCapture;
    State state = death ? snapshot(sample.state, 0, sample.state.visible, false) : sample.state;
    Observation event = new Observation(now, sample, state);
    if (left) {
      if (marker == null || now <= marker.time || now > marker.time + ReplayClip.AFTER
          || !sample.name.equals(marker.sample.name) || sample.revision != marker.sample.revision
          || state.hp == 0 || sceneChanges.size() >= ReplayClip.MAX_SCENE_CHANGES) return;
      int time = (int) (now - marker.time + ReplayClip.BEFORE);
      if (!sceneChanges.isEmpty() && sceneChanges.get(sceneChanges.size() - 1).time == time)
        sceneChanges.remove(sceneChanges.size() - 1);
      sceneChanges.add(event.location(time));
      left = false;
    }
    if (death) pendingDeath = null;
    if (marker == null && death) {
      Observation earliest = history.peekFirst();
      if (earliest != null && now - earliest.time >= ReplayClip.BEFORE) marker = event;
    }
    if (marker == null) {
      long start = now - ReplayClip.BEFORE;
      while (history.size() > 1) {
        Iterator<Observation> samples = history.iterator();
        samples.next();
        if (samples.next().time > start) break;
        history.removeFirst();
      }
    }
    if (history.size() >= ReplayClip.MAX_FRAMES - 1) {
      resetCapture();
      return;
    }
    history.addLast(event);
  }

  ReplayClip finish(long now) {
    if (pendingDeath != null) {
      if (confirmedAt == pendingAt) {
        ReplayClip result = pendingDeath;
        pendingDeath = null;
        confirmedAt = -1;
        return result;
      }
      if (now - pendingAt > CONFIRM_WINDOW) pendingDeath = null;
    }
    if (marker == null || now < marker.time + ReplayClip.AFTER) return null;
    long death = marker.time, start = death - ReplayClip.BEFORE, end = death + ReplayClip.AFTER;
    ReplayClip clip = new ReplayClip();
    clip.name = marker.sample.name;
    clip.revision = marker.sample.revision;
    clip.stats = marker.sample.stats;
    clip.origin = marker.location(0);
    clip.sceneChanges.addAll(sceneChanges);
    OverheadData icons = new OverheadData();
    icons.player = new int[0][];
    icons.npc = new int[0][];
    Observation seed = null;
    for (Observation event : history) {
      if (event.time < start) {
        seed = event;
        continue;
      }
      if (event.time > end) break;
      if (seed != null && event.time > start) icons = add(clip, seed, start, icons);
      seed = null;
      icons = add(clip, event, start, icons);
    }
    resetCapture();
    if (confirmedAt == death) {
      confirmedAt = -1;
      return clip;
    }
    if (now - death <= CONFIRM_WINDOW) {
      pendingDeath = clip;
      pendingAt = death;
    }
    return null;
  }

  private static OverheadData add(ReplayClip clip, Observation event, long start, OverheadData icons) {
    CacheRequest.Look look = event.sample.look;
    int outfit = 0;
    while (outfit < clip.looks.size() && !look.sameAs(clip.looks.get(outfit))) outfit++;
    if (outfit == clip.looks.size()) clip.looks.add(look);
    int time = (int) Math.max(0, event.time - start);
    State state = event.state;
    if (event.time < start) state = snapshot(state, state.hp, state.visible, true);
    clip.frames.add(new ReplayClip.Frame(time, outfit, state));
    if (event.sample.overheads.changedFrom(icons)) {
      icons = event.sample.overheads;
      int last = clip.overheads.size() - 1;
      if (last >= 0 && clip.overheads.get(last).time == time) clip.overheads.remove(last);
      clip.overheads.add(new ReplayClip.Overheads(time, icons));
    }
    return icons;
  }

  private static State snapshot(State original, int hp, boolean visible, boolean quiet) {
    State state = new State();
    state.actor = original.actor;
    state.npc = original.npc;
    state.camera = original.camera;
    state.hp = hp;
    state.max_hp = original.max_hp;
    state.visible = visible;
    if (!quiet) {
      state.hit = original.hit;
      state.shot = original.shot;
    }
    return state;
  }
}
