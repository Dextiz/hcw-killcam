package se.sandr.killcam;

import static se.sandr.killcam.RecentDeaths.playerKey;
import static se.sandr.killcam.ReplayClip.AFTER;
import static se.sandr.killcam.ReplayClip.BEFORE;
import static se.sandr.killcam.ReplayClip.snapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.Sample;
import se.sandr.killcam.KillCamRuntime.State;
import se.sandr.killcam.ReplayCrowd.Member;

/** Keeps the pre-death buffer until a local HCW loss has been confirmed. */
final class ReplayRecorder {
  static final long CONFIRM_WINDOW = 60000;
  private Deque<Observation> history = new ArrayDeque<>();
  private final List<ReplayClip.Location> sceneChanges = new ArrayList<>();
  private Observation marker;
  private Deque<Observation> beforeLoad;
  private long loadingAt;
  private boolean devDeath;
  static final long LOAD_GRACE_MS = 3000;
  private long restoredSignal = -1;
  private CompletableFuture<ReplayStats> ranking;

  // Only for confirmed events during automatic sharing. Never delay the local save for Hiscores.
  void requestRanking(Function<String, CompletableFuture<ReplayStats>> lookup) {
    if (ranking != null || marker == null || marker.sample.stats == null || marker.sample.test
        || marker.sample.devCapture || !marker.sample.rich || (confirmedAt != signalTime() && pkVictim == null)) return;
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

  @RequiredArgsConstructor
  private static final class Observation {
    final long time;
    final Sample sample;
    final State state;
    final boolean sceneCut; // A synthetic frame reuses the last sample without repeating its events.

    boolean sameSession(Sample other) {
      return other.world == sample.world && other.revision == sample.revision && other.name.equals(sample.name);
    }

    boolean sameMap(Sample other) {
      ActorData a = state.actor, b = other.state.actor;
      if (sample.plane != other.plane || Math.abs(a.x - b.x) > 24 || Math.abs(a.y - b.y) > 24) return false;
      int[] from = sample.chunks, to = other.chunks;
      if (from == null || to == null) return from == to;
      // Instance templates are 5x5 windows centred on the player's current chunk.
      int dx = (b.x >> 3) - (a.x >> 3), dy = (b.y >> 3) - (a.y >> 3);
      if (Math.abs(dx) > 2 || Math.abs(dy) > 2 || from[12] < 0 || to[12] < 0) return false;
      for (int i = 0; i < 25; i++) {
        int x = i / 5 - dx, y = i % 5 - dy;
        if (x >= 0 && x < 5 && y >= 0 && y < 5 && from[i] != to[x * 5 + y]) return false;
      }
      return true;
    }

    ReplayClip.Location location(int offset) {
      return new ReplayClip.Location(offset, sample.plane, state.actor.x, state.actor.y, sample.chunks);
    }
  }

  // After a respawn the client acknowledges the signal, but playback uses the last frame in the fight.
  private long signalTime() {
    return restoredSignal < 0 ? marker.time : restoredSignal;
  }

  void confirm(long now, long death) {
    if (now >= death && now - death <= CONFIRM_WINDOW
        && ((marker != null && signalTime() == death)
            || (pendingDeath != null && pendingAt == death))) confirmedAt = death;
  }

  void nameKiller(long now, String victim, String killer) {
    announcedVictim = playerKey(victim);
    announcedKiller = playerKey(killer);
    announcementAt = now;
  }

  private ReplayClip withKiller(ReplayClip clip, long death) {
    if (announcedVictim != null && announcedVictim.equals(playerKey(clip.name))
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
    restoredSignal = -1;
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

  // Keep the fight out of reach until the first sample identifies the new scene.
  void loading(long now) {
    Observation last = history.peekLast();
    if (marker == null && last != null && now >= last.time && now - last.time <= LOAD_GRACE_MS) {
      beforeLoad = history;
      history = new ArrayDeque<>();
      loadingAt = now;
    } else if (marker != null || last != null) leave(now);
  }

  private void expireLoad(long now) {
    if (beforeLoad != null && now - beforeLoad.getLast().time > LOAD_GRACE_MS) {
      beforeLoad = null;
      holdPkHistoryUntil = 0;
    }
  }

  private void resumeMap(long now, Sample sample) {
    expireLoad(now);
    if (beforeLoad == null) return;
    Observation last = beforeLoad.getLast();
    boolean same = now >= loadingAt && last.sameSession(sample) && last.sample.hcw == sample.hcw
        && last.sample.kind == sample.kind && last.sample.devCapture == sample.devCapture;
    if (same && history.isEmpty() && last.sameMap(sample)) {
      history = beforeLoad;
      beforeLoad = null;
    } else if (!last.sample.ordinaryDev()) {
      // Keep the new scene separate while a personal death signal may still arrive.
      // The new position can arrive a tick before HP recovers.
      boolean respawn = sample.state.hp > 0 ? last.state.hp == 0 || sample.deathDuringLoad
          : last.state.hp == 0 && sample.deathDuringLoad;
      if (same && now > last.time && sample.hcw && !sample.test && !last.sample.test && respawn
          && (history.isEmpty() || history.getLast().sameMap(sample))) return;
      beforeLoad = null;
      holdPkHistoryUntil = 0;
    }
  }

  boolean localDeath(long now, int world, String name) {
    expireLoad(now);
    if (marker != null) return false;
    Observation last = (beforeLoad == null ? history : beforeLoad).peekLast();
    if (last == null || !last.sample.ordinaryDev() || last.sample.world != world
        || name != null && !name.equals(last.sample.name) || now < last.time
        || now - last.time > LOAD_GRACE_MS) return false;
    restoreDeath(last, now, true);
    return true;
  }

  private void restoreDeath(Observation last, long now, boolean local) {
    Deque<Observation> afterLoad = null;
    if (beforeLoad != null) {
      afterLoad = history;
      history = beforeLoad;
      beforeLoad = null;
    }
    history.removeLast();
    marker = new Observation(last.time, last.sample, snapshot(last.state, 0, true, false), false);
    history.addLast(marker);
    devDeath = local;
    if (!local) {
      restoredSignal = now;
      pendingDeath = null;
    }
    leave(Math.max(last.time + 1, afterLoad == null ? now : loadingAt));
    if (afterLoad != null) {
      for (Observation event : afterLoad) sample(event.time, event.sample);
    }
  }

  void leave(long now) {
    beforeLoad = null;
    if (marker == null) {
      resetCapture();
    } else if (!left) {
      Observation last = history.peekLast();
      if (last != null)
        history.addLast(new Observation(now, last.sample, snapshot(last.state, last.state.hp, false, true), true));
      left = true;
    }
  }

  boolean sample(long now, Sample sample) {
    return sample(now, sample, null);
  }

  boolean recordingPkOf(String victim) {
    return pkVictim != null && playerKey(pkVictim).equals(playerKey(victim));
  }

  ReplayRecorder forkForPk(long now, Sample sample, String victim) {
    resumeMap(now, sample);
    if (!sample.hcw || history.isEmpty()) return null;
    String key = playerKey(victim);
    if (key == null) return null;
    // The local ActorDeath can precede chat. Use it as the clock, but never as proof
    // of a kill. Only the matching broadcast can start this separate recording.
    Observation fallen = null;
    for (Iterator<Observation> it = history.descendingIterator(); it.hasNext();) {
      Observation o = it.next();
      if (o.time < now - PK_ANNOUNCEMENT_GRACE) break;
      if (o.time <= now && key.equals(o.sample.fallenOpponent) && o.sample.hcw
          && o.sameSession(sample)) {
        fallen = o;
        break;
      }
    }
    // Several game events can reuse one crowd sample. Reuse must never extend the PK window.
    long end = fallen == null ? now : fallen.time;
    long start = end - BEFORE;
    boolean observed = history.stream().filter(event -> event.time >= start && event.time <= end)
        .anyMatch(event -> event.sample.crowd != null && java.util.Arrays.stream(event.sample.crowd)
            .anyMatch(actor -> actor.foughtBetween(start, event.time)
                && key.equals(playerKey(actor.combatant))));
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
    resumeMap(now, sample);
    boolean normalCapture = sample.hcw || sample.devCapture || sample.kind != ReplayDetails.HCW;
    if (!normalCapture && marker == null) return false;
    boolean restored = beforeLoad != null && sample.hcw && sample.death && !beforeLoad.getLast().sample.ordinaryDev();
    if (restored) {
      restoreDeath(beforeLoad.getLast(), now, false);
    } else if (beforeLoad != null && beforeLoad.getLast().sample.ordinaryDev()) {
      Observation prior = beforeLoad.peekLast();
      if (!sample.ordinaryDev() || !prior.sameSession(sample)) beforeLoad = null;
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
      if (!last.sameSession(sample) || sample.plane != last.sample.plane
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
    boolean death = !restored && sample.death && (sample.hcw || sample.kind != ReplayDetails.HCW || ordinary);
    boolean test = sample.test && sample.devCapture;
    State state = death ? snapshot(sample.state, 0, sample.state.visible, false) : sample.state;
    Observation event = new Observation(now, sample, state, false);
    if (left) {
      if (marker == null || now <= marker.time || now > marker.time + AFTER
          || !marker.sameSession(sample)
          || state.hp == 0 || sceneChanges.size() >= ReplayClip.MAX_SCENE_CHANGES) return restored;
      int time = (int) (now - marker.time + BEFORE);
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
      long start = now - BEFORE;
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
                map.time == candidate.time - marker.time + BEFORE))) {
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
    return restored || marker == event;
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
    if (marker == null || now < marker.time + AFTER) return null;
    long death = marker.time, signal = signalTime(), start = death - BEFORE, end = death + AFTER;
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
      State clean = snapshot(f.state, f.state.hp, f.state.visible, false);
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
    if (clip.test || clip.pkVictim != null || confirmedAt == signal) {
      confirmedAt = -1;
      return withKiller(clip, death);
    }
    if (now - signal <= CONFIRM_WINDOW) {
      pendingDeath = clip;
      pendingAt = signal;
    }
    return null;
  }

  private static OverheadData add(ReplayClip clip, Observation event, long start, OverheadData icons,
      ReplayLoot.Recorder loot) {
    int outfit = outfit(clip, event.sample.look, ReplayClip.MAX_LOOKS);
    int time = (int) Math.max(0, event.time - start);
    State state = event.state;
    if (event.time < start) state = snapshot(state, state.hp, state.visible, true);
    clip.frames.add(new ReplayClip.Frame(time, outfit, state));
    ReplayLevels.State levels = event.sceneCut ? null : event.sample.levels;
    ReplayLevels.State previous = clip.levels.at(time);
    if (clip.pkVictim == null && state.hp == 0 && levels != null && time == clip.eventTime() && levels.current(1) != 0) {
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
      List<Member> members = record ? new ArrayList<>(current.length) : null;
      for (ReplayCrowd.Observation observation : current) {
        if (observation.look != null && time <= clip.eventTime() && observation.foughtBetween(start, event.time))
          clip.combatants.put(observation.key, playerKey(observation.combatant));
        if (!record) {
          if (observation.look == null || observation.key != event.state.hitPlayer) continue;
          int index = clip.crowd.playerIndex(frames.size() - 1, observation.key);
          if (index >= 0) {
            Member[] prior = frames.get(frames.size() - 1).members;
            Member old = prior[index];
            int fill = observation.actor.playerBar;
            if (fill >= 0 && fill != old.actor.playerBar)
              prior[index] = new Member(old.key, old.model, old.actor.withBar(fill, time - last, old.actor.barAt(0)));
            continue;
          }
        }
        int model = observation.npc;
        if (observation.look != null) {
          int index = outfit(clip, observation.look, ReplayClip.MAX_LOOKS - ReplayClip.LEGACY_MAX_LOOKS);
          if (index < 0) continue;
          model = ~index;
          clip.names.remember(observation.key, observation.localLabel, observation.combatLevel);
        }
        ActorData actor = observation.actor;
        if (!record && actor.playerBar >= 0) actor = actor.withBar(actor.playerBar, time - last, -1);
        Member member = new Member(observation.key, model, actor);
        if (record) members.add(member);
        else {
          Member[] prior = frames.get(frames.size()-1).members;
          int players = 0;
          for (Member m : prior) if (m.model < 0) players++;
          if (players < ReplayCrowd.PLAYER_LIMIT) {
            Member[] merged = java.util.Arrays.copyOf(prior, prior.length+1);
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
        frames.add(new ReplayCrowd.Frame(time, members.toArray(new Member[0])));
    }
    if (!event.sceneCut && event.time >= start && event.sample.crowdShot != null && clip.crowd.shots.size() < ReplayCrowd.MAX_SHOTS)
      clip.crowd.shots.add(event.sample.crowdShot.at(time));
    return current;
  }

  // A despawn or roster refresh can follow a hitsplat in the same millisecond.
  // Keep only the missing hit recipients for that pose, never across a scene cut.
  private static void retainHitPlayers(ReplayClip clip, int time, List<Member> members) {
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
      for (Member member : members) {
        if (member.key == key) present = true;
        if (member.model < 0) players++;
      }
      if (players >= ReplayCrowd.PLAYER_LIMIT) break;
      if (!present) members.add(clip.crowd.frames.get(last).members[index]);
    }
  }
}
