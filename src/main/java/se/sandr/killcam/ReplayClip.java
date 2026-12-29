package se.sandr.killcam;

import static se.sandr.killcam.ReplayCrowd.*;
import static se.sandr.killcam.ReplayCodec.*;
import java.io.IOException;
import java.util.*;
import java.util.function.*;
import lombok.AllArgsConstructor;
import se.sandr.killcam.CacheRequest.Look;
import se.sandr.killcam.KillCamRuntime.*;
import static java.lang.Math.*;

final class ReplayClip {
  static final int BEFORE = 10_000, AFTER = 4_000, LEGACY_BEFORE = 7_000, LENGTH = BEFORE + AFTER;
  static final int MAX_FRAMES = 1024, LEGACY_MAX_LOOKS = 64, MAX_LOOKS = 256, MAX_SCENE_CHANGES = 7;

  String name;
  PovTrack pov;
  boolean incompletePov;
  long recordedAt = Long.MIN_VALUE;
  UUID playedId;
  Integer playedFingerprint;
  int kind = ReplayDetails.HCW;
  final ReplayLoot loot = new ReplayLoot();
  final ReplayLevels levels = new ReplayLevels();
  final ReplayNames names = new ReplayNames(), sharedNames = new ReplayNames();
  String pkVictim;
  ReplayItems items;
  boolean test, normalWorld, localMotion, tenFour;
  boolean unconfirmed;
  boolean rich, publicTrack, fromRelay;
  int availableFrom;

  boolean hasRealView() { return pov != null && pov.hasCamera(); }

  static int[] standardCamera() { return new int[] {0, 320, 2050}; }
  int revision, duration = LENGTH;
  ReplayStats stats;
  RecordedProfile profile;
  int archiveTotalLevel;
  LocalBankValue.Report bank;
  Location origin;
  final Track<Location> sceneChanges = new Track<>(row -> row.time);
  final List<Look> looks = new ArrayList<>();
  final Track<Frame> frames = new Track<>(row -> row.time);
  final Track<Overheads> overheads = new Track<>(row -> row.time);
  final ReplayCrowd crowd = new ReplayCrowd();
  final ReplayArena arena = new ReplayArena();
  final Map<Integer, String> combatants = new HashMap<>();
  String killer;

  ReplayClip() {}

  // Copy only the fields common to every delivery protocol.
  ReplayClip(ReplayClip source) {
    name = source.name;
    pkVictim = source.pkVictim;
    revision = source.revision;
    origin = source.origin;
  }

  // A transfer owns every mutable roster and identifier table in the result.
  private class Transfer {
    final ReplayClip source;
    final int[] index;

    Transfer(ReplayClip source) {
      this.source = source;
      index = new int[source.looks.size()];
    }

    private int look(int id) {
      if (index[id] == 0) {
        looks.add(source.looks.get(id));
        index[id] = looks.size();
      }
      return index[id] - 1;
    }

    void append(Frame frame, int time, State state) {
      int id = look(frame.look);
      frames.add(time == frame.time && id == frame.look && state == frame.state
          ? frame : new Frame(time, id, state));
    }

    Member mapped(Member member, int key) {
      int model = member.model < 0 ? ~look(~member.model) : member.model;
      return key == member.key && model == member.model ? member : new Member(key, model, member.actor);
    }
  }

  Projection project(boolean rich, Map<String, Integer> allowed, ReplayDetails details) {
    return new ReplayClip(this).new Projection(this, rich, true, Objects.requireNonNull(allowed), details);
  }

  Projection project(boolean rich, boolean pvp, ReplayDetails details) throws IOException {
    check(!this.rich || publicTrack, "Expected public replay");
    return new ReplayClip(this).new Projection(this, rich, pvp, null, details);
  }

  final class Projection extends Transfer {
    final ReplayDetails details;
    final ReplayNames named;
    final Map<String, Integer> fighters;
    final boolean filter, legacy, share, retry, pvp;
    final Map<Integer, Integer> npcs = new HashMap<>();
    final List<Member> visible = new ArrayList<>();
    final BitSet shown = new BitSet(), players = new BitSet(), targets = new BitSet();
    int stride, cap, level, npcStart;

    private Projection(ReplayClip source, boolean rich, boolean pvp,
        Map<String, Integer> allowed, ReplayDetails details) {
      super(source);
      this.pvp = pvp;
      this.details = details;
      filter = allowed != null;
      fighters = filter ? allowed : Map.of();
      legacy = filter && !rich;
      share = filter && rich;
      retry = !filter && details == null;
      named = !filter && details != null ? source.sharedNames : null;
      tenFour = source.tenFour;
      bank = source.pkVictim == null ? source.bank : null;
      sceneChanges.addAll(source.sceneChanges);
      overheads.addAll(source.overheads);
      ReplayClip.this.rich = localMotion = publicTrack = rich;
      if (!legacy) availableFrom = source.availableFrom;
      if (!legacy && !retry) items = source.items;
    }

    byte[] fit(int budget) throws IOException {
      byte[] data = attempts(budget);
      check(data != null, "replay exceeds the relay budget");
      return data;
    }

    byte[] attempts(int budget) throws IOException {
      Wire packet = new Wire();
      boolean battle = budget > STANDARD_LIMIT;
      int full = battle ? PLAYER_LIMIT : STANDARD_PER_TYPE;
      npcStart = fighters.size() > STANDARD_PER_TYPE ? full : STANDARD_PER_TYPE;
      int[] limits = {full, full, full, full, full / 2, full / 5, battle ? 2 : 1, 0, 0};
      cap = min(STANDARD_PER_TYPE, fighters.size());
      stride = 1;
      for (level = 0; stride <= MAX_FRAMES; level++) {
        if (retry) cap = !pvp ? 0 : stride == 1 ? STANDARD_PER_TYPE : rich && stride <= 8 ? 1 : 0;
        else if (named != null) cap = stride <= 4 ? full : stride <= 8 ? 5 : stride <= 16 ? 1 : 0;
        else if (!legacy) {
          if (level == limits.length) break;
          cap = limits[level];
        }
        byte[] result = attempt(packet, budget);
        if (result != null) return result;
        if (legacy && cap > 0) cap--;
        else if (legacy && stride >= source.frames.size()) break;
        else if (!share || level > 0 && stride < 64) stride *= 2;
      }
      return null;
    }

    private byte[] attempt(Wire packet, int budget) throws IOException {
      npcs.clear();
      Arrays.fill(index, 0);
      players.clear();
      targets.clear();
      frames.clear();
      arena.frames.clear();
      crowd.frames.clear();
      crowd.shots.clear();
      looks.clear();
      combatants.clear();
      for (int i = 0; i < source.frames.size(); i++) {
        var row = source.frames.get(i);
        if (i % stride != 0 && i < source.frames.size() - 1 && !important(row, source.frames.get(i - 1))) continue;
        var state = row.state;
        var npc = state.npc;
        if (npc != null && npc.crowdKey >= 0) {
          if (named != null) targets.set(npc.crowdKey);
          if (share) {
            state = state.copy();
            state.npc = npc.copy();
            state.npc.crowdKey = npcKey(npc.crowdKey);
          }
        }
        append(row, row.time, state);
      }
      if (share && level < 7) for (var frame : source.arena.frames) {
        var scene = frame.snapshot;
        arena.observe(frame.time, level == 0 ? scene : new ReplayArena.Snapshot(
            scene.floor, scene.tornadoes, level < 2 ? scene.impacts : List.of()));
      }
      if (named != null && stride == 1) arena.frames.addAll(source.arena.frames);
      if (cap > 0) copyCrowd();
      if (share && details != null) killer = combatants.get(0);
      retargetHits((time, key) -> {
        int slot = source.publicTrack ? key : playerSlot(key);
        return slot >= 0 && players.get(slot) ? slot : -1;
      });
      copyShots();
      if (share && !validRelayPayload(ReplayClip.this)) return null;
      if (details != null) details.targets(ReplayClip.this);
      int room = budget - (details == null ? 0 : details.reserve()) - (named == null ? 0 : named.bytes());
      if (room <= 0) return null;
      byte[] events;
      try {
        events = packet.encode(ReplayClip.this, room, null, details != null);
      } catch (IOException overBudget) {
        return null;
      }
      return named == null ? events : details.encode(events, named, budget, false);
    }

    private int npcKey(int key) { return npcs.computeIfAbsent(key, ignored -> npcStart + npcs.size()); }

    private boolean important(Frame frame, Frame previous) {
      var now = frame.state;
      var last = previous.state;
      if (frame.time == source.eventTime() || frame.look != previous.look || now.hit != null || now.shot != null
          || now.hp != last.hp || now.visible != last.visible || now.max_hp != last.max_hp
          || stride <= 4 && now.actor.seq != last.actor.seq) return true;
      var npc = now.npc;
      var old = last.npc;
      if (npc != old && (npc == null || old == null || npc.id != old.id || npc.hp != old.hp || npc.scale != old.scale
          || stride <= 4 && npc.actor.seq != old.actor.seq)) return true;
      return source.startsScene(frame.time);
    }

    private int playerSlot(int key) {
      if (!filter) return key < cap ? key : -1;
      String fighter = source.combatants.get(key);
      int slot = fighter == null ? -1 : fighters.getOrDefault(fighter, -1);
      return slot < cap ? slot : -1;
    }

    private void copyCrowd() {
      var input = source.crowd.frames;
      boolean includeNpc = rich && !retry;
      int every = includeNpc ? min(stride, 4) : 1;
      int[] keys = new int[ACTOR_LIMIT], previous = new int[cap], bars = new int[cap];
      var primaryTrack = filter ? source : ReplayClip.this;
      for (int i = 0; i < input.size(); i++) {
        var frame = input.get(i);
        int time = frame.time;
        boolean keep = i % every == 0 || i + 1 == input.size() || time == source.eventTime()
            || frame.members.length == 0 || source.sceneAt(time) != source.sceneAt(input.get(i - 1).time);
        var primary = includeNpc ? primaryTrack.stateAt(time).npc : null;
        int count = primary == null ? 0 : 1;
        visible.clear();
        shown.clear();
        Arrays.fill(bars, -1);
        for (var member : frame.members) {
          int key = member.key;
          if (member.model >= 0) {
            if (!includeNpc || count >= cap || primary != null && primary.crowdKey == key) continue;
            count++;
          } else {
            key = playerSlot(key);
            if (key < 0 || shown.get(key)) continue;
            shown.set(key);
            if (details != null) {
              bars[key] = member.actor.playerBar;
              keep |= member.actor.barDelay > 0;
            }
          }
          keys[visible.size()] = key;
          visible.add(member);
        }
        // Only retained rows can allocate public NPC or appearance identifiers.
        if (!keep && Arrays.equals(previous, bars)) continue;
        int[] swap = previous;
        previous = bars;
        bars = swap;
        players.or(shown);
        for (int j = 0; j < visible.size(); j++) {
          Member member = visible.get(j);
          int key = keys[j];
          if (member.model >= 0 && filter) key = npcKey(key);
          if (member.model < 0 && share && details != null) combatants.putIfAbsent(key, source.combatants.get(member.key));
          if (named != null) targets.set(key);
          visible.set(j, mapped(member, key));
        }
        crowd.addVisibleFrame(time, visible);
      }
    }

    private void copyShots() {
      if (retry) {
        if (rich && stride < 1024) crowd.shots.addAll(source.crowd.shots);
        return;
      }
      if (legacy && crowd.frames.isEmpty() || share && level >= 8
          || named != null && stride > 16) return;
      int limit = details == null || (filter ? level == 7 : stride > 4) ? LEGACY_SHOTS : MAX_SHOTS;
      for (var shot : source.crowd.shots) {
        if (crowd.shots.size() >= limit) break;
        int target = shot.target;
        if (filter) {
          if (share && shot.npcShot) {
            if (target >= 0) target = npcs.getOrDefault(target, Shot.TILE);
          } else {
            if (shot.combatant == null) continue;
            Integer fighter = fighters.get(RecentDeaths.playerKey(shot.combatant));
            if (fighter == null || fighter >= cap) continue;
            if (legacy) {
              crowd.shots.add(shot.tileShot());
              continue;
            }
            if (target >= 0) target = fighter;
          }
        } else if (target >= 0 && !targets.get(target)) target = Shot.TILE;
        crowd.shots.add(target == shot.target ? shot : shot.tracking(target));
      }
    }
  }

  // Keep the pose just before a legacy window, unless an actual observation
  // exists at zero. Multiple hits recorded at the cut remain distinct.
  ReplayClip legacyWindow(ReplayClip from) {
    int cut = BEFORE - LEGACY_BEFORE;
    kind = from.kind;
    test = from.test;
    unconfirmed = from.unconfirmed;
    fromRelay = from.fromRelay;
    normalWorld = from.normalWorld;
    publicTrack = from.publicTrack;
    rich = from.rich;
    localMotion = from.localMotion;
    availableFrom = max(0, from.availableFrom - cut);
    items = from.items;
    bank = from.bank;
    killer = from.killer;
    archiveTotalLevel = from.archiveTotalLevel;
    combatants.putAll(from.combatants);
    var rows = new Transfer(from);
    for (var map : from.sceneChanges)
      sceneChanges.add(new Location(map.time - cut, map.plane, map.x, map.y, map.chunks));
    for (Frame frame : from.frames.since(cut)) {
      State state = frame.state;
      if (frame.time < cut || state.hitPlayer >= 0) {
        state = snapshot(state, state.hp, state.visible, frame.time < cut);
        state.hit = null;
        state.hitPlayer = -1;
      }
      rows.append(frame, max(0, frame.time - cut), state);
    }
    for (var f : from.overheads.since(cut))
      overheads.add(new Overheads(max(0, f.time - cut), f.icons));
    for (var f : from.arena.frames) arena.observe(max(0, f.time - cut), f.snapshot);
    for (var f : from.crowd.frames.since(cut)) {
      Member[] members = f.members.clone();
      for (int j = 0; j < members.length; j++) members[j] = rows.mapped(members[j], members[j].key);
      crowd.frames.add(new ReplayCrowd.Frame(max(0, f.time - cut), members));
    }
    for (var shot : from.crowd.shots)
      if (shot.time >= cut) crowd.shots.add(shot.at(shot.time - cut));
    return this;
  }

  int outfit(Look look, int limit) {
    for (int i = 0; i < looks.size(); i++) {
      Look existing = looks.get(i);
      if (existing == look || look.sameAs(existing)) return i;
    }
    if (looks.size() >= limit) return -1;
    looks.add(look);
    return looks.size() - 1;
  }

  boolean isOwnRecording() {
    return rich && !publicTrack && !fromRelay && ReplayCodec.eligibleForRelay(this);
  }

  boolean isOwnDeath() { return pkVictim == null && isOwnRecording(); }

  String deceased() { return pkVictim == null ? name : pkVictim; }

  @AllArgsConstructor
  static final class Location {
    final int time, plane, x, y;
    final int[] chunks;
    final ReplayInstance instance;

    Location(int time, int plane, int x, int y, int[] chunks) { this(time, plane, x, y, chunks, null); }
  }

  @AllArgsConstructor
  static final class Frame {
    final int time, look;
    final State state;
  }

  // Resolve only after the visible roster is complete. A rejected player
  // hitsplat must not turn into damage to the local player.
  void retargetHits(IntBinaryOperator target) {
    for (int i = 0; i < frames.size(); i++) {
      var frame = frames.get(i);
      var state = frame.state;
      if (state.hitPlayer < 0) continue;
      int key = target.applyAsInt(frame.time, state.hitPlayer);
      if (key == state.hitPlayer) continue;
      State copy = state.copy();
      copy.hitPlayer = key;
      if (key < 0) copy.hit = null;
      frames.set(i, new Frame(frame.time, frame.look, copy));
    }
  }

  @AllArgsConstructor
  static final class Overheads {
    final int time;
    final OverheadData icons;
  }

  @AllArgsConstructor
  static final class Track<T> extends ArrayList<T> {
    final ToIntFunction<T> timestamp;

    int at(int time) { return lastAt(this, time, timestamp); }
    T last() { return isEmpty() ? null : get(size() - 1); }
    int lastTime() { return isEmpty() ? -1 : timestamp.applyAsInt(last()); }
    List<T> since(int time) {
      int first = at(time - 1);
      if (first < 0 || first + 1 < size() && timestamp.applyAsInt(get(first + 1)) == time) first++;
      return subList(first, size());
    }

    void update(T event) {
      if (!isEmpty() && lastTime() == timestamp.applyAsInt(event)) set(size() - 1, event);
      else add(event);
    }
  }

  int eventTime() { return duration != LENGTH ? 5000 : tenFour ? BEFORE : LEGACY_BEFORE; }

  int availableUntil() {
    if (!rich || !tenFour || frames.isEmpty()) return duration;
    int last = frames.lastTime(), tolerance = 2 * SAMPLE_MS;
    if (duration - last <= tolerance) return duration;
    if (pov != null) last = max(last, pov.lastObservation());
    last = max(last, max(crowd.frames.lastTime(), crowd.shots.lastTime()));
    last = max(last, arena.frames.lastTime());
    last = max(last, overheads.lastTime());
    var skills = levels.atSample(duration);
    if (skills != null) last = max(last, skills.time);
    for (var drop : loot.drops) last = max(last, drop.end <= duration ? drop.end : drop.start);
    return duration - last <= tolerance ? duration : max(eventTime(), last);
  }

  boolean startsScene(int time) {
    int index = sceneChanges.at(time);
    return index >= 0 && sceneChanges.get(index).time == time;
  }

  int frameAt(int time) { return max(0, frames.at(time)); }

  State stateAt(int time) { return frames.get(frameAt(time)).state; }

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
      if (pkVictim == null && !test && frame.state.hp == 0 && frame.time > marker
          && vital.t - marker < SAMPLE_MS && sceneAt(time) == 0)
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

  int sceneAt(int time) { return sceneChanges.at(time) + 1; }

  Location location(int scene) { return scene == 0 ? origin : sceneChanges.get(scene - 1); }

  OverheadData overheadAt(int time) {
    int row = overheads.at(time);
    return row < 0 ? null : overheads.get(row).icons;
  }

  static int hitsplatId(int[] hit) {
    int type = hit[0];
    if (type == 0 || type == 1) return hit[1] == 0 ? 12 : 16;
    return type < 0 ? -type - 1 : type - 2;
  }

  static boolean npcHit(int[] hit) { return hit[0] == 1 || hit[0] < 0; }

  static State snapshot(State original, int hp, boolean visible, boolean quiet) {
    State state = original.copy();
    state.hp = hp;
    state.visible = visible;
    if (quiet) {
      state.hit = null;
      state.hitPlayer = -1;
      state.shot = null;
    }
    return state;
  }

  // The recorder holds the marker until sealing. Nothing in a sealed replay
  // refers back to the rolling window, the marker or the ranking request.
  ReplayClip(Sample marker, String victim, int victimTotal) {
    recordedAt = marker.time;
    tenFour = true;
    name = marker.name;
    kind = marker.kind;
    pkVictim = victim;
    revision = marker.revision;
    stats = marker.stats;
    items = marker.items;
    archiveTotalLevel = victimTotal;
    bank = victim == null ? marker.bank : null;
    normalWorld = !marker.hcw;
    origin = marker.location(0);
  }

  void record(Deque<Sample> rows, Sample marker) {
    long start = recordedAt - BEFORE;
    boolean crowded = rows.size() > LEGACY_MAX_LOOKS;
    Sample anchor = null;
    while (rows.getFirst().time < start) anchor = rows.removeFirst();
    while (rows.getLast().time > recordedAt + AFTER) rows.removeLast();

    // Reserve room for the local wardrobe before spectators can fill the table.
    int changes = 0, lookLimit = MAX_LOOKS - LEGACY_MAX_LOOKS;
    Look previous = null;
    boolean expanded = false;
    for (Sample sample : rows) {
      var actors = sample.crowd;
      expanded |= sample.crowdShot != null || actors != null
          && (actors.length > 1 || actors.length == 1 && actors[0].look != null);
      if (crowded && (previous == null || !sample.look.sameAs(previous))) {
        previous = sample.look;
        changes++;
      }
      if (expanded && (!crowded || changes >= LEGACY_MAX_LOOKS)) break;
    }
    if (changes >= LEGACY_MAX_LOOKS) {
      lookLimit = MAX_LOOKS;
      outfit(marker.look, MAX_LOOKS);
      for (Sample sample : rows) outfit(sample.look, MAX_LOOKS);
    }
    if (anchor != null && rows.getFirst().time > start) rows.addFirst(anchor);

    // All tracks share the same cut and availability. Keep the seed pose,
    // never an earlier hit or projectile.
    var piles = new ReplayLoot.Recorder();
    var icons = new OverheadData();
    icons.player = icons.npc = new int[0][];
    Observation[] previousCrowd = null;
    var visible = new ArrayList<Member>();
    for (var event : rows) {
      int time = (int) max(0, event.time - start), look = outfit(event.look, MAX_LOOKS);
      var last = frames.last();
      if (look < 0) look = last == null ? 0 : last.look;
      var state = event.state;
      if (event.time < start) state = snapshot(state, state.hp, state.visible, true);
      int age = time - BEFORE;
      boolean stillDead = age > 0 && age < SAMPLE_MS && sceneAt(time) == 0
          && (state.hp == 0 || state.hit != null && state.hitPlayer < 0 && !npcHit(state.hit))
          && last != null && last.state.hp == 0;
      boolean dead = pkVictim == null && !test && (age == 0 || stillDead);
      if (dead && state.hp != 0) state = snapshot(state, 0, state.visible, false);
      frames.add(new Frame(time, look, state));

      var skills = event.sceneCut ? null : event.levels;
      var prior = levels.at(time);
      if (skills == null ? dead : prior != null && skills.total < prior.total) skills = prior;
      if (dead && skills != null && skills.current(1) != 0) {
        var values = skills.levels.clone();
        values[3] = 0;
        skills = new ReplayLevels.State(values, skills.total);
      }
      levels.observe(time, skills);
      piles.observe(this, time, state.visible ? event.loot : List.of());
      if (event.arena != null && (event.rich || pkVictim == null))
        arena.observe(time, state.visible ? event.arena : ReplayArena.Snapshot.EMPTY);
      if (event.overheads.changedFrom(icons)) {
        icons = event.overheads;
        overheads.update(new Overheads(time, icons));
      }
      if (!expanded) continue;
      var actors = event.crowd;
      if (actors != null && actors != previousCrowd && (actors.length > 0 || !crowd.frames.isEmpty()))
        roster(event, time, lookLimit, visible);
      previousCrowd = actors;
      if (!event.sceneCut && event.time >= start && event.crowdShot != null && crowd.shots.size() < MAX_SHOTS)
        crowd.shots.add(event.crowdShot.at(time));
    }
    retargetHits((time, key) -> {
      int at = crowd.frameAt(time);
      return crowd.playerIndex(at, key) >= 0 && sceneAt(crowd.frames.get(at).time) == sceneAt(time) ? key : -1;
    });
    combatants.replaceAll((key, name) -> RecentDeaths.playerKey(name));
    loot.finish();
    availableFrom = frames.get(0).time;
    if (marker.pov != null) {
      pov = marker.pov.take(start, availableFrom);
      incompletePov = pov == null || pov.row(PovTrack.CAM, availableFrom) == null;
    }
    if (stats != null || !levels.empty()) stats = ReplayStats.forClip(this);
    if (stats != null) {
      profile = stats.snapshot();
      if (pkVictim == null) archiveTotalLevel = stats.total;
    }
    rich = availableFrom > 0 || marker.rich;
    localMotion = rich;
  }

  private void roster(Sample sample, int time, int lookLimit, List<Member> visible) {
    var roster = crowd.frames;
    int index = roster.size() - 1, last = roster.lastTime();
    boolean sampleAll = last < 0 || last == time || last / SAMPLE_MS != time / SAMPLE_MS
        || sceneAt(last) != sceneAt(time) || needsCombatFrame(sample, time, index);
    visible.clear();
    for (var observation : sample.crowd) {
      int key = observation.key;
      if (observation.look != null && time <= BEFORE && observation.foughtBetween(recordedAt - BEFORE, sample.time))
        combatants.put(key, observation.combatant);
      if (!sampleAll) {
        if (observation.look == null) continue;
        int slot = crowd.playerIndex(index, key);
        if (slot >= 0) {
          var prior = roster.last().members;
          var old = prior[slot];
          int fill = observation.actor.playerBar;
          if (fill >= 0 && fill != old.actor.playerBar)
            prior[slot] = new Member(key, old.model, old.actor.withBar(fill, time - last, old.actor.barAt(0)));
          continue;
        }
        if (key != sample.state.hitPlayer) continue;
      }
      int model = observation.npc;
      if (observation.look != null) {
        int look = outfit(observation.look, lookLimit);
        if (look < 0) continue;
        model = ~look;
        names.remember(key, observation.localLabel, observation.combatLevel);
      }
      var actor = observation.actor;
      if (!sampleAll && actor.playerBar >= 0) actor = actor.withBar(actor.playerBar, time - last, -1);
      var member = new Member(key, model, actor);
      if (sampleAll) visible.add(member);
      else {
        visible.clear();
        Collections.addAll(visible, roster.last().members);
        if (include(visible, member)) crowd.observe(last, visible);
      }
    }
    if (!sampleAll) return;
    if (time == last && !startsScene(time)) {
      for (int i = frames.size() - 2; i >= 0; i--) {
        Frame frame = frames.get(i);
        if (frame.time != time) break;
        int slot = crowd.playerIndex(index, frame.state.hitPlayer);
        if (slot >= 0) include(visible, roster.last().members[slot]);
      }
    }
    if (time == last || roster.size() < MAX_SNAPSHOTS) crowd.observe(time, visible);
  }

  private static boolean include(List<Member> visible, Member member) {
    int players = 0;
    for (Member present : visible) {
      if (present.key == member.key) return false;
      if (present.model < 0) players++;
    }
    return players < PLAYER_LIMIT && visible.add(member);
  }

  private boolean needsCombatFrame(Sample event, int time, int index) {
    int reserve = (LENGTH / SAMPLE_MS - time / SAMPLE_MS) + sceneChanges.size() - sceneAt(time);
    if (crowd.frames.size() + reserve >= MAX_SNAPSHOTS) return false;
    var previous = crowd.frames.get(index);
    var primary = stateAt(previous.time).npc;
    if (primary != null && primary.crowdKey >= 0
        && (event.state.npc == null || primary.crowdKey != event.state.npc.crowdKey)) return true;
    int bars = 0;
    for (var member : previous.members)
      if (member.model < 0 && member.actor.playerBar >= 0) bars++;
    for (var observation : event.crowd) {
      if (observation.look == null) continue;
      int slot = crowd.playerIndex(index, observation.key);
      if (slot < 0) continue;
      var member = previous.members[slot];
      var prior = member.actor;
      if (prior.playerBar >= 0) bars--;
      var actor = observation.actor;
      if (observation.key == event.state.hitPlayer && (prior.seq != actor.seq || newEffects(prior.spots, actor.spots)
          || !observation.look.sameAs(looks.get(~member.model)))) return true;
      if (actor.playerBar != prior.playerBar && (actor.playerBar < 0 || prior.barDelay > 0)) return true;
    }
    return bars > 0;
  }

  private static boolean newEffects(ReplayPrecision.Spot[] before, ReplayPrecision.Spot[] now) {
    return now != null && now.length > 0 && !Arrays.equals(before, now);
  }
}
