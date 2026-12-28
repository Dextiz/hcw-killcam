package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import lombok.AllArgsConstructor;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.State;

final class ReplayClip {
  static final int BEFORE = 10_000;
  static final int AFTER = 4_000;
  static final int LEGACY_BEFORE = 7_000;
  static final int LENGTH = BEFORE + AFTER;
  static final int MAX_FRAMES = 1024;
  static final int LEGACY_MAX_LOOKS = 64;
  static final int MAX_LOOKS = 256;
  static final int MAX_SCENE_CHANGES = 7;

  String name;
  ReplayDemo demo;
  PovTrack pov;
  boolean incompletePov;
  long recordedAt = Long.MIN_VALUE;
  java.util.UUID playedId;
  Integer playedFingerprint;
  int kind = ReplayDetails.HCW;
  final ReplayLoot loot = new ReplayLoot();
  final ReplayLevels levels = new ReplayLevels();
  final ReplayNames names = new ReplayNames();
  final ReplayNames sharedNames = new ReplayNames();
  String broadcastOpponent;
  String pkVictim;
  ReplayItems items;
  boolean test, normalWorld, localMotion;
  boolean tenFour;
  boolean devDeath;
  boolean unconfirmed;
  boolean rich, publicTrack;
  boolean fromRelay;
  int availableFrom;

  boolean hasRealView() { return pov != null && pov.hasCamera(); }

  static int[] standardCamera() { return new int[] {0, 320, 2050}; }
  int revision, duration = LENGTH;
  ReplayStats stats;
  RecordedProfile profile;
  int archiveTotalLevel;
  LocalBankValue.Report bank;
  Location origin;
  final List<Location> sceneChanges = new ArrayList<>();
  final List<CacheRequest.Look> looks = new ArrayList<>();
  final List<Frame> frames = new ArrayList<>();
  final List<Overheads> overheads = new ArrayList<>();
  final ReplayCrowd crowd = new ReplayCrowd();
  final ReplayArena arena = new ReplayArena();
  final Map<Integer, String> combatants = new HashMap<>();
  String killer;

  boolean isOwnRecording() {
    return rich && !publicTrack && !fromRelay && ReplayCodec.eligibleForRelay(this);
  }

  boolean isOwnDeath() {
    return pkVictim == null && isOwnRecording();
  }

  String deceased() { return pkVictim == null ? name : pkVictim; }

  @AllArgsConstructor
  static final class Location {
    final int time, plane, x, y;
    final int[] chunks;
    final ReplayInstance instance;

    Location(int time, int plane, int x, int y, int[] chunks) {
      this(time, plane, x, y, chunks, null);
    }
  }

  @AllArgsConstructor
  static final class Frame {
    final int time, look;
    final State state;
  }

  @AllArgsConstructor
  static final class Overheads {
    final int time;
    final OverheadData icons;
  }

  int eventTime() { return duration != LENGTH ? 5000 : tenFour ? BEFORE : LEGACY_BEFORE; }

  int availableUntil() {
    if (!rich || !tenFour || frames.isEmpty()) return duration;
    int last = frames.get(frames.size() - 1).time;
    int tolerance = 2 * ReplayCrowd.SAMPLE_MS;
    if (duration - last <= tolerance) return duration;
    if (pov != null) last = Math.max(last, pov.lastObservation());
    if (!crowd.frames.isEmpty()) last = Math.max(last, crowd.frames.get(crowd.frames.size() - 1).time);
    if (!crowd.shots.isEmpty()) last = Math.max(last, crowd.shots.get(crowd.shots.size() - 1).time);
    if (!arena.frames.isEmpty()) last = Math.max(last, arena.frames.get(arena.frames.size() - 1).time);
    if (!overheads.isEmpty()) last = Math.max(last, overheads.get(overheads.size() - 1).time);
    var skills = levels.atSample(duration);
    if (skills != null) last = Math.max(last, skills.time);
    for (var drop : loot.drops) last = Math.max(last, drop.end <= duration ? drop.end : drop.start);
    return duration - last <= tolerance ? duration : Math.max(eventTime(), last);
  }

  int frameAt(int time) {
    return Math.max(0, lastAt(frames, time, f -> f.time));
  }

  @AllArgsConstructor
  static final class Health {
    final int hp, max;
  }

  Health healthAt(int time) {
    int i = frameAt(time);
    Frame frame = frames.get(i);
    int marker = eventTime();
    if (pkVictim == null && frame.time == marker) {
      for (; i >= 0 && frames.get(i).time == frame.time; i--)
        if (frames.get(i).state.hp == 0) return new Health(0, frame.state.max_hp);
    }
    var vital = pov == null ? null : pov.row(PovTrack.VITAL, time);
    if (vital != null && vital.t > frame.time && vital.v.length == 16 && vital.v[1] > 0
        && vital.v[1] <= 99 && vital.v[0] >= 0 && vital.v[0] <= 255) {
      if (pkVictim == null && (!test || devDeath) && frame.state.hp == 0 && frame.time > marker
          && vital.t - marker < ReplayCrowd.SAMPLE_MS && sceneAt(time) == 0)
        return new Health(0, frame.state.max_hp);
      return new Health(vital.v[0], vital.v[1]);
    }
    return new Health(frame.state.hp, frame.state.max_hp);
  }

  ReplayLevels.State displayLevels(int time) {
    var sample = levels.atSample(time);
    if (sample == null) return null;
    var state = sample.state;
    var vital = pov == null ? null : pov.row(PovTrack.VITAL, time);
    int prayer = ReplayLevels.PRAYER;
    boolean syncPrayer = sample.usePrayerOrb(vital)
        && (vital.v[2] != state.current(prayer) || vital.v[3] != state.base(prayer));
    Health health = frames.isEmpty() ? null : healthAt(time);
    int hp = health != null && health.hp >= 0 && health.hp <= 255 ? health.hp : state.current(1);
    int base = health != null && health.max >= 1 && health.max <= 99 ? health.max : state.base(1);
    if (!syncPrayer && hp == state.current(1) && base == state.base(1)) return state;
    byte[] values = state.levels.clone();
    values[2] = (byte)base;
    values[3] = (byte)hp;
    if (syncPrayer) {
      values[2 * prayer] = (byte)vital.v[3];
      values[2 * prayer + 1] = (byte)vital.v[2];
    }
    return new ReplayLevels.State(values, state.total);
  }

  static <T> int lastAt(List<T> samples, int time, ToIntFunction<T> timestamp) {
    int lo = 0, hi = samples.size();
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      if (timestamp.applyAsInt(samples.get(mid)) <= time) lo = mid + 1;
      else hi = mid;
    }
    return lo - 1;
  }

  int sceneAt(int time) {
    int index = 0;
    while (index < sceneChanges.size() && sceneChanges.get(index).time <= time) index++;
    return index;
  }

  Location location(int scene) {
    return scene == 0 ? origin : sceneChanges.get(scene - 1);
  }

  OverheadData overheadAt(int time) {
    for (int i = overheads.size() - 1; i >= 0; i--) {
      Overheads entry = overheads.get(i);
      if (entry.time <= time) return entry.icons;
    }
    return null;
  }

  static int hitsplatId(int[] hit) {
    int type = hit[0];
    if (type == 0 || type == 1) return hit[1] == 0 ? 12 : 16;
    return type < 0 ? -type - 1 : type - 2;
  }

  static boolean npcHit(int[] hit) {
    return hit[0] == 1 || hit[0] < 0;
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
      state.hitPlayer = original.hitPlayer;
      state.shot = original.shot;
    }
    return state;
  }
}
