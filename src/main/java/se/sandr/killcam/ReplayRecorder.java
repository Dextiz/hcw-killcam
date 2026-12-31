package se.sandr.killcam;

import static se.sandr.killcam.RecentDeaths.playerKey;
import static se.sandr.killcam.ReplayClip.*;
import static se.sandr.killcam.ReplayCrowd.*;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import se.sandr.killcam.KillCamRuntime.Sample;

final class ReplayRecorder {
  static final long CONFIRM_WINDOW = 60000, LOAD_GRACE_MS = 3000;
  private static final long PK_GRACE = 3000, PK_HISTORY = 6000;

  @RequiredArgsConstructor
  enum Recorded {
    DROPPED(false), CAPACITY(false), STORED(false), MARKED(true), RESTORED(true);
    final boolean marked;
  }

  private ArrayDeque<Sample> history = new ArrayDeque<>(), parked;
  private long loadingAt, holdUntil, signal, pendingSignal, confirmedAt = -1, announcedAt;
  private String victim, killer;
  private Sample marker;
  private ReplayClip clip, pending;
  private CompletableFuture<ReplayStats> ranking;
  private boolean gap;
  private int priorHp;

  boolean recordingEvent() { return clip != null; }

  boolean recordingPkOf(String name) {
    return clip != null && clip.pkVictim != null && playerKey(clip.pkVictim).equals(playerKey(name));
  }

  private void clearWindow() {
    history.clear();
    parked = null;
    holdUntil = 0;
    marker = null;
    clip = null;
    ranking = null;
  }

  void reset() {
    clearWindow();
    pending = null;
    confirmedAt = -1;
    victim = killer = null;
  }

  private void start(Sample sample, long time, String opponent, int total) {
    marker = sample;
    signal = time;
    clip = new ReplayClip(sample, opponent, total);
    ranking = null;
    gap = false;
    priorHp = 0;
  }

  void requestRanking(Function<String, CompletableFuture<ReplayStats>> lookup) {
    if (clip == null || ranking != null || marker.stats == null || !marker.rich
        || confirmedAt != signal && clip.pkVictim == null) return;
    try {
      ranking = lookup.apply(marker.name).exceptionally(failed -> null);
    } catch (RuntimeException unavailable) {
      ranking = CompletableFuture.completedFuture(null);
    }
  }

  boolean confirm(long now, long death) {
    if (now < death || now - death > CONFIRM_WINDOW
        || !(clip != null && signal == death || pending != null && pendingSignal == death)) return false;
    confirmedAt = death;
    return true;
  }

  void nameKiller(long now, String victim, String killer) {
    this.victim = playerKey(victim);
    this.killer = playerKey(killer);
    announcedAt = now;
  }

  private ReplayClip release(ReplayClip result, long death) {
    confirmedAt = -1;
    if (victim != null && victim.equals(playerKey(result.name))
        && announcedAt >= death - PK_GRACE && announcedAt <= death + CONFIRM_WINDOW) {
      result.killer = killer;
      victim = killer = null;
    }
    return result;
  }

  void leave(long now) {
    parked = null;
    if (clip == null) clearWindow();
    else if (!gap) {
      var last = history.peekLast();
      if (last != null) history.add(last.project(now, snapshot(last.state, last.state.hp, false, true), true));
      gap = true;
    }
  }

  void loading(long now) {
    var last = history.peekLast();
    if (clip == null && last != null && now >= last.time && now - last.time <= LOAD_GRACE_MS) {
      parked = history;
      history = new ArrayDeque<>();
      loadingAt = now;
    } else if (clip != null || last != null) leave(now);
  }

  private Sample previous(long now) {
    if (parked == null) return null;
    var last = parked.getLast();
    if (now - last.time <= LOAD_GRACE_MS) return last;
    holdUntil = 0;
    parked = null;
    return null;
  }

  // Restore a matching map directly. A changed map may still have the
  // respawn side of a death whose signal arrived while the client loaded.
  private Sample resume(Sample row) {
    var last = previous(row.time);
    if (last == null) return null;
    boolean same = row.time >= loadingAt && last.sameSession(row) && last.hcw == row.hcw
        && last.kind == row.kind;
    if (same && history.isEmpty() && last.sameMap(row)) history = parked;
    else if (same && row.time > last.time && row.hcw
        && (row.state.hp > 0 ? last.state.hp == 0 || row.deathDuringLoad : last.state.hp == 0 && row.deathDuringLoad)
        && (history.isEmpty() || history.getLast().sameMap(row))) return last;
    else holdUntil = 0;
    parked = null;
    return null;
  }

  private void restore(long now) {
    var after = parked == null ? null : history;
    if (after != null) history = parked;
    var last = history.removeLast();
    var death = last.project(last.time, snapshot(last.state, 0, true, false), false);
    history.add(death);
    start(death, now, null, 0);
    pending = null;
    leave(Math.max(last.time + 1, after == null ? now : loadingAt));
    if (after != null) after.forEach(this::sample);
  }

  ReplayRecorder forkForPk(Sample sample, String victim) {
    resume(sample);
    if (!sample.hcw || history.isEmpty()) return null;
    String key = playerKey(victim);
    if (key == null) return null;
    Sample fallen = knockout(sample, key);
    long end = fallen == null ? sample.time : fallen.time;
    for (Sample row : history) {
      if (row.crowd == null || row.time < end - BEFORE || row.time > end) continue;
      for (var member : row.crowd) {
        if (!member.foughtBetween(end - BEFORE, row.time) || !key.equals(playerKey(member.combatant))) continue;
        var pk = new ReplayRecorder();
        pk.history.addAll(history);
        if (fallen == null) return pk.append(sample, victim).marked ? pk : null;
        pk.start(fallen, end, victim, sample.pkVictimTotalLevel);
        pk.sample(sample);
        return pk;
      }
    }
    return null;
  }

  private Sample knockout(Sample notice, String victim) {
    long earliest = notice.time - PK_HISTORY;
    for (var it = history.descendingIterator(); it.hasNext();) {
      var row = it.next();
      if (row.time < earliest) break;
      if (row.time <= notice.time && row.hcw && victim.equals(row.fallenOpponent) && row.sameSession(notice)) return row;
    }
    int key = -1;
    Observation[] roster = null;
    Sample alive = null, fallen = null, row;
    Observation previous = null;
    var it = history.iterator();
    do {
      row = it.hasNext() ? it.next() : notice;
      if (row.time < earliest - 2 * SAMPLE_MS) continue;
      if (!row.hcw || !row.sameSession(notice) || row.sceneCut || row.time > notice.time) return null;
      if (row.crowd == roster) continue;
      roster = row.crowd;
      Observation found = null;
      if (roster != null) for (var actor : roster) {
        if (actor.look == null) continue;
        boolean named = actor.localLabel != null && victim.equals(playerKey(actor.localLabel));
        boolean fought = actor.combatant != null && victim.equals(playerKey(actor.combatant));
        if (!named && !fought) {
          if (key >= 0 && actor.key == key) return null;
          continue;
        }
        if (found != null || actor.key < 0 || key >= 0 && actor.key != key
            || actor.localLabel != null && !named || actor.combatant != null && !fought) return null;
        key = actor.key;
        found = actor;
      }
      if (found == null || found.observedAt != row.time) {
        if (found != previous) previous = null;
        continue;
      }
      int fill = found.actor.playerBar;
      if (found.actor.barDelay != 0 || fill > ReplayPrecision.BAR_WIDTH) return null;
      if (fill > 0) {
        if (fallen != null) return null;
        previous = found;
        alive = row;
      } else {
        if (fill == 0 && row != notice && row.time >= earliest && previous != null
            && row.time >= previous.observedAt && row.time - previous.observedAt <= 2 * SAMPLE_MS
            && (previous.combatant != null || found.combatant != null)
            && row.sameMap(alive) && row.sameMap(notice)) fallen = row;
        previous = null;
      }
    } while (row != notice);
    return fallen;
  }

  private boolean moved(Sample last, Sample next) {
    int limit = clip != null && last.state.hp == 0 && next.state.hp > 0 ? 2 : 24;
    if (!last.sameSession(next) || last.displaced(next, limit)) return true;
    if (clip != null && (gap || next.time <= marker.time) || last.instance == next.instance && last.chunks == next.chunks)
      return false;
    return last.instance == null || next.instance == null ? !last.sameMap(next) : !last.instance.sameLayout(next.instance);
  }
  boolean sample(Sample sample) { return append(sample).marked; }
  Recorded append(Sample sample) { return append(sample, null); }

  private Recorded append(Sample sample, String opponent) {
    long now = sample.time;
    var before = resume(sample);
    boolean restored = before != null && sample.hcw && sample.death;
    if (restored) restore(now);
    var last = history.peekLast();
    if (last != null && moved(last, sample)) leave(now);
    boolean death = !restored && sample.death;
    var state = sample.state;
    if (death || clip != null && priorHp > 0 && state.hp == priorHp && priorHp != state.max_hp && last != null
        && last.state.hp == 0 && !gap && clip.sceneChanges.isEmpty() && now >= marker.time && now - marker.time < SAMPLE_MS)
      state = snapshot(state, 0, state.visible, false);
    if (clip != null && gap && (now <= marker.time || now > marker.time + AFTER || !marker.sameSession(sample)
        || !state.visible || state.hp <= 0 || clip.sceneChanges.size() >= MAX_SCENE_CHANGES))
      return restored ? Recorded.RESTORED : Recorded.DROPPED;

    var event = sample.project(now, state, false);
    if (death) pending = null;
    if (clip == null) {
      if (death || opponent != null) {
        start(event, now, opponent, opponent == null ? 0 : sample.pkVictimTotalLevel);
        if (death && opponent == null)
          priorHp = sample.state.hp > 0 || history.isEmpty() ? sample.state.hp : last.state.hp;
        parked = null;
      } else trim(sample);
    }
    if (history.size() >= MAX_FRAMES - 1 && !compact()) {
      if (event != marker) return restored ? Recorded.RESTORED : Recorded.CAPACITY;
      history.removeFirst();
    }
    history.add(event);
    if (clip != null && gap) {
      clip.sceneChanges.update(event.location(offset(event)));
      gap = false;
    }
    return restored || event == marker ? Recorded.MARKED : Recorded.STORED;
  }

  private int offset(Sample row) { return (int)(row.time - marker.time + BEFORE); }

  private void trim(Sample sample) {
    if (sample.hcw && sample.fallenOpponent != null) holdUntil = sample.time + PK_HISTORY;
    long start = sample.time - BEFORE - (holdUntil != 0 && sample.time <= holdUntil ? PK_HISTORY : 0);
    while (history.size() > 1) {
      var seed = history.removeFirst();
      if (history.getFirst().time >= start) {
        history.addFirst(seed);
        break;
      }
    }
  }

  private boolean compact() {
    var it = history.iterator();
    var last = it.next();
    while (it.hasNext()) {
      var row = it.next();
      var state = row.state;
      if (row != marker && state.hit == null && state.shot == null && row.crowdShot == null
          && last.state.visible == state.visible && last.state.hp == state.hp && last.look.sameAs(row.look)
          && (clip == null || row.time <= marker.time || row.time > marker.time + AFTER || !clip.startsScene(offset(row)))) {
        it.remove();
        return history.size() < MAX_FRAMES - 1;
      }
      last = row;
    }
    return false;
  }

  ReplayClip takePending(String reason) {
    var result = pending;
    pending = null;
    if (result != null) {
      result.unconfirmed = true;
      org.slf4j.LoggerFactory.getLogger(ReplayRecorder.class).info(
          "Replay not uploaded: {} loss unconfirmed ({})", result.kind == ReplayDetails.HCW ? "HCW" : "Ironman", reason);
    }
    return result;
  }

  ReplayClip finish(long now) { return finish(now, false); }

  ReplayClip finish(long now, boolean nextDeath) {
    previous(now);
    if (pending != null && (confirmedAt == pendingSignal || now - pendingSignal > CONFIRM_WINDOW)) {
      if (confirmedAt != pendingSignal) return takePending("60 s timeout");
      var result = pending;
      pending = null;
      return release(result, pendingSignal);
    }
    if (clip == null || !nextDeath && now < marker.time + AFTER) return null;
    if (ranking != null && clip.stats != null) clip.stats = clip.stats.withRanking(ranking.getNow(null));
    clip.record(history, marker);
    var result = clip;
    clearWindow();
    if (result.localOnly() || result.test || result.pkVictim != null || confirmedAt == signal) return release(result, result.recordedAt);
    pending = result;
    pendingSignal = signal;
    return now - signal > CONFIRM_WINDOW ? takePending("60 s timeout") : null;
  }
}
