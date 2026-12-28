package se.sandr.killcam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.ShotData;
import se.sandr.killcam.KillCamRuntime.State;
import se.sandr.killcam.ReplayArena.Prop;
import se.sandr.killcam.ReplayArena.PropKey;
import se.sandr.killcam.ReplayClip.Frame;
import se.sandr.killcam.ReplayClip.Location;
import se.sandr.killcam.ReplayCrowd.Member;
import se.sandr.killcam.ReplayCrowd.Shot;

final class ReplayCodec {
  static final int LEGACY_RELAY_LIMIT = 8 * 1024;
  static final int STANDARD_LIMIT = 20 * 1024;
  static final int LIMIT = 80_000;
  static final String BATTLE_HEADER = "HCW-Battle-Max-Payload";
  private static final int TEN_FOUR = 0x40;
  static boolean baseTrack(int tag) {
    return tag >= BASE && tag <= WITH_ITEMS || tag >= (TEN_FOUR | LONG) && tag <= (TEN_FOUR | RICH);
  }
  private static final int RAW_LIMIT = 65536;
  static final int CROWD_LIMIT = 32768;
  private static final int CROWD_RAW_LIMIT = 262144;
  static final int LOCAL_LIMIT = 131072;
  private static final int LOCAL_RAW_LIMIT = 524288;
  private static final int BASE = 5, OVERHEADS = 6, BANK = 7, LONG = 8, SCENES = 9, CROWD = 10, PK = 11,
      LOCAL_MOTION = 12, LOCAL_ARENA = 13, LOCAL_OBJECTS = 14, RICH = 15, WITH_ITEMS = 16;
  private static final int MAX_ITEM_BYTES = 2 + (ReplayItems.CAPACITY + ReplayItems.WORN.length) * 8;
  private static final int MAX_OBJECT_ID = (1 << 24) - 1;
  private static final int MODEL = 1, POSITION = 2, YAW = 4, SEQUENCE = 8, FRAME = 16;
  private static final int ALL_FIELDS = MODEL | POSITION | YAW | SEQUENCE | FRAME;

  static boolean eligibleForRelay(ReplayClip clip) {
    return !clip.test && !clip.unconfirmed && (clip.kind == ReplayDetails.HCW ? !clip.normalWorld :
        ReplayDetails.known(clip.kind) && clip.rich && clip.normalWorld && clip.pkVictim == null) && (!clip.localMotion || clip.rich) && clip.duration == ReplayClip.LENGTH
        && clip.revision > 0;
  }

  static byte[] encodeForRelay(ReplayClip clip) throws IOException {
    return encodeForRelay(clip, false);
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean includePvp) throws IOException {
    return encodeForRelay(clip, includePvp, LIMIT);
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean includePvp, int payloadLimit) throws IOException {
    check(clip.kind == ReplayDetails.HCW && eligibleForRelay(clip), "only confirmed HCW deaths can be shared");
    check(payloadLimit > 0 && payloadLimit <= LIMIT, "invalid relay budget");
    check(clip.availableFrom == 0, "partial replay requires version 15");
    Map<String, Integer> fighters = includePvp ? pvpFighters(clip) : Map.of();
    payloadLimit = Math.min(payloadLimit, STANDARD_LIMIT);
    int count = Math.min(ReplayCrowd.STANDARD_PER_TYPE, fighters.size());
    int stride = 1;
    while (true) {
      ReplayClip view = new Projection(clip, ShareKind.LEGACY, stride, count, 0, false, fighters, 0, false).build();
      byte[] data = fitRelay(view, payloadLimit);
      if (data != null) return data;
      if (count > 0) count--;
      else if (stride >= clip.frames.size()) throw new IOException("replay exceeds the relay budget");
      else stride *= 2;
    }
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean pvp, int budget, boolean rich) throws IOException {
    return encodeForRelay(clip, pvp, budget, rich, null);
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean pvp, int budget, boolean rich, ReplayDetails details)
      throws IOException {
    if (!rich || !clip.rich) return encodeForRelay(rich ? clip : previousWindow(clip), pvp, budget);
    return encodeRich(clip, pvp ? pvpFighters(clip) : Map.of(), budget, details);
  }

  static byte[] encodeRich(ReplayClip clip, Map<String, Integer> fighters, int budget, ReplayDetails details)
      throws IOException {
    check(clip.rich && eligibleForRelay(clip) && !clip.publicTrack && budget > 0 && budget <= LIMIT, "invalid rich upload");
    return fitRich(clip, fighters, budget, details);
  }

  static byte[] fullPublic(ReplayClip clip, Map<String, Integer> fighters, ReplayNames names) throws IOException {
    check(clip.isOwnRecording(), "expected own recording");
    ReplayDetails info = new ReplayDetails(clip, names);
    byte[] events = fitRich(clip, fighters, LOCAL_LIMIT - names.bytes(), info);
    return info.wrapScene(names.share(events, LOCAL_LIMIT), true);
  }

  static byte[] projectFiltered(ReplayClip shared, int budget, boolean pvp, boolean rich, ReplayDetails details)
      throws IOException {
    check(shared.publicTrack && validRelayPayload(shared) && budget > 0 && budget <= LIMIT,
        "invalid filtered upload");
    ReplayClip view = details == null ? previousWindow(shared) : shared;
    if (!rich) return encodeForRelay(view, pvp, budget);
    Map<String, Integer> fighters = new HashMap<>();
    if (pvp) {
      var eligible = pvpFighters(view);
      view.combatants.forEach((slot, fighter) -> {
        if (eligible.containsKey(fighter)) fighters.put(fighter, slot);
      });
    }
    return fitRich(view, fighters, budget, details);
  }

  private static byte[] fitRich(ReplayClip clip, Map<String, Integer> fighters, int budget, ReplayDetails details)
      throws IOException {
    boolean battle = budget > STANDARD_LIMIT;
    int npcStart = battle && fighters.size() > ReplayCrowd.STANDARD_PER_TYPE
        ? ReplayCrowd.PLAYER_LIMIT : ReplayCrowd.STANDARD_PER_TYPE;
    int max = battle ? ReplayCrowd.PLAYER_LIMIT : ReplayCrowd.STANDARD_PER_TYPE;
    int[] caps = {max, max, max, max, battle ? 25 : 5, battle ? 10 : 2, battle ? 2 : 1, 0, 0};
    for (int level = 0; level < caps.length; level++) {
      int stride = level < 2 ? 1 : 1 << Math.min(level - 1, 6);
      int secondary = caps[level];
      ReplayClip shared = new Projection(clip, ShareKind.RICH, stride, secondary, level, true, fighters,
          npcStart, details != null).build();
      if (!validRelayPayload(shared)) continue;
      byte[] data = fitDetailed(shared, budget, details, null);
      if (data != null) return data;
    }
    throw new IOException("replay exceeds the relay budget");
  }

  static void trimLegacyShots(ReplayClip clip) {
    var shots = clip.crowd.shots;
    if (shots.size() > ReplayCrowd.LEGACY_SHOTS) shots.subList(ReplayCrowd.LEGACY_SHOTS, shots.size()).clear();
  }

  private static int npcKey(Map<Integer, Integer> npcs, int source, int first) {
    return npcs.computeIfAbsent(source, ignored -> first + npcs.size());
  }

  private static boolean skipCrowdFrame(ReplayClip source, int i, int stride) {
    var frames = source.crowd.frames;
    var frame = frames.get(i);
    return i % stride != 0 && i + 1 < frames.size() && frame.time != source.eventTime()
        && frame.members.length != 0 && source.sceneAt(frame.time) == source.sceneAt(frames.get(i - 1).time);
  }

  private enum ShareKind {
    LEGACY, RICH, STANDARD, RETRY;
    boolean privateSource() { return this == LEGACY || this == RICH; }
  }

  static byte[] adaptUpload(byte[] payload, int budget, boolean rich, boolean pvp, boolean pk) throws IOException {
    ReplayClip clip = decode(payload);
    check(validRelayPayload(clip) && budget > 0 && budget <= LIMIT, "invalid upload");
    check(pk || clip.pkVictim == null, "relay does not support PK replays");
    check(rich || clip.availableFrom == 0, "partial replay requires version 15");
    boolean compatible = (rich || !clip.rich) && (pvp || clip.crowd.empty());
    if (compatible && payload.length <= budget) return payload;
    return reduced(clip, budget, rich && clip.rich, pvp);
  }

  static byte[] reduceUpload(byte[] payload, int budget) throws IOException {
    ReplayClip clip = decode(payload);
    check(validRelayPayload(clip) && budget > 0 && budget < payload.length, "invalid reduced upload");
    if (clip.items != null) {
      byte[] events = withoutItems(payload);
      if (events.length <= budget) return events;
    }
    return reduced(clip, budget, clip.rich, !clip.crowd.empty());
  }

  private static byte[] reduced(ReplayClip clip, int budget, boolean rich, boolean pvp) throws IOException {
    byte[] bytes = fitPublic(clip, budget, rich, pvp, null);
    check(bytes != null, "replay exceeds the relay budget");
    return bytes;
  }

  static byte[] legacyCopy(ReplayClip clip, int budget) throws IOException {
    check(clip.rich && validRelayPayload(clip), "not a shared track");
    clip = previousWindow(clip);
    if (clip.availableFrom != 0 || clip.kind != ReplayDetails.HCW) return null;
    return fitPublic(clip, Math.min(budget, STANDARD_LIMIT), false, true, null);
  }

  // 1.1.3 requires death at 7s: trim oldest 3s, never fake death
  // or retime attacks. Old player holds final pose after 4s post-roll.
  static ReplayClip previousWindow(ReplayClip from) {
    if (!from.tenFour) return from;
    int cut = ReplayClip.BEFORE - ReplayClip.LEGACY_BEFORE;
    ReplayClip to = copyHeader(from);
    to.kind = from.kind;
    to.test = from.test;
    to.unconfirmed = from.unconfirmed;
    to.fromRelay = from.fromRelay;
    to.normalWorld = from.normalWorld;
    to.publicTrack = from.publicTrack;
    to.rich = from.rich;
    to.localMotion = from.localMotion;
    to.availableFrom = Math.max(0, from.availableFrom - cut);
    to.items = from.items;
    to.bank = from.bank;
    to.killer = from.killer;
    to.archiveTotalLevel = from.archiveTotalLevel;
    to.combatants.putAll(from.combatants);
    Map<Integer, Integer> looks = new HashMap<>();
    for (var map : from.sceneChanges)
      to.sceneChanges.add(new Location(map.time-cut,map.plane,map.x,map.y,map.chunks));
    for (int i = 0; i < from.frames.size(); i++) {
      var frame = from.frames.get(i);
      if (frame.time < cut && i+1 < from.frames.size() && from.frames.get(i+1).time <= cut) continue;
      State state = frame.state;
      if (frame.time < cut || state.hitPlayer >= 0) {
        state = ReplayClip.snapshot(state,state.hp,state.visible,frame.time < cut);
        state.hit = null;
        state.hitPlayer = -1;
      }
      int look = shareLook(from, to, looks, frame.look);
      to.frames.add(new Frame(Math.max(0,frame.time-cut),look,state));
    }
    for (var f : tailAt(from.overheads, cut, row -> row.time))
      to.overheads.add(new ReplayClip.Overheads(Math.max(0,f.time-cut), f.icons));
    for (var f : from.arena.frames) to.arena.observe(Math.max(0,f.time-cut),f.snapshot);
    for (var f : tailAt(from.crowd.frames, cut, row -> row.time)) {
      Member[] members = f.members.clone();
      for (int j = 0; j < members.length; j++) {
        Member member = members[j];
        if (member.model >= 0) continue;
        int look = shareLook(from, to, looks, ~member.model);
        members[j] = new Member(member.key, ~look, member.actor);
      }
      to.crowd.frames.add(new ReplayCrowd.Frame(Math.max(0,f.time-cut), members));
    }
    for (var shot : from.crowd.shots)
      if (shot.time >= cut) to.crowd.shots.add(shot.at(shot.time-cut));
    return to;
  }

  private static <T> List<T> tailAt(List<T> track, int time, ToIntFunction<T> timestamp) {
    return track.subList(Math.max(0, ReplayClip.lastAt(track, time, timestamp)), track.size());
  }

  static byte[] previousTrack(byte[] narrow) throws IOException {
    byte[] named = ReplayDetails.inner(narrow);
    byte[] inner = ReplayNames.withoutNames(named);
    if ((withoutItems(inner)[0] & TEN_FOUR) == 0) return named;
    ReplayClip from = decode(inner);
    check(validRelayPayload(from), "not a public track");
    ReplayClip view = previousWindow(from);
    byte[] result = fitRelay(view, STANDARD_LIMIT);
    return result != null ? result : reduced(view, STANDARD_LIMIT, view.rich, true);
  }

  static boolean needsBattle(ReplayClip clip, int bytes) {
    if (bytes > STANDARD_LIMIT) return true;
    for (var frame : clip.crowd.frames) {
      int npcs = clip.frames.get(clip.frameAt(frame.time)).state.npc == null ? 0 : 1;
      for (var member : frame.members) {
        if (member.model < 0 ? member.key >= ReplayCrowd.STANDARD_PER_TYPE
            : ++npcs > ReplayCrowd.STANDARD_PER_TYPE) return true;
      }
    }
    return false;
  }

  static byte[] battleCopy(ReplayClip clip) throws IOException {
    check(clip.rich && validRelayPayload(clip), "not a public battle");
    byte[] data = fitPublic(clip, LIMIT, true, true, new ReplayDetails(clip));
    check(data != null, "battle cannot fit the previous client");
    return data;
  }

  static byte[] standardCopy(ReplayClip clip) throws IOException {
    return standardCopy(clip, STANDARD_LIMIT);
  }

  static byte[] standardCopy(ReplayClip clip, int limit) throws IOException {
    check(clip.rich && validRelayPayload(clip), "not a public battle");
    check(limit > 0 && limit <= STANDARD_LIMIT, "invalid standard budget");
    ReplayDetails info = new ReplayDetails(clip);
    info.omitPrecision();
    byte[] data = fitPublic(clip, limit, true, true, info);
    check(data != null, "battle cannot fit the standard client");
    return data;
  }

  private static byte[] fitDetailed(ReplayClip clip, int budget, ReplayDetails details, ReplayNames names) throws IOException {
    if (details != null) details.targets(clip);
    int room = budget - (details == null ? 0 : details.reserve()) - (names == null ? 0 : names.bytes());
    if (room <= 0) return null;
    var shots = clip.crowd.shots;
    var extra = details != null && names == null && shots.size() > ReplayCrowd.LEGACY_SHOTS
        ? new ArrayList<>(shots.subList(ReplayCrowd.LEGACY_SHOTS, shots.size())) : null;
    trimLegacyShots(clip);
    byte[] base = fitRelay(clip, room);
    if (extra != null) shots.addAll(extra);
    return base == null || names == null ? base : details.wrap(names.share(base, budget), true, budget);
  }

  private static byte[] fitPublic(ReplayClip clip, int budget, boolean rich, boolean pvp, ReplayDetails info)
      throws IOException {
    boolean standard = info != null;
    ShareKind kind = standard ? ShareKind.STANDARD : ShareKind.RETRY;
    for (int stride = 1; stride <= ReplayClip.MAX_FRAMES; stride *= 2) {
      int cap = standard ? (stride <= 4 ? ReplayCrowd.STANDARD_PER_TYPE : stride <= 8 ? 5 : stride <= 16 ? 1 : 0)
          : !pvp || stride != 1 && (!rich || stride > 8) ? 0 : stride == 1 ? ReplayCrowd.STANDARD_PER_TYPE : 1;
      if (standard && budget > STANDARD_LIMIT && stride <= 4) cap = ReplayCrowd.PLAYER_LIMIT;
      ReplayClip copy = new Projection(clip, kind, stride, cap, 0, rich, Map.of(), 0, standard).build();
      byte[] bytes = standard ? fitDetailed(copy, budget, info, clip.sharedNames) : fitRelay(copy, budget);
      if (bytes != null) return bytes;
    }
    return null;
  }

  private static byte[] fitRelay(ReplayClip clip, int payloadLimit) {
    try {
      return encode(clip, payloadLimit);
    } catch (IOException cannotEncode) {
      return null;
    }
  }

  private static Set<Integer> playerKeys(ReplayClip clip) {
    Set<Integer> players = new HashSet<>();
    for (var frame : clip.crowd.frames)
      for (var member : frame.members) if (member.model < 0) players.add(member.key);
    return players;
  }

  static Map<String, Integer> pvpFighters(ReplayClip clip) {
    String opponent = clip.pkVictim == null ? clip.killer : RecentDeaths.playerKey(clip.pkVictim);
    if (opponent == null || !clip.combatants.containsValue(opponent)) return Map.of();
    Map<String, Integer> fighters = new HashMap<>();
    fighters.put(opponent, 0);
    boolean opponentObserved = false;
    for (int i = clip.crowd.frames.size() - 1; i >= 0; i--) {
      ReplayCrowd.Frame frame = clip.crowd.frames.get(i);
      if (frame.time > clip.eventTime()) continue;
      for (var member : frame.members) {
        if (member.model >= 0) continue;
        String fighter = clip.combatants.get(member.key);
        if (fighter == null) continue;
        if (opponent.equals(fighter)) opponentObserved = true;
        if (fighters.size() < ReplayCrowd.PLAYER_LIMIT) fighters.putIfAbsent(fighter, fighters.size());
      }
    }
    return opponentObserved ? fighters : Map.of();
  }

  private static final class Projection {
    final ReplayClip source, copy;
    final ShareKind mode;
    final int stride, cap, level, npcStart;
    final boolean detailed, privateSource;
    final Map<String, Integer> fighters;
    final Map<Integer, Integer> npcs = new HashMap<>(), looks;
    final Set<Integer> kept;

    Projection(ReplayClip source, ShareKind mode, int stride, int cap, int level,
        boolean rich, Map<String, Integer> fighters, int npcStart, boolean detailed) {
      this.source = source;
      this.mode = mode;
      this.stride = stride;
      this.cap = cap;
      this.level = level;
      this.fighters = fighters;
      this.npcStart = npcStart;
      this.detailed = detailed;
      privateSource = mode.privateSource();
      kept = mode == ShareKind.STANDARD ? new HashSet<>() : Set.of();
      Map<Integer, Integer> appearances = new HashMap<>();
      copy = relayClip(source, stride, appearances);
      copy.rich = copy.localMotion = copy.publicTrack = rich;
      looks = mode == ShareKind.LEGACY ? appearances : sharedLookIndices(source, copy);
      if (mode != ShareKind.LEGACY) copy.availableFrom = source.availableFrom;
    }

    ReplayClip build() {
      if (mode == ShareKind.RICH || mode == ShareKind.STANDARD) copy.items = source.items;
      if (mode == ShareKind.RICH) {
        remapPrimary();
        if (level < 7) for (var frame : source.arena.frames) {
          var snapshot = frame.snapshot;
          copy.arena.observe(frame.time, level == 0 ? snapshot : new ReplayArena.Snapshot(
              snapshot.floor, snapshot.tornadoes, level < 2 ? snapshot.impacts : List.of()));
        }
      } else if (mode == ShareKind.STANDARD && stride == 1) copy.arena.frames.addAll(source.arena.frames);
      crowd();
      if (mode == ShareKind.RICH && detailed) copy.killer = copy.combatants.get(0);
      hits();
      shots();
      return copy;
    }

    private int playerSlot(int key) {
      if (!privateSource) return key < cap ? key : -1;
      String fighter = source.combatants.get(key);
      Integer slot = fighter == null ? null : fighters.get(fighter);
      return slot == null || slot >= cap ? -1 : slot;
    }

    private boolean barsChanged(ReplayCrowd.Frame frame, int[] fills) {
      Arrays.fill(fills, -2);
      for (var member : frame.members) {
        if (member.model >= 0) continue;
        int slot = playerSlot(member.key);
        if (slot < 0 || fills[slot] != -2) continue;
        if (member.actor.barDelay > 0) return true;
        fills[slot] = member.actor.playerBar;
      }
      var previous = copy.crowd.frames;
      if (!previous.isEmpty()) for (var member : previous.get(previous.size() - 1).members) {
        if (member.model >= 0 || member.actor.playerBar < 0) continue;
        if (fills[member.key] != member.actor.playerBar) return true;
        fills[member.key] = -2;
      }
      for (int fill : fills) if (fill >= 0) return true;
      return false;
    }

    void crowd() {
      int crowdStride = mode == ShareKind.RICH || mode == ShareKind.STANDARD ? Math.min(stride, 4) : 1;
      int[] fills = detailed && crowdStride > 1 ? new int[cap] : null;
      if (mode == ShareKind.STANDARD) for (var frame : copy.frames)
        if (frame.state.npc != null && frame.state.npc.crowdKey >= 0) kept.add(frame.state.npc.crowdKey);
      ReplayClip primaryTrack = privateSource ? source : copy;
      for (int i = 0; cap > 0 && i < source.crowd.frames.size(); i++) {
        var frame = source.crowd.frames.get(i);
        if (skipCrowdFrame(source, i, crowdStride) && (fills == null || !barsChanged(frame, fills))) continue;
        NpcData primary = copy.rich && mode != ShareKind.RETRY
            ? primaryTrack.frames.get(primaryTrack.frameAt(frame.time)).state.npc : null;
        int count = primary == null ? 0 : 1;
        List<Member> visible = new ArrayList<>();
        boolean[] shown = privateSource ? new boolean[cap] : null;
        for (var member : frame.members) {
          Member projected;
          if (member.model >= 0) {
            if (!copy.rich || mode == ShareKind.RETRY || count >= Math.min(cap, ReplayCrowd.NPC_LIMIT)
                || primary != null && primary.crowdKey == member.key) continue;
            count++;
            projected = privateSource ? new Member(npcKey(npcs, member.key, npcStart), member.model, member.actor) : member;
          } else {
            int id = playerSlot(member.key);
            if (id < 0 || privateSource && shown[id]) continue;
            if (privateSource) shown[id] = true;
            if (mode == ShareKind.RICH && detailed)
              copy.combatants.putIfAbsent(id, source.combatants.get(member.key));
            projected = new Member(id, ~shareLook(source, copy, looks, ~member.model), member.actor);
          }
          visible.add(projected);
          if (mode == ShareKind.STANDARD) kept.add(projected.key);
        }
        copy.crowd.addVisibleFrame(frame.time, visible);
      }
    }

    void hits() {
      Set<Integer> players = null;
      for (int i=0; i<copy.frames.size(); i++) {
        var frame = copy.frames.get(i);
        int key = frame.state.hitPlayer;
        if (key < 0) continue;
        if (players == null) players = playerKeys(copy);
        String person = source.combatants.get(key);
        Integer slot = source.publicTrack ? Integer.valueOf(key) : person == null || mode == ShareKind.LEGACY && stride != 1 ? null : fighters.get(person);
        State state = ReplayClip.snapshot(frame.state,frame.state.hp,frame.state.visible,false);
        state.hitPlayer = slot != null && players.contains(slot) ? slot : -1;
        if (state.hitPlayer < 0) state.hit = null;
        copy.frames.set(i,new Frame(frame.time,frame.look,state));
      }
    }

    void remapPrimary() {
      for (int i = 0; i < copy.frames.size(); i++) {
        Frame frame = copy.frames.get(i);
        NpcData npc = frame.state.npc;
        if (npc == null) continue;
        State state = ReplayClip.snapshot(frame.state, frame.state.hp, frame.state.visible, false);
        state.npc = new NpcData();
        state.npc.id = npc.id;
        state.npc.actor = npc.actor;
        state.npc.scale = npc.scale;
        state.npc.hp = npc.hp;
        state.npc.index = npc.index;
        state.npc.crowdKey = npc.crowdKey < 0 ? -1 : npcKey(npcs, npc.crowdKey, npcStart);
        copy.frames.set(i, new Frame(frame.time, frame.look, state));
      }
    }

    void shots() {
      if (mode == ShareKind.RETRY) {
        if (copy.rich && stride < 1024) copy.crowd.shots.addAll(source.crowd.shots);
        return;
      }
      if (mode == ShareKind.LEGACY && copy.crowd.frames.isEmpty() || mode == ShareKind.RICH && level >= 8
          || mode == ShareKind.STANDARD && stride > 16) return;
      int limit = mode == ShareKind.LEGACY || mode == ShareKind.RICH && (!detailed || level == 7)
          || mode == ShareKind.STANDARD && stride > 4 ? ReplayCrowd.LEGACY_SHOTS : ReplayCrowd.MAX_SHOTS;
      for (var shot : source.crowd.shots) {
        if (copy.crowd.shots.size() >= limit) break;
        int target = shot.target;
        if (privateSource) {
          Integer fighter = shot.combatant == null ? null : fighters.get(RecentDeaths.playerKey(shot.combatant));
          if ((mode == ShareKind.LEGACY || !shot.npcShot) && (fighter == null || fighter >= cap)) continue;
          if (mode == ShareKind.LEGACY) {
            copy.crowd.shots.add(new Shot(shot.time, shot.effect, shot.delay, shot.duration,
                shot.fromX, shot.fromY, shot.toX, shot.toY));
            continue;
          }
          if (target >= 0) target = shot.npcShot ? npcs.getOrDefault(target, Shot.TILE) : fighter;
        } else if (target >= 0 && !kept.contains(target)) target = Shot.TILE;
        copy.crowd.shots.add(target == shot.target ? shot : shot.tracking(target));
      }
    }
  }

  private static ReplayClip copyHeader(ReplayClip from) {
    ReplayClip to = new ReplayClip();
    to.name = from.name;
    to.pkVictim = from.pkVictim;
    to.revision = from.revision;
    to.origin = from.origin;
    return to;
  }

  private static ReplayClip relayClip(ReplayClip clip, int stride, Map<Integer, Integer> lookIndices) {
    ReplayClip shared = copyHeader(clip);
    shared.tenFour = clip.tenFour;
    shared.bank = clip.pkVictim == null ? clip.bank : null;
    shared.sceneChanges.addAll(clip.sceneChanges);
    shared.overheads.addAll(clip.overheads);
    for (int i = 0; i < clip.frames.size(); i++) {
      Frame frame = clip.frames.get(i);
      if (i % stride == 0 || i == clip.frames.size() - 1 || importantFrame(clip, frame, clip.frames.get(i - 1))
          || stride <= 4 && animationChanged(frame.state, clip.frames.get(i - 1).state)) {
        int look = shareLook(clip, shared, lookIndices, frame.look);
        shared.frames.add(new Frame(frame.time, look, frame.state));
      }
    }
    return shared;
  }

  private static boolean importantFrame(ReplayClip clip, Frame frame, Frame previous) {
    return frame.time == clip.eventTime() || frame.look != previous.look || frame.state.hit != null
        || frame.state.shot != null || frame.state.hp != previous.state.hp || frame.state.visible != previous.state.visible
        || frame.state.max_hp != previous.state.max_hp || npcChanged(frame.state.npc, previous.state.npc)
        || clip.sceneChanges.stream().anyMatch(location -> frame.time == location.time);
  }

  private static boolean animationChanged(State current, State previous) {
    return current.actor.seq != previous.actor.seq || current.npc != null && previous.npc != null
        && current.npc.actor.seq != previous.npc.actor.seq;
  }

  private static boolean npcChanged(NpcData current, NpcData previous) {
    return current != previous && (current == null || previous == null || current.id != previous.id
        || current.hp != previous.hp || current.scale != previous.scale);
  }

  private static Map<Integer, Integer> sharedLookIndices(ReplayClip source, ReplayClip shared) {
    Map<Integer, Integer> indices = new HashMap<>();
    for (int i = 0; i < shared.looks.size(); i++) indices.put(source.looks.indexOf(shared.looks.get(i)), i);
    return indices;
  }

  private static int shareLook(ReplayClip clip, ReplayClip shared, Map<Integer, Integer> indices, int index) {
    return indices.computeIfAbsent(index, original -> {
      int next = shared.looks.size();
      shared.looks.add(clip.looks.get(original));
      return next;
    });
  }

  static boolean validRelayPayload(ReplayClip clip) {
    if (!clip.names.empty()) return false;
    if (!eligibleForRelay(clip)) return false;
    if (clip.rich) {
      if (!clip.publicTrack) return false;
      int firstNpc = Integer.MAX_VALUE, lastPlayer = -1;
      for (var frame : clip.frames) {
        NpcData primary = frame.state.npc;
        if (primary != null && primary.crowdKey >= 0) firstNpc = Math.min(firstNpc, primary.crowdKey);
      }
      for (var frame : clip.crowd.frames) {
        NpcData primary = clip.frames.get(clip.frameAt(frame.time)).state.npc;
        int npcs = primary == null ? 0 : 1;
        for (var member : frame.members) {
          if (member.model >= 0 && (++npcs > ReplayCrowd.NPC_LIMIT
              || primary != null && primary.crowdKey == member.key)) return false;
          if (member.model >= 0) firstNpc = Math.min(firstNpc, member.key);
          else lastPlayer = Math.max(lastPlayer, member.key);
        }
      }
      return lastPlayer < ReplayCrowd.PLAYER_LIMIT && firstNpc >=
          (lastPlayer < ReplayCrowd.STANDARD_PER_TYPE ? ReplayCrowd.STANDARD_PER_TYPE : ReplayCrowd.PLAYER_LIMIT);
    }
    if (clip.crowd.empty()) return true;
    boolean fighters = false;
    for (var frame : clip.crowd.frames) {
      for (var member : frame.members) {
        if (member.model >= 0 || member.key >= ReplayCrowd.STANDARD_PER_TYPE) return false;
        fighters = true;
      }
    }
    return fighters;
  }

  static byte[] encode(ReplayClip clip) throws IOException {
    return encode(clip, LOCAL_LIMIT);
  }

  static byte[] encodePrivate(ReplayClip clip) throws IOException {
    if (clip.publicTrack || clip.fromRelay) return encode(clip);
    ReplayNames retained = new ReplayNames();
    ReplayDetails details = clip.rich ? new ReplayDetails(clip, clip.sharedNames) : null;
    int budget = details == null ? LOCAL_LIMIT : LOCAL_LIMIT - details.reserve();
    byte[] events = encode(clip, budget, retained);
    byte[] local = retained.local(events);
    if (!clip.rich) return local;
    byte[] result = details.wrapScene(local.length <= budget ? local : events, false);
    if (clip.unconfirmed && clip.kind != ReplayDetails.HCW) result[1] |= (byte)128;
    return result;
  }

  private static byte[] encode(ReplayClip clip, int budget) throws IOException {
    return encode(clip, budget, null);
  }

  private static byte[] encode(ReplayClip clip, int budget, ReplayNames retained) throws IOException {
    validate(clip);
    boolean objects = clip.arena.frames.stream().anyMatch(frame -> !frame.snapshot.props.isEmpty());
    int version = clip.rich ? RICH : objects ? LOCAL_OBJECTS : !clip.arena.frames.isEmpty() ? LOCAL_ARENA : clip.localMotion ? LOCAL_MOTION
        : clip.pkVictim != null ? PK
        : !clip.crowd.empty() ? CROWD : clip.duration == ReplayClip.LENGTH
        ? (clip.normalWorld || !clip.sceneChanges.isEmpty() ? SCENES : LONG)
        : (clip.bank != null ? BANK : clip.overheads.isEmpty() ? BASE : OVERHEADS);
    Wire w = new Wire();
    w.clip(clip, version, clip.tenFour, objects, retained);
    int limit = wireLimit(version);
    check(w.out.size() <= rawLimit(version), "too many event bytes");
    byte[] raw = w.out.array();
    int rawSize = w.out.size();
    byte[] wire = new byte[Math.min(budget, limit) + 1];
    wire[0] = (byte) (version | (clip.tenFour ? TEN_FOUR : 0));
    int count = compress(raw, rawSize, wire, Deflater.DEFAULT_COMPRESSION);
    boolean triedBest = count < 0 && budget <= LIMIT;
    if (triedBest) count = compress(raw, rawSize, wire, Deflater.BEST_COMPRESSION);
    check(count >= 0, "replay exceeds encoded size limit");
    byte[] events = Arrays.copyOf(wire, count);
    if (clip.items == null) return events;
    check(version == RICH && (clip.items.inventory != null || clip.items.equipment != null), "invalid item snapshot");
    Wire items = new Wire();
    items.stacks(clip.items.inventory, ReplayItems.CAPACITY);
    items.stacks(clip.items.equipment, ReplayItems.WORN.length);
    int size = items.out.size();
    int available = Math.min(budget, limit) - size - 3;
    if (!triedBest && count > available && available > 1) {
      int packed = compress(raw, rawSize, wire, Deflater.BEST_COMPRESSION);
      if (packed > 0 && packed <= available) {
        count = packed;
        events = Arrays.copyOf(wire, count);
      }
    }
    if (count > available) {
      check(clip.publicTrack, "local replay with items exceeds encoded size limit");
      return events;
    }
    return ByteBuffer.allocate(count + size + 3).put((byte) WITH_ITEMS).putShort((short) size)
        .put(items.out.array(), 0, size).put(events).array();
  }

  static byte[] withoutItems(byte[] wire) {
    if (wire[0] != WITH_ITEMS) return wire;
    int offset = 3 + Short.toUnsignedInt(ByteBuffer.wrap(wire).getShort(1));
    return Arrays.copyOfRange(wire, offset, wire.length);
  }

  private static final class EventBytes extends ByteArrayOutputStream {
    byte[] array() { return buf; }
  }

  private static int compress(byte[] raw, int size, byte[] wire, int level) {
    Deflater deflater = new Deflater(level, true);
    try {
      int count = compress(deflater, raw, size, wire, 1);
      return count >= 0 && count < wire.length ? count : -1;
    } finally {
      deflater.end();
    }
  }

  static int compress(Deflater zip, byte[] raw, int length, byte[] wire, int prefix) {
    zip.reset();
    zip.setInput(raw, 0, length);
    zip.finish();
    int count = prefix + zip.deflate(wire, prefix, wire.length - prefix);
    return zip.finished() ? count : -1;
  }

  static ReplayClip decode(byte[] wire) throws IOException {
    check(wire.length > 1 && wire.length <= LOCAL_LIMIT, "invalid event length");
    if (ReplayDetails.envelope(wire)) return ReplayDetails.read(wire);
    if (wire[0] == ReplayNames.PRIVATE || wire[0] == ReplayNames.SHARED) return ReplayNames.read(wire);
    if (wire[0] == WITH_ITEMS) {
      check(wire.length >= 7, "missing item header");
      int size = Short.toUnsignedInt(ByteBuffer.wrap(wire).getShort(1));
      check(size >= 2 && size <= MAX_ITEM_BYTES && size + 4 < wire.length && (wire[3 + size] & ~TEN_FOUR) == RICH,
          "invalid item header");
      Wire items = new Wire(ByteBuffer.wrap(wire, 3, size));
      var inventory = items.stacks(null, ReplayItems.CAPACITY);
      var equipment = items.stacks(null, ReplayItems.WORN.length);
      check(!items.in.hasRemaining() && (inventory != null || equipment != null), "invalid item snapshot");
      ReplayClip clip = decode(withoutItems(wire));
      clip.items = new ReplayItems(inventory, equipment);
      return clip;
    }
    check(baseTrack(wire[0]), "invalid event version");
    boolean tenFour = (wire[0] & TEN_FOUR) != 0;
    int version = wire[0] & ~TEN_FOUR;
    check(wire.length <= wireLimit(version), "invalid event length for this version");
    int rawLimit = rawLimit(version);
    Wire r = new Wire(inflate(wire, 1, wire.length - 1, rawLimit, true));
    ReplayClip clip = r.clip(new ReplayClip(), version, tenFour, version >= LOCAL_OBJECTS, null);
    check(!r.in.hasRemaining(), "trailing event data");
    validate(clip);
    return clip;
  }

  static ByteBuffer inflate(byte[] packed, int offset, int length, int max, boolean raw) throws IOException {
    check(max >= 0 && max < Integer.MAX_VALUE, "invalid expansion limit");
    int limit = max + 1;
    byte[] result = new byte[(int)Math.min(limit, Math.max(1024L, 2L * length))];
    Inflater inflater = new Inflater(raw);
    try {
      inflater.setInput(packed, offset, length);
      int size = 0;
      while (!inflater.finished()) {
        if (size == result.length) {
          check(result.length < limit, "invalid compressed events");
          result = Arrays.copyOf(result, (int)Math.min(limit, 2L * result.length));
        }
        int added = inflater.inflate(result, size, result.length - size);
        size += added;
        check(size <= max && (added != 0 || inflater.finished()), "invalid compressed events");
      }
      check(inflater.getRemaining() == 0, "invalid compressed events");
      return ByteBuffer.wrap(result, 0, size);
    } catch (DataFormatException e) {
      throw new IOException("invalid compressed events", e);
    } finally {
      inflater.end();
    }
  }

  @FunctionalInterface
  interface ByteSource { int read() throws IOException; }

  static long readUnsigned(ByteSource source, int bits) throws IOException {
    long result = 0;
    for (int shift = 0; shift < bits; shift += 7) {
      int b = source.read();
      check(b >= 0 && (bits - shift > 7 || b < (1 << (bits - shift))), "event integer overflow or truncation");
      result |= (long)(b & 127) << shift;
      if ((b & 128) == 0) return result;
    }
    throw new IOException("event integer overflow");
  }

  static void writeUnsigned(OutputStream out, long value) throws IOException {
    while (value >= 128) {
      out.write((int) value | 128);
      value >>>= 7;
    }
    out.write((int) value);
  }

  private static int wireLimit(int version) {
    return version >= LOCAL_ARENA ? LOCAL_LIMIT : version >= CROWD ? CROWD_LIMIT : STANDARD_LIMIT;
  }

  private static int rawLimit(int version) {
    return version >= LOCAL_ARENA ? LOCAL_RAW_LIMIT : version >= CROWD ? CROWD_RAW_LIMIT : RAW_LIMIT;
  }

  private static void validate(ReplayClip clip) throws IOException {
    check(clip.duration == ReplayClip.LENGTH || clip.duration == 7000, "invalid replay duration");
    check(!clip.tenFour || clip.duration == ReplayClip.LENGTH, "invalid replay window");
    check(!clip.rich || (clip.localMotion && clip.availableFrom >= 0 && clip.availableFrom <= clip.eventTime()),
        "invalid event start");
    check(!clip.localMotion || (clip.duration == ReplayClip.LENGTH && (clip.rich || clip.pkVictim == null)),
        "invalid local motion replay");
    check(clip.localMotion || clip.arena.frames.isEmpty(), "invalid arena size");
    check(clip.pkVictim == null || (eligibleForRelay(clip) && clip.bank == null
        && ReplayNames.valid(clip.pkVictim) && !clip.pkVictim.isBlank()
        && !clip.pkVictim.replace('_', ' ').strip().equalsIgnoreCase(clip.name.replace('_', ' ').strip())),
        "invalid PK subject");
    int marker = clip.eventTime();
    int maxFrames = clip.duration == ReplayClip.LENGTH ? ReplayClip.MAX_FRAMES : 240;
    check(!clip.looks.isEmpty() && clip.looks.size() <= (clip.crowd.empty() && !clip.rich ? ReplayClip.LEGACY_MAX_LOOKS : ReplayClip.MAX_LOOKS),
        "invalid outfit count");
    check(!clip.frames.isEmpty() && clip.frames.get(0).time == (clip.rich ? clip.availableFrom : 0) && clip.frames.size() <= maxFrames,
        "invalid event count or start time");
    boolean marked = false;
    Set<Integer> players = null;
    for (var frame : clip.frames) {
      check(frame.look >= 0 && frame.look < clip.looks.size(), "invalid event outfit");
      State state = frame.state;
      if (state.hitPlayer != -1) {
        if (players == null) players = playerKeys(clip);
        check(clip.tenFour && state.hit != null && !ReplayClip.npcHit(state.hit)
            && players.contains(state.hitPlayer), "invalid player hitsplat");
      }
      validateActor(state.actor);
      if (state.npc != null) {
        validateActor(state.npc.actor);
        check(state.npc.index >= -1 && state.npc.index <= 65535 && state.npc.crowdKey >= -1
            && state.npc.crowdKey <= 65535, "invalid local NPC identity");
      }
      check(state.camera[0] >= 0 && state.camera[0] < 2048
          && state.camera[1] >= 0 && state.camera[1] < 2048
          && state.camera[2] >= 500 && state.camera[2] <= 8192, "invalid camera");
      check(state.shot == null || (state.shot.duration > 0 && state.shot.duration <= 5000),
          "invalid projectile duration");
      if (frame.time == marker && (clip.test || clip.pkVictim != null || state.hp == 0)) marked = true;
    }
    check(marked, "missing replay event");
    check(clip.duration == ReplayClip.LENGTH || (!clip.normalWorld && clip.sceneChanges.isEmpty()), "invalid scene changes");
    for (var location : clip.sceneChanges)
      check(location.time > marker && clip.frames.stream().anyMatch(frame -> frame.time == location.time && frame.state.visible),
          "invalid scene change time");
    validateCrowd(clip);
  }

  static void validateCrowd(ReplayClip clip) throws IOException {
    ReplayCrowd crowd = clip.crowd;
    check(crowd.empty() || clip.duration == ReplayClip.LENGTH, "invalid crowd duration");
    check(crowd.frames.size() <= ReplayCrowd.MAX_SNAPSHOTS && crowd.shots.size() <= ReplayCrowd.MAX_SHOTS,
        "too many crowd events");
    int last = -1;
    BitSet identities = new BitSet();
    for (var frame : crowd.frames) {
      check(frame.time > last && frame.time <= clip.duration, "invalid crowd time");
      last = frame.time;
      int npcs = 0, players = 0;
      identities.clear();
      for (var member : frame.members) {
        check(member.key >= 0 && member.key <= 65535 && !identities.get(member.key), "invalid crowd identity");
        identities.set(member.key);
        if (member.model >= 0) {
          check(member.model <= 65535 && ++npcs <= ReplayCrowd.NPC_LIMIT, "invalid crowd NPC");
        } else {
          check(~member.model < clip.looks.size() && ++players <= ReplayCrowd.PLAYER_LIMIT, "invalid crowd outfit");
        }
        validateActor(member.actor);
      }
    }
    last = -1;
    for (var shot : crowd.shots) {
      check(shot.time >= 0 && shot.time >= last && shot.time <= clip.duration
          && shot.effect >= 0 && shot.effect <= 65535 && Math.abs(shot.delay) <= 5000
          && shot.duration > 0 && shot.duration <= 5000
          && mapPoint(shot.fromX, shot.fromY) && mapPoint(shot.toX, shot.toY), "invalid crowd projectile");
      last = shot.time;
    }
  }

  private static boolean mapPoint(int x, int y) { return x >= 0 && x < 16384 && y >= 0 && y < 16384; }

  private static void validateActor(ActorData actor) throws IOException {
    check(mapPoint(actor.x, actor.y)
        && actor.yaw >= 0 && actor.yaw < 2048, "actor outside map");
    MotionData motion = actor.motion;
    check(motion == null || (motion.x >= 0 && motion.x < 128 && motion.y >= 0 && motion.y < 128
        && validAnimation(motion.movement, motion.frame)),
        "invalid local motion sample");
  }

  private static boolean validAnimation(int sequence, int frame) {
    return sequence >= -1 && sequence <= 65535 && frame >= 0 && frame <= 65535;
  }

  private static boolean validLocalPoint(int x, int y) {
    return x >= 0 && x < (16384 << 7) && y >= 0 && y < (16384 << 7);
  }

  private static void check(boolean valid, String explanation) throws IOException {
    if (!valid) throw new IOException(explanation);
  }

  private static final class Wire {
    final ByteBuffer in;
    final EventBytes out;
    final boolean reading;
    final WriteScratch scratch;

    Wire() { this(null); }
    Wire(ByteBuffer in) {
      this.in = in;
      reading = in != null;
      out = reading ? null : new EventBytes();
      scratch = reading ? null : new WriteScratch();
    }

    private static final class WriteScratch {
      final CacheRequest.Look look = new CacheRequest.Look();
      final ActorData actor = new ActorData();
      final NpcData npc = new NpcData();
      final ShotData shot = new ShotData();
      final State state = new State();
      final OverheadData overhead = new OverheadData();
    }

    int b(int value) throws IOException {
      if (!reading) { out.write(value); return value; }
      check(in.hasRemaining(), "incomplete event data");
      return in.get() & 255;
    }

    int b(int value, int max) throws IOException {
      int n = b(value);
      check(n >= 0 && n <= max, "event byte outside range");
      return n;
    }

    long big(long value) throws IOException {
      if (!reading) {
        check(value >= 0, "negative unsigned event field");
        writeUnsigned(out, value);
        return value;
      }
      return readUnsigned(() -> b(0), 63);
    }

    private long bounded(long value, long max) throws IOException {
      long n = big(value);
      check(n <= max, "event field outside range");
      return n;
    }

    int u(int value, int max) throws IOException { return (int)bounded(value, max); }

    int s(int value, long max) throws IOException {
      long n = bounded(((long)value << 1) ^ (value >> 31), max);
      return (int)((n >>> 1) ^ -(n & 1));
    }

    boolean f(boolean value) throws IOException {
      int n = b(value ? 1 : 0);
      if (reading) check(n <= 1, "invalid event flag");
      return n != 0;
    }

    String text(String value) throws IOException {
      if (!reading) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        check(bytes.length <= 160, "invalid player name");
        big(bytes.length);
        out.write(bytes);
        return value;
      }
      int size = u(0, 160);
      check(in.remaining() >= size, "truncated player name");
      byte[] bytes = new byte[size];
      in.get(bytes);
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    int u16(int value) throws IOException { return u(value, 65535); }
    int s16(int value) throws IOException { return s(value, 65535); }
    int optional(int value) throws IOException { return u(value + 1, 65536) - 1; }
    int coordinate(int value) throws IOException { return u(value, (16384 << 7) - 1); }

    int[] chunks(int[] source) throws IOException {
      if (!f(source != null)) return null;
      return numbers(source, 25, true, value -> s(value, 0xffffffffL));
    }

    private static final Location EMPTY_LOCATION = new Location(0, 0, 0, 0, null);

    Location location(Location source, int time, boolean origin) throws IOException {
      if (reading) source = EMPTY_LOCATION;
      int plane = origin ? b(source.plane, 3) : 0;
      int x = s16(source.x), y = s16(source.y);
      if (!origin) plane = b(source.plane, 3);
      check(mapPoint(x, y), "invalid replay location");
      int[] chunks = chunks(source.chunks);
      return reading ? new Location(time, plane, x, y, chunks) : source;
    }

    int[][] icons(int[][] source, int max) throws IOException {
      int count = u(source == null ? 0 : source.length, max);
      if (reading) source = new int[count][2];
      for (int[] icon : source) {
        int id = u16(icon[0]), sprite = u(icon[1], 255);
        if (reading) { icon[0] = id; icon[1] = sprite; }
      }
      return source;
    }

    ReplayClip clip(ReplayClip clip, int version, boolean tenFour, boolean objects, ReplayNames retained) throws IOException {
      boolean rich = version == RICH, local = reading ? version >= LOCAL_MOTION : clip.localMotion;
      if (reading) {
        clip.tenFour = tenFour; clip.localMotion = local; clip.rich = rich;
      }
      String name = text(clip.name);
      int start = rich ? u(clip.availableFrom, clip.eventTime()) : 0;
      boolean publicTrack = rich && f(clip.publicTrack);
      String victim = version == PK || rich && f(clip.pkVictim != null) ? text(clip.pkVictim) : null;
      boolean test = f(clip.test);
      int revision = u16(clip.revision);
      Location origin = location(clip.origin, 0, true);
      if (reading) {
        clip.name = name; clip.availableFrom = start; clip.publicTrack = publicTrack;
        clip.pkVictim = victim; clip.test = test; clip.revision = revision; clip.origin = origin;
        clip.duration = version < LONG ? 7000 : ReplayClip.LENGTH;
      }
      int maxFrames = version < LONG ? 240 : ReplayClip.MAX_FRAMES;
      transfer(clip.looks, version >= CROWD ? ReplayClip.MAX_LOOKS : ReplayClip.LEGACY_MAX_LOOKS, this::look);
      timed(clip.frames, maxFrames, clip.duration, false, false, frame -> frame.time,
          (frame, time) -> {
            int look = b(reading ? 0 : frame.look);
            State pose = state(reading ? null : frame.state, local, rich, tenFour);
            return reading ? new Frame(time, look, pose) : frame;
          });
      if (version >= OVERHEADS) timed(clip.overheads, maxFrames, clip.duration, false, true,
          frame -> frame.time, (frame, time) -> {
        OverheadData out = reading ? new OverheadData() : scratch.overhead;
        OverheadData source = reading ? out : frame.icons;
        out.player = icons(source.player, 2);
        out.npc = icons(source.npc, 8);
        out.player_bar = f(source.player_bar);
        return reading ? new ReplayClip.Overheads(time, out) : frame;
      });
      if (version == BANK || version >= LONG && f(clip.bank != null)) {
        long gp = big(clip.bank == null ? 0 : clip.bank.gp);
        boolean partial = f(clip.bank != null && clip.bank.partial);
        if (reading) clip.bank = new LocalBankValue.Report(gp, partial);
      }
      if (version >= SCENES) {
        boolean normalWorld = f(clip.normalWorld);
        if (reading) clip.normalWorld = normalWorld;
        timed(clip.sceneChanges, ReplayClip.MAX_SCENE_CHANGES, clip.duration, false, true,
            map -> map.time, (map, time) -> location(map, time, false));
      }
      if (version >= CROWD) crowd(clip, retained);
      if (version >= LOCAL_ARENA) arena(clip.arena, clip.duration, objects || rich);
      return clip;
    }

    ReplayItems.Stack[] stacks(ReplayItems.Stack[] source, int size) throws IOException {
      if (!f(source != null)) return null;
      if (reading) source = new ReplayItems.Stack[size];
      check(source.length == size, "invalid container length");
      for (int i = 0; i < size; i++) {
        var item = source[i];
        if (item != null)
          check(item.id >= 0 && item.id <= ReplayItems.MAX_ID && item.quantity > 0, "invalid item stack");
        int id = u(item == null ? 0 : item.id + 1, ReplayItems.MAX_ID + 1) - 1;
        if (id < 0) continue;
        int quantity = u(item == null ? 0 : item.quantity, Integer.MAX_VALUE);
        check(quantity > 0, "empty item stack");
        if (reading) source[i] = new ReplayItems.Stack(id, quantity);
      }
      return source;
    }

    @FunctionalInterface interface NumberField { int transfer(int value) throws IOException; }

    int[] numbers(int[] source, int maxCount, boolean exact, NumberField field) throws IOException {
      int count = u(source == null ? 0 : source.length, maxCount);
      check(!exact || count == maxCount, "invalid instance chunk count");
      if (reading) source = new int[count];
      for (int i = 0; i < count; i++) {
        int value = field.transfer(source[i]);
        if (reading) source[i] = value;
      }
      return source;
    }

    short[][] overrides(short[][] source) throws IOException {
      int count = u(source == null ? 0 : source.length, 32);
      if (reading) source = new short[count][];
      for (int i = 0; i < count; i++) {
        var row = source[i];
        if (!f(row != null)) continue;
        int length = u(row == null ? 0 : row.length, 256);
        if (reading) source[i] = row = new short[length];
        for (int j = 0; j < length; j++) {
          short v = (short)s16(row[j]);
          if (reading) row[j] = v;
        }
      }
      return source;
    }

    CacheRequest.Look look(CacheRequest.Look source) throws IOException {
      var out = reading ? new CacheRequest.Look() : scratch.look;
      if (reading) source = out;
      out.gender = b(source.gender);
      out.morph = s(source.morph, 0xffffffffL);
      out.slots = numbers(source.slots, 32, false, this::u16);
      out.colors = numbers(source.colors, 32, false, this::b);
      out.dyes = overrides(source.dyes);
      out.textures = overrides(source.textures);
      check(out.dyes.length == out.slots.length && out.textures.length == out.slots.length, "invalid outfit dimensions");
      return out;
    }

    ActorData actor(ActorData source) throws IOException {
      ActorData out = reading ? new ActorData() : scratch.actor;
      if (reading) source = out;
      out.x = s16(source.x);
      out.y = s16(source.y);
      out.yaw = u(source.yaw, 2047);
      out.seq = s16(source.seq);
      out.frame = u16(source.frame);
      return out;
    }

    private static final MotionData EMPTY_MOTION = new MotionData(0, 0, -1, 0, false);

    MotionData motion(MotionData m) throws IOException {
      if (!f(m != null)) return null;
      if (reading) m = EMPTY_MOTION;
      int x = b(m.x), y = b(m.y), movement = optional(m.movement);
      int frame = movement >= 0 ? u16(m.frame) : 0;
      boolean action = f(m.action);
      return reading ? new MotionData(x, y, movement, frame, action) : null;
    }

    NpcData npc(NpcData source) throws IOException {
      if (!f(source != null)) return null;
      NpcData out = reading ? new NpcData() : scratch.npc;
      if (reading) source = out;
      out.id = u16(source.id);
      out.actor = actor(source.actor);
      out.hp = s16(source.hp);
      out.scale = s16(source.scale);
      return out;
    }

    ShotData shot(ShotData source) throws IOException {
      if (!f(source != null)) return null;
      ShotData out = reading ? new ShotData() : scratch.shot;
      if (reading) source = out;
      out.id = s16(source.id);
      out.outgoing = f(source.outgoing);
      out.dx = s16(source.dx);
      out.dy = s16(source.dy);
      out.delay = s16(source.delay);
      out.duration = u(source.duration, 5000);
      return out;
    }

    State state(State source, boolean localMotion, boolean rich, boolean tenFour) throws IOException {
      State out = reading ? new State() : scratch.state;
      if (reading) source = out;
      out.actor = actor(source.actor);
      out.npc = npc(source.npc);
      if (reading) out.camera = rich ? ReplayClip.standardCamera() : null;
      if (!rich) {
        if (reading) out.camera = new int[] {u(0, 2047), u(0, 2047), u(0, 8192)};
        else for (int angle : source.camera) u(angle, 8192);
      }
      out.hp = u16(source.hp);
      out.max_hp = u16(source.max_hp);
      if (f(source.hit != null)) {
        int x = s16(reading ? 0 : source.hit[0]), y = s16(reading ? 0 : source.hit[1]);
        if (reading) out.hit = new int[] {x, y};
        if (tenFour) out.hitPlayer = optional(source.hitPlayer);
      }
      out.shot = shot(source.shot);
      out.visible = f(source.visible);
      if (localMotion) {
        out.actor.motion = motion(source.actor.motion);
        if (out.npc != null) {
          out.npc.actor.motion = motion(source.npc.actor.motion);
          out.npc.index = optional(source.npc.index);
          out.npc.crowdKey = optional(source.npc.crowdKey);
        }
      }
      return out;
    }

    private static final Shot EMPTY_SHOT = new Shot(0, 0, 0, 0, 0, 0, 0, 0);

    void crowd(ReplayClip clip, ReplayNames retained) throws IOException {
      var crowd = clip.crowd;
      var rows = new CrowdRows(clip, retained);
      timed(crowd.frames, ReplayCrowd.MAX_SNAPSHOTS, clip.duration, true, true, frame -> frame.time, rows::transfer);
      timed(crowd.shots, clip.rich && !clip.publicTrack ? ReplayCrowd.MAX_SHOTS : ReplayCrowd.LEGACY_SHOTS,
          clip.duration, true, false, shot -> shot.time, (shot, time) -> {
            if (reading) shot = EMPTY_SHOT;
            int effect = u16(shot.effect), delay = s16(shot.delay), duration = u(shot.duration, 5000);
            int x = u(shot.fromX, 16383), y = u(shot.fromY, 16383);
            int toX = u(shot.toX, 16383), toY = u(shot.toY, 16383);
            return reading ? new Shot(time, effect, delay, duration, x, y, toX, toY) : shot;
          });
    }

    private final class CrowdRows {
      final ReplayClip clip;
      final ReplayNames retained;
      final Map<Integer, Integer> keys = new HashMap<>();
      Member[] previous = new Member[0];
      final BitSet seen = new BitSet();
      CrowdRows(ReplayClip clip, ReplayNames retained) { this.clip = clip; this.retained = retained; }

      ReplayCrowd.Frame transfer(ReplayCrowd.Frame frame, int time) throws IOException {
        int size = u(reading ? 0 : frame.members.length, ReplayCrowd.ACTOR_LIMIT);
        Member[] members = reading ? new Member[size] : frame.members;
        seen.clear();
        for (int index = 0; index < size; index++) {
          Member member = members[index];
          int field = reading ? u(0, 2097151) : 0;
          int key = reading ? field >>> 5 : clip.rich ? member.key : keys.computeIfAbsent(member.key, ignored -> keys.size());
          Member old = previousPose(reading ? key : member.key, index);
          if (!reading) {
            if (retained != null && member.model < 0 && old == null)
              retained.remember(key, clip.names.get(member.key));
            field = u(key << 5 | deltaFields(member, old), 2097151);
          }
          Member pose = actorDelta(key, field & ALL_FIELDS, member, old);
          if (reading) {
            check(!seen.get(key), "duplicate crowd identity");
            seen.set(key);
            members[index] = pose;
          }
        }
        previous = members;
        return reading ? new ReplayCrowd.Frame(time, members) : frame;
      }

      private Member previousPose(int key, int index) {
        if (index < previous.length && previous[index].key == key) return previous[index];
        for (Member member : previous) if (member.key == key) return member;
        return null;
      }
    }

    private static int deltaFields(Member member, Member previous) {
      if (previous == null) return ALL_FIELDS;
      var actor = member.actor;
      var old = previous.actor;
      return (member.model != previous.model ? MODEL : 0)
          | (actor.x != old.x || actor.y != old.y ? POSITION : 0)
          | (actor.yaw != old.yaw ? YAW : 0) | (actor.seq != old.seq ? SEQUENCE : 0)
          | (actor.frame != old.frame ? FRAME : 0);
    }

    private Member actorDelta(int key, int fields, Member member, Member previous) throws IOException {
      if (previous == null) {
        check(fields == ALL_FIELDS, "invalid first crowd pose");
        int model = s(reading ? 0 : member.model, 131071);
        ActorData actor = actor(reading ? null : member.actor);
        return reading ? new Member(key, model, actor) : member;
      }
      if (fields == 0) return previous;
      int model = (fields & MODEL) != 0 ? s(reading ? 0 : member.model, 131071) : previous.model;
      ActorData out = reading ? new ActorData() : scratch.actor;
      ActorData actor = reading ? out : member.actor, old = previous.actor;
      out.x = old.x + ((fields & POSITION) != 0 ? s16(actor.x - old.x) : 0);
      out.y = old.y + ((fields & POSITION) != 0 ? s16(actor.y - old.y) : 0);
      out.yaw = (old.yaw + ((fields & YAW) != 0 ? s16(((actor.yaw - old.yaw + 1024) & 2047) - 1024) : 0)) & 2047;
      out.seq = (fields & SEQUENCE) != 0 ? s16(actor.seq) : old.seq;
      out.frame = (fields & FRAME) != 0 ? u16(actor.frame) : old.frame;
      return reading ? new Member(key, model, out) : member;
    }

    @FunctionalInterface
    interface Row<T> { T transfer(T value) throws IOException; }

    <T> void transfer(List<T> target, int max, Row<T> row) throws IOException {
      int count = u(target.size(), max);
      if (reading) {
        if (target instanceof ArrayList) ((ArrayList<?>)target).ensureCapacity(count);
        for (int i = 0; i < count; i++) target.add(row.transfer(null));
      } else for (T value : target) row.transfer(value);
    }

    <T> List<T> rows(List<T> source, int max, Row<T> row) throws IOException {
      List<T> result = reading ? new ArrayList<>() : source;
      transfer(result, max, row);
      return reading ? List.copyOf(result) : result;
    }

    @FunctionalInterface
    interface TimedRow<T> { T transfer(T source, int time) throws IOException; }

    <T> void timed(List<T> target, int max, int duration, boolean delta, boolean strict,
        ToIntFunction<T> timestamp, TimedRow<T> row) throws IOException {
      int count = u(target.size(), max), previous = 0;
      for (int i = 0; i < count; i++) {
        T source = reading ? null : target.get(i);
        int time = reading ? 0 : timestamp.applyAsInt(source);
        time = delta ? previous + u(reading ? 0 : time - previous, duration - previous) : u(time, duration);
        check(time >= previous && (!strict || i == 0 || time > previous), "invalid timeline order");
        previous = time;
        T value = row.transfer(source, time);
        if (reading) target.add(value);
      }
    }

    private static final ReplayArena.Floor EMPTY_FLOOR = new ReplayArena.Floor(0, 0, 0, 0, 0);
    private static final ReplayArena.Tornado EMPTY_TORNADO = new ReplayArena.Tornado(0, 0, 0, 0, 0, -1, 0);
    private static final ReplayArena.Impact EMPTY_IMPACT = new ReplayArena.Impact(0, 0, 0, 0, 0);
    private static final Prop EMPTY_PROP = Prop.absent(new PropKey(0, 0, 0, 0));

    ReplayArena.Floor floor(ReplayArena.Floor v) throws IOException {
      if (reading) v = EMPTY_FLOOR;
      int x = u(v.x, 16383), y = u(v.y, 16383), id = u16(v.id), type = b(v.type, 31), yaw = u(v.yaw, 2047);
      check(ReplayArena.dangerFloor(id), "invalid arena tile");
      return reading ? new ReplayArena.Floor(x, y, id, type, yaw) : v;
    }

    ReplayArena.Tornado tornado(ReplayArena.Tornado v) throws IOException {
      if (reading) v = EMPTY_TORNADO;
      int index = u16(v.index), id = u16(v.id), x = coordinate(v.x), y = coordinate(v.y);
      int yaw = u(v.yaw, 2047), seq = optional(v.sequence), frame = u16(v.frame);
      check(ReplayArena.tornado(id), "invalid tornado");
      return reading ? new ReplayArena.Tornado(index, id, x, y, yaw, seq, frame) : v;
    }

    ReplayArena.Impact impact(ReplayArena.Impact v) throws IOException {
      if (reading) v = EMPTY_IMPACT;
      int id = u16(v.id), x = coordinate(v.x), y = coordinate(v.y), height = s(v.height, 8192), frame = u16(v.frame);
      return reading ? new ReplayArena.Impact(id, x, y, height, frame) : v;
    }

    Prop prop(Prop source) throws IOException {
      if (reading) source = EMPTY_PROP;
      int kx = u(source.key.x, 16383), ky = u(source.key.y, 16383), id = u(source.key.id, MAX_OBJECT_ID), type = b(source.key.type, 31);
      PropKey key = reading ? new PropKey(kx, ky, id, type) : source.key;
      int model = u(source.model + 1, MAX_OBJECT_ID + 1) - 1;
      if (model < 0) {
        check(validLocalPoint(source.x, source.y) && source.height >= -16384 && source.height < 16384
            && source.yaw >= 0 && source.yaw < 2048 && validAnimation(source.sequence, source.frame), "invalid absent object");
        return reading ? Prop.absent(key) : source;
      }
      int x = coordinate(source.x), y = coordinate(source.y), height = s(source.height, 32767);
      int yaw = u(source.yaw, 2047), sequence = optional(source.sequence), frame = u16(source.frame);
      return reading ? new Prop(key, model, x, y, height, yaw, sequence, frame) : source;
    }

    void arena(ReplayArena arena, int duration, boolean objects) throws IOException {
      var snapshots = new ArenaRows(objects);
      timed(arena.frames, ReplayClip.MAX_FRAMES, duration, false, true, frame -> frame.time, snapshots::transfer);
    }

    private final class ArenaRows {
      final boolean objects;
      List<ReplayArena.Floor> floor = List.of();
      List<Prop> props = List.of();
      ArenaRows(boolean objects) { this.objects = objects; }

      ReplayArena.Frame transfer(ReplayArena.Frame frame, int time) throws IOException {
        var snapshot = reading ? ReplayArena.Snapshot.EMPTY : frame.snapshot;
        if (f(!snapshot.floor.equals(floor))) floor = rows(snapshot.floor, ReplayArena.MAX_FLOORS, Wire.this::floor);
        var tornadoes = rows(snapshot.tornadoes, ReplayArena.MAX_TORNADOES, Wire.this::tornado);
        var impacts = rows(snapshot.impacts, ReplayArena.MAX_IMPACTS, Wire.this::impact);
        if (objects && f(!snapshot.props.equals(props))) {
          List<Prop> previous = props;
          props = rows(snapshot.props, ReplayArena.MAX_PROPS, value -> {
            int reuse = u(reading ? 0 : previous.indexOf(value) + 1, previous.size());
            return reuse == 0 ? prop(value) : previous.get(reuse - 1);
          });
        }
        return reading ? new ReplayArena.Frame(time, new ReplayArena.Snapshot(floor, tornadoes, impacts, props)) : frame;
      }
    }

  }

}
