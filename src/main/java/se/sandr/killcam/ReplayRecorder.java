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

/** Keeps the pre-death buffer until a local HCW loss has been confirmed. */
final class ReplayRecorder {
  static final long CONFIRM_WINDOW = 60000;
  private final Deque<Observation> history = new ArrayDeque<>();
  private final List<ReplayClip.Location> sceneChanges = new ArrayList<>();
  private Observation marker;
  private boolean left;
  private long confirmedAt = -1, pendingAt = -1;
  private ReplayClip pendingDeath;
  private String pkVictim;
  private String announcedVictim, announcedKiller;
  private long announcementAt;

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

  void nameKiller(long now, String victim, String killer) {
    announcedVictim = RecentDeaths.playerKey(victim);
    announcedKiller = RecentDeaths.playerKey(killer);
    announcementAt = now;
  }

  private ReplayClip withKiller(ReplayClip clip, long death) {
    if (announcedVictim != null && announcedVictim.equals(RecentDeaths.playerKey(clip.name))
        && announcementAt >= death - 3000 && announcementAt <= death + CONFIRM_WINDOW) {
      clip.killer = announcedKiller;
      announcedVictim = announcedKiller = null;
    }
    return clip;
  }

  private void resetCapture() {
    history.clear();
    marker = null;
    pkVictim = null;
    sceneChanges.clear();
    left = false;
  }

  void reset() {
    resetCapture();
    pendingDeath = null;
    pendingAt = confirmedAt = -1;
    announcedVictim = announcedKiller = null;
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

  boolean sample(long now, Sample sample) {
    return sample(now, sample, null);
  }

  boolean recordingPkOf(String victim) {
    return pkVictim != null && RecentDeaths.playerKey(pkVictim).equals(RecentDeaths.playerKey(victim));
  }

  ReplayRecorder forkForPk(long now, Sample sample, String victim) {
    String key = RecentDeaths.playerKey(victim);
    // Several game events can reuse one crowd sample. Reuse must never extend the PK window.
    long start = now - ReplayClip.BEFORE;
    boolean observed = history.stream().filter(event -> event.time >= start && event.time <= now)
        .anyMatch(event -> event.sample.crowd != null && java.util.Arrays.stream(event.sample.crowd)
            .anyMatch(actor -> actor.foughtBetween(start, event.time)
                && key.equals(RecentDeaths.playerKey(actor.combatant))));
    if (!observed || !sample.hcw) return null;
    ReplayRecorder pk = new ReplayRecorder();
    pk.history.addAll(history);
    return pk.sample(now, sample, victim) ? pk : null;
  }

  private boolean sample(long now, Sample sample, String victim) {
    boolean normalCapture = sample.hcw || sample.devCapture;
    if (!normalCapture && marker == null) return false;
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
        if (!normalCapture && !left) return false;
      }
    }
    boolean death = sample.death && sample.hcw;
    boolean test = sample.test && sample.devCapture;
    State state = death ? snapshot(sample.state, 0, sample.state.visible, false) : sample.state;
    Observation event = new Observation(now, sample, state);
    if (left) {
      if (marker == null || now <= marker.time || now > marker.time + ReplayClip.AFTER
          || !sample.name.equals(marker.sample.name) || sample.revision != marker.sample.revision
          || state.hp == 0 || sceneChanges.size() >= ReplayClip.MAX_SCENE_CHANGES) return false;
      int time = (int) (now - marker.time + ReplayClip.BEFORE);
      if (!sceneChanges.isEmpty() && sceneChanges.get(sceneChanges.size() - 1).time == time)
        sceneChanges.remove(sceneChanges.size() - 1);
      sceneChanges.add(event.location(time));
      left = false;
    }
    if (death) pendingDeath = null;
    if (marker == null && (death || test || victim != null)) {
      marker = event;
      pkVictim = victim;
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
      // Shed ordinary motion before a burst can displace the death or a scene transition.
      Observation previous = null;
      Iterator<Observation> it = history.iterator();
      while (it.hasNext()) {
        Observation candidate = it.next();
        if (previous != null && candidate != marker && candidate.state.hit == null
            && candidate.state.shot == null && candidate.sample.crowdShot == null
            && previous.state.visible == candidate.state.visible && previous.state.hp == candidate.state.hp
            && previous.sample.look.sameAs(candidate.sample.look)
            && (marker == null || sceneChanges.stream().noneMatch(map ->
                map.time == candidate.time - marker.time + ReplayClip.BEFORE))) {
          it.remove();
          break;
        }
        previous = candidate;
      }
      if (history.size() >= ReplayClip.MAX_FRAMES - 1) {
        if (event != marker) return false;
        history.removeFirst();
      }
    }
    history.addLast(event);
    return marker == event;
  }

  boolean recordingEvent() { return marker != null; }

  ReplayClip finish(long now) {
    if (pendingDeath != null) {
      if (confirmedAt == pendingAt) {
        ReplayClip result = pendingDeath;
        pendingDeath = null;
        confirmedAt = -1;
        return withKiller(result, pendingAt);
      }
      if (now - pendingAt > CONFIRM_WINDOW) pendingDeath = null;
    }
    if (marker == null || now < marker.time + ReplayClip.AFTER) return null;
    long death = marker.time, start = death - ReplayClip.BEFORE, end = death + ReplayClip.AFTER;
    ReplayClip clip = new ReplayClip();
    clip.name = marker.sample.name;
    clip.pkVictim = pkVictim;
    clip.revision = marker.sample.revision;
    clip.stats = marker.sample.stats;
    clip.items = marker.sample.items;
    if (pkVictim != null) clip.archiveTotalLevel = marker.sample.pkVictimTotalLevel;
    else if (clip.stats != null) clip.archiveTotalLevel = clip.stats.total;
    clip.bank = pkVictim == null ? marker.sample.bank : null;
    clip.test = marker.sample.test;
    clip.normalWorld = !marker.sample.hcw;
    clip.origin = marker.location(0);
    clip.sceneChanges.addAll(sceneChanges);
    OverheadData icons = new OverheadData();
    icons.player = new int[0][];
    icons.npc = new int[0][];
    boolean expanded = history.stream().anyMatch(event -> event.time <= end && event.time >= start
        && (event.sample.crowdShot != null || hasCrowd(event.sample.crowd)));
    ReplayCrowd.Observation[] previousCrowd = null;
    Observation seed = null;
    for (Observation event : history) {
      if (event.time < start) {
        seed = event;
        continue;
      }
      if (event.time > end) break;
      if (seed != null && event.time > start) {
        icons = add(clip, seed, start, icons);
        if (expanded) previousCrowd = addCrowd(clip, seed, start, previousCrowd);
      }
      seed = null;
      icons = add(clip, event, start, icons);
      if (expanded) previousCrowd = addCrowd(clip, event, start, previousCrowd);
    }
    clip.availableFrom = clip.frames.get(0).time;
    clip.rich = clip.availableFrom > 0 || marker.sample.rich;
    clip.localMotion = clip.rich || marker.sample.devCapture && clip.pkVictim == null && (!clip.arena.frames.isEmpty()
        || clip.frames.stream().anyMatch(frame -> frame.state.actor.motion != null
            || frame.state.npc != null && frame.state.npc.actor.motion != null));
    resetCapture();
    if (clip.test || clip.pkVictim != null || confirmedAt == death) {
      confirmedAt = -1;
      return withKiller(clip, death);
    }
    if (now - death <= CONFIRM_WINDOW) {
      pendingDeath = clip;
      pendingAt = death;
    }
    return null;
  }

  private static OverheadData add(ReplayClip clip, Observation event, long start, OverheadData icons) {
    int outfit = outfit(clip, event.sample.look, ReplayClip.MAX_LOOKS);
    int time = (int) Math.max(0, event.time - start);
    State state = event.state;
    if (event.time < start) state = snapshot(state, state.hp, state.visible, true);
    clip.frames.add(new ReplayClip.Frame(time, outfit, state));
    if (event.sample.arena != null && (event.sample.rich || clip.pkVictim == null)) {
      clip.arena.observe(time, state.visible ? event.sample.arena : ReplayArena.Snapshot.EMPTY);
    }
    if (event.sample.overheads.changedFrom(icons)) {
      icons = event.sample.overheads;
      int last = clip.overheads.size() - 1;
      if (last >= 0 && clip.overheads.get(last).time == time) clip.overheads.remove(last);
      clip.overheads.add(new ReplayClip.Overheads(time, icons));
    }
    return icons;
  }

  private static boolean hasCrowd(ReplayCrowd.Observation[] crowd) {
    return crowd != null && (crowd.length > 1 || (crowd.length == 1 && crowd[0].look != null));
  }

  private static int outfit(ReplayClip clip, CacheRequest.Look look, int limit) {
    int index = 0;
    while (index < clip.looks.size() && !look.sameAs(clip.looks.get(index))) index++;
    if (index < clip.looks.size()) return index;
    if (index >= limit) return -1;
    clip.looks.add(look);
    return index;
  }

  private static ReplayCrowd.Observation[] addCrowd(ReplayClip clip, Observation event, long start,
      ReplayCrowd.Observation[] previous) {
    int time = (int) Math.max(0, event.time - start);
    ReplayCrowd.Observation[] current = event.sample.crowd;
    if (current != null && current != previous && clip.crowd.frames.size() < ReplayCrowd.MAX_SNAPSHOTS && (current.length > 0 || !clip.crowd.frames.isEmpty())) {
      List<ReplayCrowd.Member> members = new ArrayList<>(current.length);
      for (ReplayCrowd.Observation observation : current) {
        int model = observation.npc;
        if (observation.look != null) {
          int index = outfit(clip, observation.look, ReplayClip.MAX_LOOKS - ReplayClip.LEGACY_MAX_LOOKS);
          if (index < 0) continue;
          model = ~index;
          if (time <= ReplayClip.BEFORE && observation.foughtBetween(start, event.time))
            clip.combatants.put(observation.key, RecentDeaths.playerKey(observation.combatant));
        }
        members.add(new ReplayCrowd.Member(observation.key, model, observation.actor));
      }
      List<ReplayCrowd.Frame> frames = clip.crowd.frames;
      if (!frames.isEmpty() && frames.get(frames.size() - 1).time == time) frames.remove(frames.size() - 1);
      frames.add(new ReplayCrowd.Frame(time, members.toArray(new ReplayCrowd.Member[0])));
    }
    if (event.time >= start && event.sample.crowdShot != null && clip.crowd.shots.size() < ReplayCrowd.MAX_SHOTS)
      clip.crowd.shots.add(event.sample.crowdShot.at(time));
    return current;
  }

  static State snapshot(State original, int hp, boolean visible, boolean quiet) {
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
