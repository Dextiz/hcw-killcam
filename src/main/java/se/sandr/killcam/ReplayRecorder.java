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

final class ReplayRecorder {
  static final long CONFIRM_WINDOW = 60000;
  private Deque<Sample> history = new ArrayDeque<>();
  private CaptureEvent capture;
  private Deque<Sample> beforeLoad;
  private long loadingAt;
  static final long LOAD_GRACE_MS = 3000;
  private final LocalLife localLife=new LocalLife();
  @RequiredArgsConstructor
  private static final class CaptureEvent {
    final Sample marker;
    final long signal;
    final boolean ordinary;
    final String victim;
    final int victimTotal;
    CompletableFuture<ReplayStats> ranking;
    final List<ReplayClip.Location> scenes = new ArrayList<>();
    boolean gap;
    int hpBeforeDeath;

    boolean canResume(Sample next) {
      return next.time > marker.time && next.time <= marker.time + AFTER
          && marker.sameSession(next) && next.state.visible && next.state.hp > 0
          && scenes.size() < ReplayClip.MAX_SCENE_CHANGES;
    }

    void resume(Sample next) {
      int offset = (int) (next.time - marker.time + BEFORE);
      int last = scenes.size() - 1;
      if (last >= 0 && scenes.get(last).time == offset) scenes.remove(last);
      scenes.add(next.location(offset));
      gap = false;
    }

    CaptureEvent(Sample marker, long signal, boolean ordinary) {
      this(marker, signal, ordinary, null, 0);
    }
  }

  void requestRanking(Function<String, CompletableFuture<ReplayStats>> lookup) {
    CaptureEvent event = capture;
    if (event == null || event.ranking != null) return;
    Sample sample = event.marker;
    if (sample.stats == null || sample.test || sample.devCapture || !sample.rich
        || confirmedAt != event.signal && event.victim == null) return;
    try {
      event.ranking = lookup.apply(sample.name).exceptionally(failed -> null);
    } catch (RuntimeException unavailable) {
      event.ranking = CompletableFuture.completedFuture(null);
    }
  }
  private long confirmedAt = -1;
  private Pending pending;

  @RequiredArgsConstructor
  private static final class Pending {
    final ReplayClip clip;
    final long signal;
  }
  private static final long PK_ANNOUNCEMENT_GRACE = 3000;
  private long holdPkHistoryUntil;
  private String announcedVictim, announcedKiller;
  private long announcementAt;

  boolean confirm(long now, long death) {
    if (now < death || now - death > CONFIRM_WINDOW
        || !(capture != null && capture.signal == death || pending != null && pending.signal == death)) return false;
    confirmedAt = death;
    return true;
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
    capture = null;
    holdPkHistoryUntil = 0;
  }

  void reset() {
    resetCapture();
    localLife.clear();
    pending = null;
    confirmedAt = -1;
    announcedVictim = announcedKiller = null;
  }

  void loading(long now) {
    Sample last = history.peekLast();
    if (capture == null && last != null && now >= last.time && now - last.time <= LOAD_GRACE_MS) {
      beforeLoad = history;
      history = new ArrayDeque<>();
      loadingAt = now;
    } else if (capture != null || last != null) leave(now);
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
    Sample last = beforeLoad.getLast();
    boolean same = now >= loadingAt && last.sameSession(sample) && last.hcw == sample.hcw
        && last.kind == sample.kind && last.devCapture == sample.devCapture;
    if (same && history.isEmpty() && last.sameMap(sample)) {
      history = beforeLoad;
      beforeLoad = null;
    } else if (!last.ordinaryDev()) {
      boolean respawn = sample.state.hp > 0 ? last.state.hp == 0 || sample.deathDuringLoad
          : last.state.hp == 0 && sample.deathDuringLoad;
      if (same && now > last.time && sample.hcw && !sample.test && !last.test && respawn
          && (history.isEmpty() || history.getLast().sameMap(sample))) return;
      beforeLoad = null;
      holdPkHistoryUntil = 0;
    }
  }

  boolean localDeath(long now, int world, String name) {
    expireLoad(now);
    if (capture != null) return false;
    Sample last = (beforeLoad == null ? history : beforeLoad).peekLast();
    if (last == null || !last.ordinaryDev() || last.world != world
        || name != null && !name.equals(last.name) || now < last.time
        || now - last.time > LOAD_GRACE_MS || localLife.duplicateDuringLoad(last,now,beforeLoad!=null)) return false;
    restoreDeath(last, now, true);
    return true;
  }

  private void restoreDeath(Sample last, long now, boolean local) {
    Deque<Sample> afterLoad = null;
    if (beforeLoad != null) {
      afterLoad = history;
      history = beforeLoad;
      beforeLoad = null;
    }
    history.removeLast();
    Sample marker = last.project(last.time, snapshot(last.state, 0, true, false), false);
    history.addLast(marker);
    capture = new CaptureEvent(marker, local ? marker.time : now, local);
    if (local) localLife.start(last, last.time);
    else pending = null;
    leave(Math.max(last.time + 1, afterLoad == null ? now : loadingAt));
    if (afterLoad != null) {
      for (Sample event : afterLoad) sample(event);
    }
  }

  void leave(long now) {
    beforeLoad = null;
    if (capture == null) {
      resetCapture();
    } else if (!capture.gap) {
      Sample last = history.peekLast();
      if (last != null)
        history.addLast(last.project(now, snapshot(last.state, last.state.hp, false, true), true));
      capture.gap = true;
    }
  }

  boolean sample(long now, Sample sample) { return sample(sample.at(now)); }

  boolean sample(Sample sample) { return append(sample).marked; }

  @RequiredArgsConstructor
  enum Recorded {
    DROPPED(false, false), CAPACITY(false, false), STORED(false, true), MARKED(true, true), RESTORED(true, false);
    final boolean marked, stored;
  }

  Recorded append(Sample sample) { return append(sample, null, 0); }

  boolean recordingPkOf(String victim) {
    return capture != null && capture.victim != null && playerKey(capture.victim).equals(playerKey(victim));
  }

  ReplayRecorder forkForPk(long now, Sample sample, String victim) { return forkForPk(sample.at(now), victim); }

  ReplayRecorder forkForPk(Sample sample, String victim) {
    long now = sample.time;
    resumeMap(now, sample);
    if (!sample.hcw || history.isEmpty()) return null;
    String key = playerKey(victim);
    if (key == null) return null;
    Sample fallen = null;
    for (Iterator<Sample> it = history.descendingIterator(); it.hasNext();) {
      Sample o = it.next();
      if (o.time < now - PK_ANNOUNCEMENT_GRACE) break;
      if (o.time <= now && key.equals(o.fallenOpponent) && o.hcw
          && o.sameSession(sample)) {
        fallen = o;
        break;
      }
    }
    if (fallen == null) fallen = observedKnockout(sample, key);
    long end = fallen == null ? now : fallen.time;
    long start = end - BEFORE;
    boolean observed = history.stream().filter(event -> event.time >= start && event.time <= end)
        .anyMatch(event -> event.crowd != null && java.util.Arrays.stream(event.crowd)
            .anyMatch(actor -> actor.foughtBetween(start, event.time)
                && key.equals(playerKey(actor.combatant))));
    if (!observed) return null;
    ReplayRecorder pk = new ReplayRecorder();
    pk.history.addAll(history);
    if (fallen != null) {
      pk.capture = new CaptureEvent(fallen, fallen.time, false, victim, sample.pkVictimTotalLevel);
      pk.sample(sample);
      return pk;
    }
    return pk.append(sample, victim, sample.pkVictimTotalLevel).marked ? pk : null;
  }

  private Sample observedKnockout(Sample announcement, String victim) {
    long earliest = announcement.time - PK_ANNOUNCEMENT_GRACE;
    int maxGap = ReplayCrowd.SAMPLE_MS * 2;
    int target = -1;
    ReplayCrowd.Observation previous = null;
    ReplayCrowd.Observation[] roster = null;
    Sample fallen = null, alive = null;
    var it = history.iterator();
    Sample frame;
    do {
      frame = it.hasNext() ? it.next() : announcement;
      if (frame.time < earliest - maxGap) continue;
      if (!frame.hcw || !frame.sameSession(announcement) || frame.sceneCut
          || frame.time > announcement.time) return null;
      if (frame.crowd == roster) continue;
      roster = frame.crowd;
      if (roster == null) {
        previous = null;
        continue;
      }
      boolean present = false;
      for (var actor : roster) {
        if (actor.look == null) continue;
        boolean named = actor.localLabel != null && victim.equals(playerKey(actor.localLabel));
        boolean fought = actor.combatant != null && victim.equals(playerKey(actor.combatant));
        if (!named && !fought) {
          if (target >= 0 && actor.key == target) return null;
          continue;
        }
        if (present || actor.key < 0 || target >= 0 && target != actor.key
            || actor.localLabel != null && !named || actor.combatant != null && !fought) return null;
        present = true;
        target = actor.key;
        if (actor.observedAt != frame.time) {
          if (actor != previous) previous = null;
          continue;
        }
        int fill = actor.actor.playerBar;
        if (actor.actor.barDelay != 0 || fill > ReplayPrecision.BAR_WIDTH) return null;
        if (fill > 0) {
          if (fallen != null) return null;
          previous = actor;
          alive = frame;
        } else {
          if (fill == 0 && frame != announcement && frame.time >= earliest && previous != null
              && frame.time >= previous.observedAt && frame.time - previous.observedAt <= maxGap
              && (previous.combatant != null || fought) && frame.sameMap(alive)
              && frame.sameMap(announcement)) fallen = frame;
          previous = null;
        }
      }
      if (!present) previous = null;
    } while (frame != announcement);
    return fallen;
  }

  private Recorded append(Sample sample, String victim, int victimTotal) {
    long now = sample.time;
    if(localLife.observe(sample,now))return Recorded.DROPPED;
    resumeMap(now, sample);
    boolean normalCapture = sample.hcw || sample.devCapture || sample.kind != ReplayDetails.HCW;
    if (!normalCapture && capture == null) return Recorded.DROPPED;
    boolean restored = beforeLoad != null && sample.hcw && sample.death && !beforeLoad.getLast().ordinaryDev();
    if (restored) {
      restoreDeath(beforeLoad.getLast(), now, false);
    } else if (beforeLoad != null && beforeLoad.getLast().ordinaryDev()) {
      Sample prior = beforeLoad.peekLast();
      if (!sample.ordinaryDev() || !prior.sameSession(sample)) beforeLoad = null;
      else if (sample.death && sample.state.hp > 0 && (sample.plane != prior.plane
          || Math.abs(sample.state.actor.x - prior.state.actor.x) > 24
          || Math.abs(sample.state.actor.y - prior.state.actor.y) > 24)) {
        if (localDeath(now, sample.world, sample.name)) return Recorded.RESTORED;
      }
    }
    Sample last = history.peekLast();
    if (last != null) {
      ActorData actor = sample.state.actor, previous = last.state.actor;
      int distance = Math.max(Math.abs(actor.x - previous.x), Math.abs(actor.y - previous.y));
      boolean respawn = capture != null && last.state.hp == 0
          && sample.state.hp > 0 && distance > 2;
      boolean remapped = (capture == null || !capture.gap && now > capture.marker.time)
          && (last.instance != sample.instance || last.chunks != sample.chunks)
          && (last.instance != null && sample.instance != null
              ? !last.instance.sameLayout(sample.instance) : !last.sameMap(sample));
      if (!last.sameSession(sample) || sample.plane != last.plane
          || distance > 24 || respawn || remapped) {
        leave(now);
        if (!normalCapture && capture == null) return Recorded.DROPPED;
      }
    }
    boolean ordinary = sample.ordinaryDev() && sample.death;
    if (ordinary && capture != null && capture.marker.test && capture.marker.devCapture
        && !capture.marker.hcw && capture.scenes.isEmpty() && !capture.gap) capture = null;
    if (ordinary && capture != null && capture.ordinary) return Recorded.DROPPED;
    boolean death = !restored && sample.death && (sample.hcw || sample.kind != ReplayDetails.HCW || ordinary);
    boolean test = sample.test && sample.devCapture;
    boolean staleHp = capture != null && capture.hpBeforeDeath > 0 && sample.state.hp == capture.hpBeforeDeath
        && sample.state.hp != sample.state.max_hp
        && last != null && last.state.hp == 0 && !capture.gap && capture.scenes.isEmpty()
        && now >= capture.marker.time && now - capture.marker.time < ReplayCrowd.SAMPLE_MS;
    State state = death || staleHp ? snapshot(sample.state, 0, sample.state.visible, false) : sample.state;
    Sample event = sample.project(now, state, false);
    if (capture != null && capture.gap && !capture.canResume(event)) return restored ? Recorded.RESTORED : Recorded.DROPPED;
    if (death) pending = null;
    if (capture == null && (death || test || victim != null)) {
      capture = new CaptureEvent(event, now, ordinary, victim, victimTotal);
      if (death && victim == null && !test)
        capture.hpBeforeDeath = sample.state.hp > 0 || history.isEmpty() ? sample.state.hp : history.getLast().state.hp;
      beforeLoad = null;
      if (ordinary) localLife.start(sample, now);
    }
    if (capture == null) {
      if (sample.hcw && sample.fallenOpponent != null) holdPkHistoryUntil = now + PK_ANNOUNCEMENT_GRACE;
      long start = now - BEFORE;
      if (holdPkHistoryUntil != 0 && now <= holdPkHistoryUntil) start -= PK_ANNOUNCEMENT_GRACE;
      while (history.size() > 1) {
        Iterator<Sample> samples = history.iterator();
        samples.next();
        if (samples.next().time >= start) break;
        history.removeFirst();
      }
    }
    if (history.size() >= ReplayClip.MAX_FRAMES - 1) {
      Sample previous = null;
      Iterator<Sample> it = history.iterator();
      while (it.hasNext()) {
        Sample candidate = it.next();
        if (previous != null && (capture == null || candidate != capture.marker) && candidate.state.hit == null
            && candidate.state.shot == null && candidate.crowdShot == null
            && previous.state.visible == candidate.state.visible && previous.state.hp == candidate.state.hp
            && previous.look.sameAs(candidate.look)
            && (capture == null || capture.scenes.stream().noneMatch(map ->
                map.time == candidate.time - capture.marker.time + BEFORE))) {
          it.remove();
          break;
        }
        previous = candidate;
      }
      if (history.size() >= ReplayClip.MAX_FRAMES - 1) {
        if (capture == null || event != capture.marker) return restored ? Recorded.RESTORED : Recorded.CAPACITY;
        history.removeFirst();
      }
    }
    history.addLast(event);
    if (capture != null && capture.gap) capture.resume(event);
    return restored || capture != null && capture.marker == event ? Recorded.MARKED : Recorded.STORED;
  }

  boolean recordingEvent() { return capture != null; }

  ReplayClip finish(long now) {
    expireLoad(now);
    if (pending != null) {
      Pending completed = pending;
      if (confirmedAt == completed.signal) {
        pending = null;
        confirmedAt = -1;
        return withKiller(completed.clip, completed.signal);
      }
      if (now - completed.signal > CONFIRM_WINDOW) {
        pending = null;
        if (completed.clip.kind != ReplayDetails.HCW) {
          completed.clip.unconfirmed = true;
          return completed.clip;
        }
      }
    }
    if (capture == null || now < capture.marker.time + AFTER) return null;
    Sample marker = capture.marker;
    long death = marker.time, signal = capture.signal, start = death - BEFORE, end = death + AFTER;
    ReplayClip clip = new ReplayClip();
    clip.recordedAt = death;
    clip.tenFour = true;
    clip.name = marker.name;
    clip.kind = marker.kind;
    clip.pkVictim = capture.victim;
    clip.revision = marker.revision;
    clip.stats = marker.stats;
    if (capture.ranking != null && clip.stats != null) clip.stats = clip.stats.withRanking(capture.ranking.getNow(null));
    clip.items = marker.items;
    if (capture.victim != null) clip.archiveTotalLevel = capture.victimTotal;
    clip.bank = capture.victim == null ? marker.bank : null;
    clip.devDeath = capture.ordinary;
    clip.test = marker.test || capture.ordinary;
    clip.normalWorld = !marker.hcw;
    clip.origin = marker.location(0);
    clip.sceneChanges.addAll(capture.scenes);
    int crowdLookLimit = reservePlayerLooks(clip, marker, start, end);
    OverheadData icons = new OverheadData();
    icons.player = new int[0][];
    icons.npc = new int[0][];
    boolean expanded = history.stream().anyMatch(event -> event.time <= end && event.time >= start
        && (event.crowdShot != null || hasCrowd(event.crowd)));
    ReplayCrowd.Observation[] previousCrowd = null;
    ReplayLoot.Recorder loot = new ReplayLoot.Recorder();
    Sample seed = null;
    for (Sample event : history) {
      if (event.time < start) {
        seed = event;
        continue;
      }
      if (event.time > end) break;
      if (seed != null && event.time > start) {
        icons = add(clip, seed, start, icons, loot);
        if (expanded) previousCrowd = addCrowd(clip, seed, start, previousCrowd, crowdLookLimit);
      }
      seed = null;
      icons = add(clip, event, start, icons, loot);
      if (expanded) previousCrowd = addCrowd(clip, event, start, previousCrowd, crowdLookLimit);
    }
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
    if (marker.pov != null) {
      clip.pov = marker.pov.take(start,clip.availableFrom);
      clip.incompletePov = clip.pov == null || clip.pov.row(PovTrack.CAM, clip.availableFrom) == null;
    }
    if (clip.stats != null || !clip.levels.empty()) {
      clip.stats = ReplayStats.forClip(clip);
    }
    if (clip.stats != null) {
      clip.profile = clip.stats.snapshot();
      if (capture.victim == null) clip.archiveTotalLevel = clip.stats.total;
    }
    clip.rich = clip.availableFrom > 0 || marker.rich;
    clip.localMotion = clip.rich || marker.devCapture && clip.pkVictim == null && (!clip.arena.frames.isEmpty()
        || clip.frames.stream().anyMatch(frame -> frame.state.actor.motion != null
            || frame.state.npc != null && frame.state.npc.actor.motion != null));
    resetCapture();
    if (clip.test || clip.pkVictim != null || confirmedAt == signal) {
      confirmedAt = -1;
      return withKiller(clip, death);
    }
    if (now - signal <= CONFIRM_WINDOW) {
      pending = new Pending(clip, signal);
    }
    return null;
  }

  private int reservePlayerLooks(ReplayClip clip, Sample marker, long start, long end) {
    int limit = ReplayClip.MAX_LOOKS - ReplayClip.LEGACY_MAX_LOOKS;
    if (history.size() <= ReplayClip.LEGACY_MAX_LOOKS) return limit;
    CacheRequest.Look last = null;
    int changes = 0;
    for (Sample sample : history) {
      if (sample.time < start || sample.time > end || last != null && sample.look.sameAs(last))
        continue;
      last = sample.look;
      if (++changes >= ReplayClip.LEGACY_MAX_LOOKS) break;
    }
    if (changes < ReplayClip.LEGACY_MAX_LOOKS) return limit;
    outfit(clip, marker.look, ReplayClip.MAX_LOOKS);
    for (Sample sample : history)
      if (sample.time >= start && sample.time <= end) outfit(clip, sample.look, ReplayClip.MAX_LOOKS);
    return ReplayClip.MAX_LOOKS;
  }

  private static OverheadData add(ReplayClip clip, Sample event, long start, OverheadData icons,
      ReplayLoot.Recorder loot) {
    int outfit = outfit(clip, event.look, ReplayClip.MAX_LOOKS);
    if (outfit < 0) outfit = clip.frames.isEmpty() ? 0 : clip.frames.get(clip.frames.size()-1).look;
    int time = (int) Math.max(0, event.time - start);
    State state = event.state;
    if (event.time < start) state = snapshot(state, state.hp, state.visible, true);
    int sinceMarker = time - clip.eventTime();
    boolean stillDead = sinceMarker > 0 && sinceMarker < ReplayCrowd.SAMPLE_MS && clip.sceneAt(time) == 0
        && (state.hp == 0 || state.hit != null && state.hitPlayer < 0 && !ReplayClip.npcHit(state.hit))
        && !clip.frames.isEmpty() && clip.frames.get(clip.frames.size()-1).state.hp == 0;
    boolean death = clip.pkVictim == null && (!clip.test || clip.devDeath) && (sinceMarker == 0 || stillDead);
    if (death && state.hp != 0) state = snapshot(state, 0, state.visible, false);
    clip.frames.add(new ReplayClip.Frame(time, outfit, state));
    ReplayLevels.State levels = event.sceneCut ? null : event.levels;
    ReplayLevels.State previous = clip.levels.at(time);
    if (death && levels == null) levels = previous;
    if (levels != null) {
      boolean regressed = previous != null && levels.total < previous.total;
      if (regressed) levels = previous;
      if (death && levels.current(1) != 0) {
        byte[] values = levels.levels.clone();
        values[3] = 0;
        levels = new ReplayLevels.State(values, levels.total);
      }
    }
    clip.levels.observe(time, levels);
    loot.observe(clip, time, state.visible ? event.loot : List.of());
    if (event.arena != null && (event.rich || clip.pkVictim == null)) {
      clip.arena.observe(time, state.visible ? event.arena : ReplayArena.Snapshot.EMPTY);
    }
    if (event.overheads.changedFrom(icons)) {
      icons = event.overheads;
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

  private static boolean newEffects(ReplayPrecision.Spot[] before, ReplayPrecision.Spot[] now) {
    if (now == before || now == null || now.length == 0) return false;
    if (before == null || before.length != now.length) return true;
    for (int i = 0; i < now.length; i++)
      if (before[i].id != now[i].id || before[i].frame != now[i].frame || before[i].height != now[i].height)
        return true;
    return false;
  }

  private static boolean needsCombatFrame(ReplayClip clip, Sample event, int time) {
    var crowd = clip.crowd;
    int last = crowd.frames.size() - 1;
    int reserve = clip.duration / ReplayCrowd.SAMPLE_MS - time / ReplayCrowd.SAMPLE_MS
        + clip.sceneChanges.size() - clip.sceneAt(time);
    if (crowd.frames.size() + reserve >= ReplayCrowd.MAX_SNAPSHOTS) return false;
    var priorFrame = crowd.frames.get(last);
    var primary = clip.frames.get(clip.frameAt(priorFrame.time)).state.npc;
    if (primary != null && primary.crowdKey >= 0
        && (event.state.npc == null || primary.crowdKey != event.state.npc.crowdKey)) return true;
    int visible = 0;
    for (Member member : priorFrame.members)
      if (member.model < 0 && member.actor.playerBar >= 0) visible++;
    for (var observation : event.crowd) {
      if (observation.look == null) continue;
      int index = crowd.playerIndex(last, observation.key);
      if (index < 0) continue;
      Member prior = crowd.frames.get(last).members[index];
      ActorData actor = prior.actor;
      if (actor.playerBar >= 0) visible--;
      if (observation.key == event.state.hitPlayer && (actor.seq != observation.actor.seq
          || newEffects(actor.spots, observation.actor.spots)
          || !observation.look.sameAs(clip.looks.get(~prior.model)))) return true;
      int fill = observation.actor.playerBar;
      if (fill != actor.playerBar && (fill < 0 || actor.barDelay > 0)) return true;
    }
    return visible > 0;
  }

  private static ReplayCrowd.Observation[] addCrowd(ReplayClip clip, Sample event, long start,
      ReplayCrowd.Observation[] previous, int crowdLookLimit) {
    int time = (int) Math.max(0, event.time - start);
    ReplayCrowd.Observation[] current = event.crowd;
    List<ReplayCrowd.Frame> frames = clip.crowd.frames;
    if (current != null && current != previous && (current.length > 0 || !frames.isEmpty())) {
      int last = frames.isEmpty() ? -1 : frames.get(frames.size() - 1).time;
      boolean record = last < 0 || last == time || last / ReplayCrowd.SAMPLE_MS != time / ReplayCrowd.SAMPLE_MS
          || clip.sceneAt(last) != clip.sceneAt(time) || needsCombatFrame(clip, event, time);
      List<Member> members = record ? new ArrayList<>(current.length) : null;
      for (ReplayCrowd.Observation observation : current) {
        if (observation.look != null && time <= clip.eventTime() && observation.foughtBetween(start, event.time))
          clip.combatants.put(observation.key, playerKey(observation.combatant));
        if (!record) {
          if (observation.look == null) continue;
          int index = clip.crowd.playerIndex(frames.size() - 1, observation.key);
          if (index >= 0) {
            Member[] prior = frames.get(frames.size() - 1).members;
            Member old = prior[index];
            int fill = observation.actor.playerBar;
            if (fill >= 0 && fill != old.actor.playerBar)
              prior[index] = new Member(old.key, old.model, old.actor.withBar(fill, time - last, old.actor.barAt(0)));
            continue;
          }
          if (observation.key != event.state.hitPlayer) continue;
        }
        int model = observation.npc;
        if (observation.look != null) {
          int index = outfit(clip, observation.look, crowdLookLimit);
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
    if (!event.sceneCut && event.time >= start && event.crowdShot != null && clip.crowd.shots.size() < ReplayCrowd.MAX_SHOTS)
      clip.crowd.shots.add(event.crowdShot.at(time));
    return current;
  }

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
