package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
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
  private Deque<Observation> beforeLoad;
  private long loadingAt;
  private boolean devDeath;
  private static final long LOAD_GRACE_MS = 3000;
  private CompletableFuture<ReplayStats> ranking;

  // Only for confirmed events during automatic sharing. Never delay the local save for Hiscores.
  void requestRanking(Function<String, CompletableFuture<ReplayStats>> lookup) {
    if (ranking != null || marker == null || marker.sample.stats == null || marker.sample.test
        || marker.sample.devCapture || !marker.sample.rich || (confirmedAt != marker.time && pkVictim == null)) return;
    try {
      ranking = lookup.apply(marker.sample.name).exceptionally(failed -> null);
    } catch (RuntimeException unavailable) {
      ranking = CompletableFuture.completedFuture(null);
    }
  }
  private boolean left;
  private long confirmedAt = -1, pendingAt = -1;
  private ReplayClip pendingDeath;
  private String pkVictim;
  private int pkVictimTotal;
  private static final long PK_ANNOUNCEMENT_GRACE = 3000;
  private long holdPkHistoryUntil;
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
    beforeLoad = null;
    devDeath = false;
    marker = null;
    ranking = null;
    pkVictim = null;
    pkVictimTotal = 0;
    holdPkHistoryUntil = 0;
    sceneChanges.clear();
    left = false;
  }

  void reset() {
    resetCapture();
    pendingDeath = null;
    pendingAt = confirmedAt = -1;
    announcedVictim = announcedKiller = null;
  }

  // Only for the offline dev client. Keep one short-lived reference to the pre-load
  // buffer, never across a world hop, logout, mode or account change.
  void loading(long now) {
    Observation last = history.peekLast();
    if (marker == null && last != null && last.sample.ordinaryDev() && now - last.time <= LOAD_GRACE_MS) {
      beforeLoad = new ArrayDeque<>(history);
      loadingAt = now;
      history.clear();
    } else if (marker != null || last != null) leave(now);
  }

  private void expireLoad(long now) {
    if (beforeLoad != null && now - loadingAt > LOAD_GRACE_MS) beforeLoad = null;
  }

  boolean localDeath(long now, int world, String name) {
    expireLoad(now);
    if (marker != null) return false;
    Observation last = (beforeLoad == null ? history : beforeLoad).peekLast();
    if (last == null || !last.sample.ordinaryDev() || last.sample.world != world
        || name != null && !name.equals(last.sample.name) || now < last.time
        || now - last.time > LOAD_GRACE_MS) return false;
    Deque<Observation> afterLoad = null;
    if (beforeLoad != null) {
      afterLoad = new ArrayDeque<>(history);
      history.clear();
      history.addAll(beforeLoad);
      beforeLoad = null;
    }
    history.removeLast();
    marker = new Observation(last.time, last.sample, ReplayClip.snapshot(last.state, 0, true, false));
    history.addLast(marker);
    devDeath = true;
    leave(Math.max(last.time + 1, afterLoad == null ? now : loadingAt));
    if (afterLoad != null) {
      for (Observation event : afterLoad) sample(event.time, event.sample);
    }
    return true;
  }

  void leave(long now) {
    beforeLoad = null;
    if (marker == null) {
      resetCapture();
    } else if (!left) {
      Observation last = history.peekLast();
      if (last != null)
        history.addLast(new Observation(now, last.sample, ReplayClip.snapshot(last.state, last.state.hp, false, true)));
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
    if (!sample.hcw || history.isEmpty()) return null;
    String key = RecentDeaths.playerKey(victim);
    if (key == null) return null;
    // The local ActorDeath can precede chat. Use it as the clock, but never as proof
    // of a kill. Only the matching broadcast can start this separate recording.
    Observation fallen = null;
    for (Iterator<Observation> it = history.descendingIterator(); it.hasNext();) {
      Observation o = it.next();
      if (o.time < now - PK_ANNOUNCEMENT_GRACE) break;
      if (o.time <= now && key.equals(o.sample.fallenOpponent) && o.sample.hcw
          && sample.world == o.sample.world && sample.revision == o.sample.revision
          && sample.name.equals(o.sample.name)) {
        fallen = o;
        break;
      }
    }
    // Several game events can reuse one crowd sample. Reuse must never extend the PK window.
    long end = fallen == null ? now : fallen.time;
    long start = end - ReplayClip.BEFORE;
    boolean observed = history.stream().filter(event -> event.time >= start && event.time <= end)
        .anyMatch(event -> event.sample.crowd != null && java.util.Arrays.stream(event.sample.crowd)
            .anyMatch(actor -> actor.foughtBetween(start, event.time)
                && key.equals(RecentDeaths.playerKey(actor.combatant))));
    if (!observed) return null;
    ReplayRecorder pk = new ReplayRecorder();
    pk.history.addAll(history);
    pk.pkVictimTotal = sample.pkVictimTotalLevel;
    if (fallen != null) {
      pk.marker = fallen;
      pk.pkVictim = victim;
      pk.sample(now, sample);
      return pk;
    }
    return pk.sample(now, sample, victim) ? pk : null;
  }

  private boolean sample(long now, Sample sample, String victim) {
    boolean normalCapture = sample.hcw || sample.devCapture || sample.kind != ReplayDetails.HCW;
    if (!normalCapture && marker == null) return false;
    expireLoad(now);
    if (beforeLoad != null) {
      Observation prior = beforeLoad.peekLast();
      if (!sample.ordinaryDev() || !sample.name.equals(prior.sample.name) || sample.world != prior.sample.world
          || sample.revision != prior.sample.revision) beforeLoad = null;
      else if (sample.death && sample.state.hp > 0 && (sample.plane != prior.sample.plane
          || Math.abs(sample.state.actor.x - prior.state.actor.x) > 24
          || Math.abs(sample.state.actor.y - prior.state.actor.y) > 24)) {
        if (localDeath(now, sample.world, sample.name)) return true;
      }
    }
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
    boolean ordinary = sample.ordinaryDev() && sample.death;
    // A real death while a manual ::killcamtest is running takes priority over that test.
    if (ordinary && marker != null && marker.sample.test && marker.sample.devCapture
        && !marker.sample.hcw && sceneChanges.isEmpty() && !left) marker = null;
    if (ordinary && devDeath) return false;
    boolean death = sample.death && (sample.hcw || sample.kind != ReplayDetails.HCW || ordinary);
    boolean test = sample.test && sample.devCapture;
    State state = death ? ReplayClip.snapshot(sample.state, 0, sample.state.visible, false) : sample.state;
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
      beforeLoad = null;
      devDeath = ordinary;
      pkVictim = victim;
    }
    if (marker == null) {
      if (sample.hcw && sample.fallenOpponent != null) holdPkHistoryUntil = now + PK_ANNOUNCEMENT_GRACE;
      long start = now - ReplayClip.BEFORE;
      if (holdPkHistoryUntil != 0 && now <= holdPkHistoryUntil) start -= PK_ANNOUNCEMENT_GRACE;
      while (history.size() > 1) {
        Iterator<Observation> samples = history.iterator();
        samples.next();
        // A burst can share the timestamp at the left edge, including the death tick itself.
        // Keep every event on that boundary plus one previous pose for interpolation.
        if (samples.next().time >= start) break;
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
    expireLoad(now);
    if (pendingDeath != null) {
      if (confirmedAt == pendingAt) {
        ReplayClip result = pendingDeath;
        pendingDeath = null;
        confirmedAt = -1;
        return withKiller(result, pendingAt);
      }
      if (now - pendingAt > CONFIRM_WINDOW) {
        ReplayClip expired = pendingDeath;
        pendingDeath = null;
        if (expired.kind != ReplayDetails.HCW) {
          expired.unconfirmed = true;
          return expired;
        }
      }
    }
    if (marker == null || now < marker.time + ReplayClip.AFTER) return null;
    long death = marker.time, start = death - ReplayClip.BEFORE, end = death + ReplayClip.AFTER;
    ReplayClip clip = new ReplayClip();
    clip.tenFour = true;
    clip.name = marker.sample.name;
    clip.kind = marker.sample.kind;
    clip.pkVictim = pkVictim;
    clip.revision = marker.sample.revision;
    clip.stats = marker.sample.stats;
    if (ranking != null && clip.stats != null) clip.stats = clip.stats.withRanking(ranking.getNow(null));
    clip.items = marker.sample.items;
    if (pkVictim != null) clip.archiveTotalLevel = pkVictimTotal;
    clip.bank = pkVictim == null ? marker.sample.bank : null;
    clip.devDeath = devDeath;
    clip.test = marker.sample.test || devDeath;
    clip.normalWorld = !marker.sample.hcw;
    clip.origin = marker.location(0);
    clip.sceneChanges.addAll(sceneChanges);
    OverheadData icons = new OverheadData();
    icons.player = new int[0][];
    icons.npc = new int[0][];
    boolean expanded = history.stream().anyMatch(event -> event.time <= end && event.time >= start
        && (event.sample.crowdShot != null || hasCrowd(event.sample.crowd)));
    ReplayCrowd.Observation[] previousCrowd = null;
    ReplayLoot.Recorder loot = new ReplayLoot.Recorder();
    Observation seed = null;
    for (Observation event : history) {
      if (event.time < start) {
        seed = event;
        continue;
      }
      if (event.time > end) break;
      if (seed != null && event.time > start) {
        icons = add(clip, seed, start, icons, loot);
        if (expanded) previousCrowd = addCrowd(clip, seed, start, previousCrowd);
      }
      seed = null;
      icons = add(clip, event, start, icons, loot);
      if (expanded) previousCrowd = addCrowd(clip, event, start, previousCrowd);
    }
    // At the actor/outfit limit a target can be missing. Lose only that splat, never
    // the whole recording, and do not modify states shared by simultaneous PKs.
    for (int i = 0; i < clip.frames.size(); i++) {
      ReplayClip.Frame f = clip.frames.get(i);
      if (f.state.hitPlayer < 0) continue;
      int at = clip.crowd.frameAt(f.time);
      if (clip.crowd.playerIndex(at, f.state.hitPlayer) >= 0
          && clip.sceneAt(clip.crowd.frames.get(at).time) == clip.sceneAt(f.time)) continue;
      State clean = ReplayClip.snapshot(f.state, f.state.hp, f.state.visible, false);
      clean.hit = null;
      clean.hitPlayer = -1;
      clip.frames.set(i, new ReplayClip.Frame(f.time, f.look, clean));
    }
    clip.loot.finish();
    clip.availableFrom = clip.frames.get(0).time;
    if (clip.stats != null || !clip.levels.empty()) {
      clip.stats = ReplayStats.forClip(clip);
    }
    if (clip.stats != null) {
      clip.profile = clip.stats.snapshot();
      if (pkVictim == null) clip.archiveTotalLevel = clip.stats.total;
    }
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

  private static OverheadData add(ReplayClip clip, Observation event, long start, OverheadData icons,
      ReplayLoot.Recorder loot) {
    int outfit = outfit(clip, event.sample.look, ReplayClip.MAX_LOOKS);
    int time = (int) Math.max(0, event.time - start);
    State state = event.state;
    if (event.time < start) state = ReplayClip.snapshot(state, state.hp, state.visible, true);
    clip.frames.add(new ReplayClip.Frame(time, outfit, state));
    ReplayLevels.State levels = event.sample.levels;
    ReplayLevels.State previous = clip.levels.at(time);
    if (clip.devDeath && levels != null && time == clip.eventTime() && levels.current(1) != 0) {
      byte[] values = levels.levels.clone();
      values[3] = 0;
      levels = new ReplayLevels.State(values, levels.total);
    }
    // A restart can arrive during the post-roll. Boosts/respawn may change, base progression cannot reset.
    if (levels != null && previous != null && levels.total < previous.total) {
      levels = previous;
      if (time == clip.eventTime() && clip.pkVictim == null) {
        byte[] values = previous.levels.clone();
        values[3] = 0; // Hitpoints current, in Skills tab order
        levels = new ReplayLevels.State(values, previous.total);
      }
    }
    clip.levels.observe(time, levels);
    loot.observe(clip, time, state.visible ? event.sample.loot : List.of());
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
    List<ReplayCrowd.Frame> frames = clip.crowd.frames;
    if (current != null && current != previous && (current.length > 0 || !frames.isEmpty())) {
      // Animation and projectile events may arrive much faster than the regular 100 ms clock.
      // Keep one pose per interval and scene, but still collect every fight and every shot.
      int last = frames.isEmpty() ? -1 : frames.get(frames.size() - 1).time;
      boolean record = last < 0 || last == time || last / ReplayCrowd.SAMPLE_MS != time / ReplayCrowd.SAMPLE_MS
          || clip.sceneAt(last) != clip.sceneAt(time);
      // The first hit can arrive between roster samples. Include the newly observed
      // player in this bucket without using an extra frame per hit.
      int newTarget = !record && event.state.hitPlayer >= 0
          && clip.crowd.playerIndex(frames.size() - 1, event.state.hitPlayer) < 0 ? event.state.hitPlayer : -1;
      List<ReplayCrowd.Member> members = record ? new ArrayList<>(current.length) : null;
      for (ReplayCrowd.Observation observation : current) {
        if (observation.look != null && time <= clip.eventTime() && observation.foughtBetween(start, event.time))
          clip.combatants.put(observation.key, RecentDeaths.playerKey(observation.combatant));
        if (!record && (newTarget < 0 || newTarget != observation.key || observation.look == null)) continue;
        int model = observation.npc;
        if (observation.look != null) {
          int index = outfit(clip, observation.look, ReplayClip.MAX_LOOKS - ReplayClip.LEGACY_MAX_LOOKS);
          if (index < 0) continue;
          model = ~index;
          clip.names.remember(observation.key, observation.localLabel, observation.combatLevel);
        }
        ReplayCrowd.Member member = new ReplayCrowd.Member(observation.key, model, observation.actor);
        if (record) members.add(member);
        else {
          ReplayCrowd.Member[] prior = frames.get(frames.size()-1).members;
          int players = 0;
          for (ReplayCrowd.Member m : prior) if (m.model < 0) players++;
          if (players < ReplayCrowd.PLAYER_LIMIT) {
            ReplayCrowd.Member[] merged = java.util.Arrays.copyOf(prior, prior.length+1);
            merged[prior.length] = member;
            frames.set(frames.size()-1, new ReplayCrowd.Frame(last, merged));
          }
        }
      }
      if (last == time) {
        retainHitPlayers(clip, time, members);
        frames.remove(frames.size() - 1);
      }
      if (record && frames.size() < ReplayCrowd.MAX_SNAPSHOTS)
        frames.add(new ReplayCrowd.Frame(time, members.toArray(new ReplayCrowd.Member[0])));
    }
    if (event.time >= start && event.sample.crowdShot != null && clip.crowd.shots.size() < ReplayCrowd.MAX_SHOTS)
      clip.crowd.shots.add(event.sample.crowdShot.at(time));
    return current;
  }

  // A despawn or roster refresh can follow a hitsplat in the same millisecond.
  // Keep only the missing hit recipients for that pose, never across a scene cut.
  private static void retainHitPlayers(ReplayClip clip, int time, List<ReplayCrowd.Member> members) {
    if (time > 0 && clip.sceneAt(time - 1) != clip.sceneAt(time)) return;
    int last = clip.crowd.frames.size() - 1;
    for (int i = clip.frames.size() - 2; i >= 0; i--) {
      ReplayClip.Frame f = clip.frames.get(i);
      if (f.time != time) break;
      int key = f.state.hitPlayer;
      if (key < 0) continue;
      int index = clip.crowd.playerIndex(last, key);
      if (index < 0) continue;
      int players = 0;
      boolean present = false;
      for (ReplayCrowd.Member member : members) {
        if (member.key == key) present = true;
        if (member.model < 0) players++;
      }
      if (players >= ReplayCrowd.PLAYER_LIMIT) break;
      if (!present) members.add(clip.crowd.frames.get(last).members[index]);
    }
  }
}
