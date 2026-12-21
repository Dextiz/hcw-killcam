package se.sandr.killcam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import se.sandr.killcam.KillCamRuntime.ActorData;
import se.sandr.killcam.KillCamRuntime.MotionData;
import se.sandr.killcam.KillCamRuntime.NpcData;
import se.sandr.killcam.KillCamRuntime.OverheadData;
import se.sandr.killcam.KillCamRuntime.ShotData;
import se.sandr.killcam.KillCamRuntime.State;

/** The original HCW event format, with Postcard integers and raw DEFLATE. */
final class ReplayCodec {
  static final int LEGACY_RELAY_LIMIT = 8 * 1024;
  static final int STANDARD_LIMIT = 20 * 1024;
  static final int LIMIT = 80_000;
  // Separate negotiation preserves the exact HCW-Max-Payload value understood by 1.1.3.
  static final String BATTLE_HEADER = "HCW-Battle-Max-Payload";
  // A flag on the base track, never on a wrapper. It also signals per-hit player targets.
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
    for (int count = Math.min(ReplayCrowd.STANDARD_PER_TYPE, fighters.size()); count >= 0; count--) {
      ReplayClip view = relayClip(clip, fighters, count, 1);
      mapPlayerHits(clip, view, fighters);
      byte[] data = fitRelay(view, payloadLimit);
      if (data != null) return data;
    }
    // A dense main track can exceed the budget even after removing secondary fighters.
    for (int stride = 2; ; stride *= 2) {
      ReplayClip view = relayClip(clip, Map.of(), 0, stride);
      mapPlayerHits(clip, view, Map.of());
      byte[] data = fitRelay(view, payloadLimit);
      if (data != null) return data;
      if (stride >= clip.frames.size()) throw new IOException("replay exceeds the relay budget");
    }
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean pvp, int budget, boolean rich) throws IOException {
    return encodeForRelay(clip, pvp, budget, rich, null);
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean pvp, int budget, boolean rich, ReplayDetails details)
      throws IOException {
    if (!rich || !clip.rich) return encodeForRelay(rich ? clip : previousWindow(clip), pvp, budget);
    check(eligibleForRelay(clip) && !clip.publicTrack && budget > 0 && budget <= LIMIT, "invalid rich upload");
    // A compatible relay alone is not evidence that the death involved PvP.
    Map<String, Integer> fighters = pvp ? pvpFighters(clip) : Map.of();
    boolean battle = budget > STANDARD_LIMIT;
    // Even in a large fight try sparser samples before removing participants.
    for (int level = 0; level <= 8; level++) {
      int stride = level < 2 ? 1 : 1 << Math.min(level - 1, 6);
      int secondary = battle
          ? (level < 4 ? ReplayCrowd.PLAYER_LIMIT : level == 4 ? 25 : level == 5 ? 10 : level == 6 ? 2 : 0)
          : (level < 4 ? ReplayCrowd.STANDARD_PER_TYPE : level == 4 ? 5 : level == 5 ? 2 : level == 6 ? 1 : 0);
      ReplayClip shared = relayClip(clip, Map.of(), 0, stride);
      shared.rich = shared.localMotion = shared.publicTrack = true;
      shared.items = clip.items;
      shared.availableFrom = clip.availableFrom;
      Map<Integer, Integer> npcs = new HashMap<>();
      int npcStart = battle && fighters.size() > ReplayCrowd.STANDARD_PER_TYPE
          ? ReplayCrowd.PLAYER_LIMIT : ReplayCrowd.STANDARD_PER_TYPE;
      for (int i = 0; i < shared.frames.size(); i++) {
        ReplayClip.Frame frame = shared.frames.get(i);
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
        shared.frames.set(i, new ReplayClip.Frame(frame.time, frame.look, state));
      }
      if (level < 7) {
        for (ReplayArena.Frame frame : clip.arena.frames) {
          ReplayArena.Snapshot s = frame.snapshot;
          shared.arena.observe(frame.time, level == 0 ? s : new ReplayArena.Snapshot(
              s.floor, s.tornadoes, level < 2 ? s.impacts : List.of()));
        }
      }
      if (secondary > 0) shareCrowd(clip, shared, fighters, secondary, Math.min(stride, 4), npcs, npcStart);
      mapPlayerHits(clip, shared, fighters);
      if (level < 8) {
        for (ReplayCrowd.Shot shot : clip.crowd.shots) {
          Integer fighter = shot.combatant == null ? null : fighters.get(RecentDeaths.playerKey(shot.combatant));
          if (!shot.npcShot && (fighter == null || fighter >= secondary)) continue;
          if ((details == null || level == 7) && shared.crowd.shots.size() >= ReplayCrowd.LEGACY_SHOTS) break;
          int target = shot.target;
          if (target >= 0) target = shot.npcShot
              ? npcs.getOrDefault(target, ReplayCrowd.Shot.TILE) : fighter;
          shared.crowd.shots.add(shot.tracking(target));
        }
      }
      if (!validRelayPayload(shared)) continue;
      // Map targets only after the same privacy filter and ID remapping used for the actors.
      if (details != null) details.targets(shared);
      // Keep the inner stream readable by 1.1.3 when the relay removes optional details.
      if (shared.crowd.shots.size() > ReplayCrowd.LEGACY_SHOTS)
        shared.crowd.shots.subList(ReplayCrowd.LEGACY_SHOTS,shared.crowd.shots.size()).clear();
      int room = budget - (details == null ? 0 : details.reserve());
      if (room <= 0) continue;
      byte[] data = fitRelay(shared, room);
      if (data != null) return data;
    }
    throw new IOException("replay exceeds the relay budget");
  }

  private static int npcKey(Map<Integer, Integer> npcs, int source, int first) {
    return npcs.computeIfAbsent(source, ignored -> first + npcs.size());
  }

  private static void shareCrowd(ReplayClip source, ReplayClip shared, Map<String, Integer> fighters,
      int limit, int stride, Map<Integer, Integer> npcKeys, int npcStart) {
    Map<Integer, Integer> looks = sharedLookIndices(source, shared);
    for (int i = 0; i < source.crowd.frames.size(); i++) {
      ReplayCrowd.Frame frame = source.crowd.frames.get(i);
      if (i % stride != 0 && i + 1 < source.crowd.frames.size() && frame.time != source.eventTime()
          && frame.members.length != 0 && source.sceneAt(frame.time) == source.sceneAt(source.crowd.frames.get(i - 1).time))
        continue;
      List<ReplayCrowd.Member> members = new ArrayList<>();
      boolean[] shown = new boolean[limit];
      int npcs = 0;
      NpcData primary = source.frames.get(source.frameAt(frame.time)).state.npc;
      for (ReplayCrowd.Member member : frame.members) {
        if (member.model >= 0) {
          if (primary != null && primary.crowdKey == member.key) continue;
          if (npcs >= Math.min(limit, ReplayCrowd.NPC_LIMIT) - (primary == null ? 0 : 1)) continue;
          npcs++;
          members.add(new ReplayCrowd.Member(npcKey(npcKeys, member.key, npcStart), member.model, member.actor));
        } else {
          String fighter = source.combatants.get(member.key);
          if (fighter == null) continue;
          Integer id = fighters.get(fighter);
          if (id == null || id >= limit || shown[id]) continue;
          shown[id] = true;
          int look = shareLook(source, shared, looks, ~member.model);
          members.add(new ReplayCrowd.Member(id, ~look, member.actor));
        }
      }
      shared.crowd.addVisibleFrame(frame.time, members);
    }
  }

  // Re-negotiate or shrink only the anonymised upload, never a private recording.
  static byte[] adaptUpload(byte[] payload, int budget, boolean rich, boolean pvp, boolean pk) throws IOException {
    ReplayClip clip = decode(payload);
    check(validRelayPayload(clip) && budget > 0 && budget <= LIMIT, "invalid upload");
    check(pk || clip.pkVictim == null, "relay does not support PK replays");
    check(rich || clip.availableFrom == 0, "partial replay requires version 15");
    boolean compatible = (rich || !clip.rich) && (pvp || clip.crowd.empty());
    if (compatible && payload.length <= budget) return payload;
    return reduced(clip, budget, rich && clip.rich, pvp);
  }

  // An HTTP 413 retry can only remove detail from the already negotiated public track.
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
    byte[] bytes = compactShared(clip, budget, rich, pvp);
    check(bytes != null, "replay exceeds the relay budget");
    return bytes;
  }

  // The server only calls this on an already validated, anonymised v15 track.
  static byte[] legacyCopy(ReplayClip clip, int budget) throws IOException {
    check(clip.rich && validRelayPayload(clip), "not a shared track");
    clip = previousWindow(clip);
    if (clip.availableFrom != 0 || clip.kind != ReplayDetails.HCW) return null;
    return compactShared(clip, Math.min(budget, STANDARD_LIMIT), false, true);
  }

  // 1.1.3 validates a real death at exactly 7 s. Align its view by trimming the oldest
  // three seconds, never by faking a death or moving individual attacks. The old player
  // holds the last observation once the four seconds of post-roll have run out.
  static ReplayClip previousWindow(ReplayClip from) {
    if (!from.tenFour) return from;
    int cut = ReplayClip.BEFORE - ReplayClip.LEGACY_BEFORE;
    ReplayClip to = new ReplayClip();
    to.name = from.name;
    to.pkVictim = from.pkVictim;
    to.revision = from.revision;
    to.kind = from.kind;
    to.test = from.test;
    to.unconfirmed = from.unconfirmed;
    to.fromRelay = from.fromRelay;
    to.normalWorld = from.normalWorld;
    to.publicTrack = from.publicTrack;
    to.rich = from.rich;
    to.localMotion = from.localMotion;
    to.availableFrom = Math.max(0, from.availableFrom - cut);
    to.origin = from.origin;
    to.items = from.items;
    to.bank = from.bank;
    to.killer = from.killer;
    to.archiveTotalLevel = from.archiveTotalLevel;
    to.combatants.putAll(from.combatants);
    // Trimming before or after relay negotiation must retain the same outfits.
    // Number only appearances still used in the shorter view, recorder first.
    Map<Integer, Integer> looks = new HashMap<>();
    for (var map : from.sceneChanges)
      to.sceneChanges.add(new ReplayClip.Location(map.time-cut,map.plane,map.x,map.y,map.chunks));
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
      to.frames.add(new ReplayClip.Frame(Math.max(0,frame.time-cut),look,state));
    }
    for (int i=0; i<from.overheads.size(); i++) {
      var f = from.overheads.get(i);
      if (i+1 == from.overheads.size() || from.overheads.get(i+1).time > cut)
        to.overheads.add(new ReplayClip.Overheads(Math.max(0,f.time-cut), f.icons));
    }
    for (var f : from.arena.frames) to.arena.observe(Math.max(0,f.time-cut),f.snapshot);
    for (int i=0; i<from.crowd.frames.size(); i++) {
      var f = from.crowd.frames.get(i);
      if (i+1 < from.crowd.frames.size() && from.crowd.frames.get(i+1).time <= cut) continue;
      ReplayCrowd.Member[] members = f.members.clone();
      for (int j = 0; j < members.length; j++) {
        ReplayCrowd.Member member = members[j];
        if (member.model >= 0) continue;
        int look = shareLook(from, to, looks, ~member.model);
        members[j] = new ReplayCrowd.Member(member.key, ~look, member.actor);
      }
      to.crowd.frames.add(new ReplayCrowd.Frame(Math.max(0,f.time-cut), members));
    }
    for (var shot : from.crowd.shots)
      if (shot.time >= cut) to.crowd.shots.add(shot.at(shot.time-cut));
    return to;
  }

  // Input is the already filtered standard public track. Newer clients keep the full recording.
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

  // A sparse 50-player battle can fit in 20 KiB and still exceed an older decoder's actor limit.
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

  // Project only an already filtered public recording. Never promote private names or bystanders.
  // Keep the original keys so that attacks cannot be redirected to a different participant.
  static byte[] standardCopy(ReplayClip clip) throws IOException {
    check(clip.rich && validRelayPayload(clip), "not a public battle");
    ReplayDetails info = new ReplayDetails(clip);
    info.omitPrecision();
    for (int stride = 1; stride <= ReplayClip.MAX_FRAMES; stride *= 2) {
      ReplayClip copy = relayClip(clip, Map.of(), 0, stride);
      copy.rich = copy.localMotion = copy.publicTrack = true;
      copy.items = clip.items;
      copy.availableFrom = clip.availableFrom;
      if (stride == 1) copy.arena.frames.addAll(clip.arena.frames);
      Map<Integer, Integer> looks = sharedLookIndices(clip, copy);
      int cap = stride <= 4 ? ReplayCrowd.STANDARD_PER_TYPE : stride <= 8 ? 5 : stride <= 16 ? 1 : 0;
      Set<Integer> kept = new HashSet<>();
      for (var frame : copy.frames)
        if (frame.state.npc != null && frame.state.npc.crowdKey >= 0) kept.add(frame.state.npc.crowdKey);
      for (int i = 0; cap > 0 && i < clip.crowd.frames.size(); i++) {
        var frame = clip.crowd.frames.get(i);
        if (i % Math.min(stride,4) != 0 && i+1 < clip.crowd.frames.size() && frame.time != clip.eventTime()
            && frame.members.length != 0 && copy.sceneAt(frame.time) == copy.sceneAt(clip.crowd.frames.get(i-1).time)) continue;
        var main = copy.frames.get(copy.frameAt(frame.time)).state.npc;
        int npcs = main == null ? 0 : 1;
        List<ReplayCrowd.Member> visible = new ArrayList<>();
        for (var actor : frame.members) {
          if (actor.model < 0) {
            if (actor.key >= cap) continue;
            visible.add(new ReplayCrowd.Member(actor.key, ~shareLook(clip,copy,looks,~actor.model),actor.actor));
          } else {
            if (npcs >= cap || main != null && main.crowdKey == actor.key) continue;
            visible.add(actor);
            npcs++;
          }
          kept.add(actor.key);
        }
        copy.crowd.addVisibleFrame(frame.time,visible);
      }
      if (stride <= 16) for (var shot : clip.crowd.shots) {
        if (stride > 4 && copy.crowd.shots.size() >= ReplayCrowd.LEGACY_SHOTS) break;
        copy.crowd.shots.add(shot.target >= 0 && !kept.contains(shot.target)
            ? shot.tracking(ReplayCrowd.Shot.TILE) : shot);
      }
      mapPlayerHits(clip, copy, Map.of());
      info.targets(copy);
      if (copy.crowd.shots.size() > ReplayCrowd.LEGACY_SHOTS)
        copy.crowd.shots.subList(ReplayCrowd.LEGACY_SHOTS, copy.crowd.shots.size()).clear();
      byte[] base = fitRelay(copy, STANDARD_LIMIT - clip.sharedNames.bytes() - info.reserve());
      if (base != null) return info.wrap(clip.sharedNames.share(base,STANDARD_LIMIT),true,STANDARD_LIMIT);
    }
    throw new IOException("battle cannot fit the standard client");
  }

  private static byte[] compactShared(ReplayClip clip, int budget, boolean rich, boolean pvp) {
    for (int stride = 1; stride <= 1024; stride *= 2) {
      ReplayClip copy = relayClip(clip, Map.of(), 0, stride);
      copy.rich = copy.localMotion = copy.publicTrack = rich;
      copy.availableFrom = clip.availableFrom;
      if (pvp && (stride == 1 || rich && stride <= 8)) {
        Map<Integer, Integer> looks = sharedLookIndices(clip, copy);
        for (ReplayCrowd.Frame frame : clip.crowd.frames) {
          List<ReplayCrowd.Member> players = new ArrayList<>();
          for (ReplayCrowd.Member actor : frame.members) {
            if (actor.model < 0 && actor.key < ReplayCrowd.STANDARD_PER_TYPE
                && (stride == 1 || actor.key == 0)) players.add(new ReplayCrowd.Member(actor.key,
                ~shareLook(clip, copy, looks, ~actor.model), actor.actor));
          }
          copy.crowd.addVisibleFrame(frame.time, players);
        }
      }
      // A retry starts from the already filtered public data. Keep ordering for the target table.
      if (rich && stride < 1024) copy.crowd.shots.addAll(clip.crowd.shots);
      mapPlayerHits(clip, copy, Map.of());
      byte[] bytes = fitRelay(copy, budget);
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

  // The recorder's scene keys must not leak into public data or accidentally designate
  // a different fighter after filtering, key remapping or a smaller retry.
  private static void mapPlayerHits(ReplayClip from, ReplayClip to, Map<String,Integer> fighters) {
    Set<Integer> players = null;
    for (int i=0; i<to.frames.size(); i++) {
      var frame = to.frames.get(i);
      int key = frame.state.hitPlayer;
      if (key < 0) continue;
      if (players == null) players = playerKeys(to);
      String person = from.combatants.get(key);
      Integer slot = from.publicTrack ? Integer.valueOf(key) : person == null ? null : fighters.get(person);
      State copy = ReplayClip.snapshot(frame.state,frame.state.hp,frame.state.visible,false);
      copy.hitPlayer = slot != null && players.contains(slot) ? slot : -1;
      if (copy.hitPlayer < 0) copy.hit = null;
      to.frames.set(i,new ReplayClip.Frame(frame.time,frame.look,copy));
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
      for (ReplayCrowd.Member member : frame.members) {
        if (member.model >= 0) continue;
        String fighter = clip.combatants.get(member.key);
        if (fighter == null) continue;
        if (opponent.equals(fighter)) opponentObserved = true;
        if (fighters.size() < ReplayCrowd.PLAYER_LIMIT) fighters.putIfAbsent(fighter, fighters.size());
      }
    }
    return opponentObserved ? fighters : Map.of();
  }

  private static ReplayClip relayClip(ReplayClip clip, Map<String, Integer> fighters, int count, int stride) {
    ReplayClip shared = new ReplayClip();
    shared.tenFour = clip.tenFour;
    shared.name = clip.name;
    shared.pkVictim = clip.pkVictim;
    shared.revision = clip.revision;
    shared.origin = clip.origin;
    shared.bank = clip.pkVictim == null ? clip.bank : null;
    shared.sceneChanges.addAll(clip.sceneChanges);
    shared.overheads.addAll(clip.overheads);
    Map<Integer, Integer> lookIndices = new HashMap<>();
    for (int i = 0; i < clip.frames.size(); i++) {
      ReplayClip.Frame frame = clip.frames.get(i);
      if (i % stride == 0 || i == clip.frames.size() - 1 || importantFrame(clip, frame, clip.frames.get(i - 1))
          || stride <= 4 && animationChanged(frame.state, clip.frames.get(i - 1).state)) {
        int look = shareLook(clip, shared, lookIndices, frame.look);
        shared.frames.add(new ReplayClip.Frame(frame.time, look, frame.state));
      }
    }
    if (count > 0) shareFighters(clip, shared, lookIndices, fighters, count);
    return shared;
  }

  private static boolean importantFrame(ReplayClip clip, ReplayClip.Frame frame, ReplayClip.Frame previous) {
    return frame.time == clip.eventTime() || frame.look != previous.look || frame.state.hit != null
        || frame.state.shot != null || frame.state.hp != previous.state.hp || frame.state.visible != previous.state.visible
        || npcModel(frame.state) != npcModel(previous.state)
        || clip.sceneChanges.stream().anyMatch(location -> frame.time == location.time);
  }

  // Keep short attacks and movement transitions between samples during the first size reductions.
  private static boolean animationChanged(State current, State previous) {
    return current.actor.seq != previous.actor.seq || current.npc != null && previous.npc != null
        && current.npc.actor.seq != previous.npc.actor.seq;
  }

  private static int npcModel(State state) {
    return state.npc == null ? -1 : state.npc.id;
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

  private static void shareFighters(ReplayClip clip, ReplayClip shared, Map<Integer, Integer> looks,
      Map<String, Integer> fighters, int count) {
    for (ReplayCrowd.Frame frame : clip.crowd.frames) {
      List<ReplayCrowd.Member> members = new ArrayList<>();
      boolean[] included = new boolean[count];
      for (ReplayCrowd.Member member : frame.members) {
        Integer index = fighters.get(clip.combatants.get(member.key));
        if (member.model >= 0 || index == null || index >= count || included[index]) continue;
        int look = shareLook(clip, shared, looks, ~member.model);
        members.add(new ReplayCrowd.Member(index, ~look, member.actor));
        included[index] = true;
      }
      shared.crowd.addVisibleFrame(frame.time, members);
    }
    if (!shared.crowd.frames.isEmpty()) {
      for (ReplayCrowd.Shot shot : clip.crowd.shots) {
        if (shared.crowd.shots.size() >= ReplayCrowd.LEGACY_SHOTS) break;
        Integer index = shot.combatant == null ? null : fighters.get(RecentDeaths.playerKey(shot.combatant));
        if (index != null && index < count)
          shared.crowd.shots.add(new ReplayCrowd.Shot(shot.time, shot.effect, shot.delay, shot.duration,
              shot.fromX, shot.fromY, shot.toX, shot.toY));
      }
    }
  }

  static boolean validRelayPayload(ReplayClip clip) {
    if (!clip.names.empty()) return false;
    if (!eligibleForRelay(clip)) return false;
    if (clip.rich) {
      if (!clip.publicTrack) return false;
      // Older public tracks assigned NPCs from slot 10. Large tracks reserve 0..49 for players.
      int firstNpc = Integer.MAX_VALUE, lastPlayer = -1;
      for (ReplayClip.Frame frame : clip.frames) {
        NpcData primary = frame.state.npc;
        if (primary != null && primary.crowdKey >= 0) firstNpc = Math.min(firstNpc, primary.crowdKey);
      }
      for (ReplayCrowd.Frame frame : clip.crowd.frames) {
        NpcData primary = clip.frames.get(clip.frameAt(frame.time)).state.npc;
        int npcs = primary == null ? 0 : 1;
        for (ReplayCrowd.Member member : frame.members) {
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
    for (ReplayCrowd.Frame frame : clip.crowd.frames) {
      for (ReplayCrowd.Member member : frame.members) {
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
    ReplayDetails details = clip.rich ? new ReplayDetails(clip) : null;
    int budget = details == null ? LOCAL_LIMIT : LOCAL_LIMIT - details.reserve();
    byte[] events = encode(clip, budget, retained);
    byte[] local = retained.local(events);
    if (!clip.rich) return local;
    byte[] result = details.wrap(local.length <= budget ? local : events, false, LOCAL_LIMIT);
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
    Writer w = new Writer();
    byte[] name = clip.name.getBytes(StandardCharsets.UTF_8);
    w.uint(name.length);
    w.out.write(name);
    if (clip.rich) {
      w.uint(clip.availableFrom);
      w.flag(clip.publicTrack);
      w.flag(clip.pkVictim != null);
    }
    if (clip.pkVictim != null) {
      byte[] victim = clip.pkVictim.getBytes(StandardCharsets.UTF_8);
      w.uint(victim.length);
      w.out.write(victim);
    }
    w.flag(clip.test);
    w.uint(clip.revision);
    w.octet(clip.origin.plane);
    w.position(clip.origin);
    w.uint(clip.looks.size());
    for (CacheRequest.Look look : clip.looks) w.look(look);
    w.uint(clip.frames.size());
    for (ReplayClip.Frame frame : clip.frames) {
      w.uint(frame.time);
      w.octet(frame.look);
      w.state(frame.state, clip.localMotion, clip.rich, clip.tenFour);
    }
    if (version >= OVERHEADS) {
      w.uint(clip.overheads.size());
      for (ReplayClip.Overheads entry : clip.overheads) {
        w.uint(entry.time);
        w.icons(entry.icons.player);
        w.icons(entry.icons.npc);
        w.flag(entry.icons.player_bar);
      }
    }
    if (version >= LONG) w.flag(clip.bank != null);
    if (clip.bank != null) {
      w.uint(clip.bank.gp);
      w.flag(clip.bank.partial);
    }
    if (version >= SCENES) {
      w.flag(clip.normalWorld);
      w.uint(clip.sceneChanges.size());
      for (ReplayClip.Location map : clip.sceneChanges) {
        w.uint(map.time);
        w.sint(map.x);
        w.sint(map.y);
        w.octet(map.plane);
        w.chunks(map.chunks);
      }
    }
    if (version >= CROWD) w.crowd(clip, retained);
    if (version >= LOCAL_ARENA) w.arena(clip.arena, objects || clip.rich);
    int limit = version >= LOCAL_ARENA ? LOCAL_LIMIT : version >= CROWD ? CROWD_LIMIT : STANDARD_LIMIT;
    check(w.out.size() <= rawLimit(version), "too many event bytes");
    byte[] raw = w.out.toByteArray();
    byte[] wire = new byte[Math.min(budget, limit) + 1];
    wire[0] = (byte) (version | (clip.tenFour ? TEN_FOUR : 0));
    int count = compress(raw, wire, Deflater.DEFAULT_COMPRESSION);
    boolean triedBest = count < 0 && budget <= LIMIT;
    if (triedBest) count = compress(raw, wire, Deflater.BEST_COMPRESSION);
    check(count >= 0, "replay exceeds encoded size limit");
    byte[] events = java.util.Arrays.copyOf(wire, count);
    if (clip.items == null) return events;
    check(version == RICH && (clip.items.inventory != null || clip.items.equipment != null), "invalid item snapshot");
    // Keep the v15 event stream independently readable by older clients.
    Writer items = new Writer();
    items.stacks(clip.items.inventory, ReplayItems.CAPACITY);
    items.stacks(clip.items.equipment, ReplayItems.WORN.length);
    int size = items.out.size();
    int available = Math.min(budget, limit) - size - 3;
    if (!triedBest && count > available && available > 1) {
      int packed = compress(raw, wire, Deflater.BEST_COMPRESSION);
      if (packed > 0 && packed <= available) {
        count = packed;
        events = java.util.Arrays.copyOf(wire, count);
      }
    }
    if (count > available) {
      check(clip.publicTrack, "local replay with items exceeds encoded size limit");
      return events;
    }
    return ByteBuffer.allocate(count + size + 3).put((byte) WITH_ITEMS).putShort((short) size)
        .put(items.out.toByteArray()).put(events).array();
  }

  // Only for already validated or locally encoded messages.
  static byte[] withoutItems(byte[] wire) {
    if (wire[0] != WITH_ITEMS) return wire;
    int offset = 3 + Short.toUnsignedInt(ByteBuffer.wrap(wire).getShort(1));
    return java.util.Arrays.copyOfRange(wire, offset, wire.length);
  }

  private static int compress(byte[] raw, byte[] wire, int level) {
    Deflater deflater = new Deflater(level, true);
    try {
      deflater.setInput(raw);
      deflater.finish();
      int count = 1 + deflater.deflate(wire, 1, wire.length - 1);
      return deflater.finished() && count < wire.length ? count : -1;
    } finally {
      deflater.end();
    }
  }

  static ReplayClip decode(byte[] wire) throws IOException {
    check(wire.length > 1 && wire.length <= LOCAL_LIMIT, "invalid event length");
    if (wire[0] == ReplayDetails.PRIVATE || wire[0] == ReplayDetails.SHARED) return ReplayDetails.read(wire);
    if (wire[0] == ReplayNames.PRIVATE || wire[0] == ReplayNames.SHARED) return ReplayNames.read(wire);
    if (wire[0] == WITH_ITEMS) {
      check(wire.length >= 7, "missing item header");
      int size = Short.toUnsignedInt(ByteBuffer.wrap(wire).getShort(1));
      check(size >= 2 && size <= MAX_ITEM_BYTES && size + 4 < wire.length && (wire[3 + size] & ~TEN_FOUR) == RICH,
          "invalid item header");
      Reader items = new Reader(ByteBuffer.wrap(wire, 3, size));
      var inventory = items.stacks(ReplayItems.CAPACITY);
      var equipment = items.stacks(ReplayItems.WORN.length);
      check(!items.in.hasRemaining() && (inventory != null || equipment != null), "invalid item snapshot");
      ReplayClip clip = decode(withoutItems(wire));
      clip.items = new ReplayItems(inventory, equipment);
      return clip;
    }
    check(baseTrack(wire[0]), "invalid event version");
    boolean tenFour = (wire[0] & TEN_FOUR) != 0;
    int version = wire[0] & ~TEN_FOUR;
    check(version >= LOCAL_ARENA || wire.length <= CROWD_LIMIT, "invalid crowd event length");
    check(version >= CROWD || wire.length <= STANDARD_LIMIT, "invalid legacy event length");
    int rawLimit = rawLimit(version);
    byte[] raw = new byte[rawLimit + 1];
    int size;
    Inflater inflater = new Inflater(true);
    try {
      inflater.setInput(wire, 1, wire.length - 1);
      size = inflater.inflate(raw);
      check(inflater.finished() && inflater.getRemaining() == 0 && size <= rawLimit,
          "invalid compressed events");
    } catch (DataFormatException e) {
      throw new IOException("invalid compressed events", e);
    } finally {
      inflater.end();
    }
    Reader r = new Reader(ByteBuffer.wrap(raw, 0, size));
    ReplayClip clip = new ReplayClip();
    clip.tenFour = tenFour;
    clip.localMotion = version >= LOCAL_MOTION;
    clip.name = r.name();
    clip.rich = version == RICH;
    if (clip.rich) {
      clip.availableFrom = r.uint(clip.eventTime());
      clip.publicTrack = r.flag();
    }
    if (version == PK || (clip.rich && r.flag())) clip.pkVictim = r.name();
    clip.test = r.flag();
    clip.revision = r.uint(65535);
    clip.origin = r.location(0, r.octet());
    clip.duration = version < LONG ? 7000 : ReplayClip.LENGTH;
    int maxFrames = version < LONG ? 240 : ReplayClip.MAX_FRAMES;
    for (int i = r.uint(version >= CROWD ? ReplayClip.MAX_LOOKS : ReplayClip.LEGACY_MAX_LOOKS); i > 0; i--)
      clip.looks.add(r.look());
    for (int i = r.uint(maxFrames); i > 0; i--)
      clip.frames.add(new ReplayClip.Frame(r.uint(clip.duration), r.octet(), r.state(clip.localMotion, clip.rich, tenFour)));
    if (version >= OVERHEADS) {
      for (int i = r.uint(maxFrames); i > 0; i--) {
        int time = r.uint(clip.duration);
        OverheadData icons = new OverheadData();
        icons.player = r.icons(2);
        icons.npc = r.icons(8);
        icons.player_bar = r.flag();
        clip.overheads.add(new ReplayClip.Overheads(time, icons));
      }
    }
    if (version == BANK || (version >= LONG && r.flag())) {
      clip.bank = new LocalBankValue.Report(r.uint(), r.flag());
    }
    if (version >= SCENES) {
      clip.normalWorld = r.flag();
      for (int i = r.uint(ReplayClip.MAX_SCENE_CHANGES); i > 0; i--) {
        int time = r.uint(clip.duration);
        int x = r.sint16(), y = r.sint16();
        clip.sceneChanges.add(new ReplayClip.Location(time, r.octet(), x, y, r.chunks()));
      }
    }
    if (version >= CROWD) r.crowd(clip);
    if (version >= LOCAL_ARENA) r.arena(clip.arena, clip.duration, version >= LOCAL_OBJECTS);
    check(!r.in.hasRemaining(), "trailing event data");
    validate(clip);
    return clip;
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
    validateArena(clip);
    check(clip.name.getBytes(StandardCharsets.UTF_8).length <= 160, "invalid player name");
    check(clip.pkVictim == null || (eligibleForRelay(clip) && clip.bank == null
        && clip.pkVictim.matches("[A-Za-z0-9 _-]{1,12}") && !clip.pkVictim.isBlank()
        && !clip.pkVictim.replace('_', ' ').strip().equalsIgnoreCase(clip.name.replace('_', ' ').strip())),
        "invalid PK subject");
    check(clip.bank == null || clip.bank.gp >= 0, "invalid bank value");
    validateLocation(clip.origin);
    int marker = clip.eventTime();
    int maxFrames = clip.duration == ReplayClip.LENGTH ? ReplayClip.MAX_FRAMES : 240;
    check(!clip.looks.isEmpty() && clip.looks.size() <= (clip.crowd.empty() && !clip.rich ? ReplayClip.LEGACY_MAX_LOOKS : ReplayClip.MAX_LOOKS),
        "invalid outfit count");
    for (CacheRequest.Look look : clip.looks) {
      check(look.slots.length <= 32 && look.colors.length <= 32
          && look.dyes.length == look.slots.length && look.textures.length == look.slots.length,
          "invalid outfit dimensions");
      validateOverrides(look.dyes);
      validateOverrides(look.textures);
    }
    check(!clip.frames.isEmpty() && clip.frames.get(0).time == (clip.rich ? clip.availableFrom : 0) && clip.frames.size() <= maxFrames,
        "invalid event count or start time");
    int previous = 0;
    boolean marked = false;
    Set<Integer> players = null;
    for (ReplayClip.Frame frame : clip.frames) {
      check(frame.time >= previous && frame.time <= clip.duration
          && frame.look >= 0 && frame.look < clip.looks.size(), "invalid event time or outfit");
      previous = frame.time;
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
    check(clip.overheads.size() <= maxFrames, "too many overhead events");
    previous = -1;
    for (ReplayClip.Overheads event : clip.overheads) {
      check(event.time > previous && event.time <= clip.duration, "invalid overhead time");
      previous = event.time;
      validateIcons(event.icons.player, 2);
      validateIcons(event.icons.npc, 8);
    }
    check(clip.sceneChanges.size() <= ReplayClip.MAX_SCENE_CHANGES
        && (clip.duration == ReplayClip.LENGTH || (!clip.normalWorld && clip.sceneChanges.isEmpty())),
        "invalid scene changes");
    previous = marker;
    for (ReplayClip.Location location : clip.sceneChanges) {
      validateLocation(location);
      check(location.time > previous && location.time <= clip.duration
          && clip.frames.stream().anyMatch(frame -> frame.time == location.time && frame.state.visible),
          "invalid scene change time");
      previous = location.time;
    }
    validateCrowd(clip);
  }

  static void validateCrowd(ReplayClip clip) throws IOException {
    ReplayCrowd crowd = clip.crowd;
    check(crowd.empty() || clip.duration == ReplayClip.LENGTH, "invalid crowd duration");
    check(crowd.frames.size() <= ReplayCrowd.MAX_SNAPSHOTS && crowd.shots.size() <= ReplayCrowd.MAX_SHOTS,
        "too many crowd events");
    int last = -1;
    for (ReplayCrowd.Frame frame : crowd.frames) {
      check(frame.time > last && frame.time <= clip.duration, "invalid crowd time");
      last = frame.time;
      int npcs = 0, players = 0;
      Set<Integer> keys = new HashSet<>();
      for (ReplayCrowd.Member member : frame.members) {
        check(member.key >= 0 && member.key <= 65535 && keys.add(member.key), "invalid crowd identity");
        if (member.model >= 0) {
          check(member.model <= 65535 && ++npcs <= ReplayCrowd.NPC_LIMIT, "invalid crowd NPC");
        } else {
          check(~member.model < clip.looks.size() && ++players <= ReplayCrowd.PLAYER_LIMIT, "invalid crowd outfit");
        }
        validateActor(member.actor);
      }
    }
    last = -1;
    for (ReplayCrowd.Shot shot : crowd.shots) {
      check(shot.time >= 0 && shot.time >= last && shot.time <= clip.duration
          && shot.effect >= 0 && shot.effect <= 65535 && Math.abs(shot.delay) <= 5000
          && shot.duration > 0 && shot.duration <= 5000
          && mapPoint(shot.fromX, shot.fromY) && mapPoint(shot.toX, shot.toY), "invalid crowd projectile");
      last = shot.time;
    }
  }

  private static boolean mapPoint(int x, int y) { return x >= 0 && x < 16384 && y >= 0 && y < 16384; }

  private static void validateLocation(ReplayClip.Location location) throws IOException {
    check(location.x >= 0 && location.x < 16384 && location.y >= 0 && location.y < 16384
        && location.plane >= 0 && location.plane <= 3
        && (location.chunks == null || location.chunks.length == 25), "invalid replay location");
  }

  private static void validateActor(ActorData actor) throws IOException {
    check(actor.x >= 0 && actor.x < 16384 && actor.y >= 0 && actor.y < 16384
        && actor.yaw >= 0 && actor.yaw < 2048, "actor outside map");
    MotionData motion = actor.motion;
    check(motion == null || (motion.x >= 0 && motion.x < 128 && motion.y >= 0 && motion.y < 128
        && motion.movement >= -1 && motion.movement <= 65535 && motion.frame >= 0 && motion.frame <= 65535),
        "invalid local motion sample");
  }

  private static void validateArena(ReplayClip clip) throws IOException {
    List<ReplayArena.Frame> frames = clip.arena.frames;
    check(frames.isEmpty() || (clip.localMotion && frames.size() <= ReplayClip.MAX_FRAMES), "invalid arena size");
    int last = -1;
    for (ReplayArena.Frame frame : frames) {
      check(frame.time > last && frame.time <= clip.duration, "invalid arena time");
      last = frame.time;
      ReplayArena.Snapshot state = frame.snapshot;
      check(state.floor.size() <= ReplayArena.MAX_FLOORS && state.tornadoes.size() <= ReplayArena.MAX_TORNADOES
          && state.impacts.size() <= ReplayArena.MAX_IMPACTS && state.props.size() <= ReplayArena.MAX_PROPS,
          "too many visible hazards or scene objects");
      for (ReplayArena.Floor floor : state.floor) {
        check(ReplayArena.dangerFloor(floor.id) && floor.x >= 0 && floor.x < 16384 && floor.y >= 0 && floor.y < 16384
            && floor.type >= 0 && floor.type <= 31 && floor.yaw >= 0 && floor.yaw <= 2047, "invalid arena tile");
      }
      for (ReplayArena.Tornado tornado : state.tornadoes) {
        check(ReplayArena.tornado(tornado.id) && tornado.index >= 0 && tornado.index <= 65535
            && validLocalPoint(tornado.x, tornado.y) && tornado.yaw >= 0 && tornado.yaw < 2048
            && tornado.sequence >= -1 && tornado.sequence <= 65535 && tornado.frame >= 0 && tornado.frame <= 65535,
            "invalid tornado");
      }
      for (ReplayArena.Impact impact : state.impacts) {
        check(validLocalPoint(impact.x, impact.y) && impact.id >= 0 && impact.id <= 65535
            && impact.frame >= 0 && impact.frame <= 65535 && impact.height >= -4096 && impact.height <= 4096,
            "invalid impact");
      }
      for (ReplayArena.Prop prop : state.props) {
        ReplayArena.PropKey key = prop.key;
        check(key.x >= 0 && key.x < 16384 && key.y >= 0 && key.y < 16384 && key.id >= 0
            && key.id <= MAX_OBJECT_ID && key.type >= 0 && key.type <= 31, "invalid scene object key");
        check(prop.model >= -1 && prop.model <= MAX_OBJECT_ID && validLocalPoint(prop.x, prop.y)
            && prop.height >= -16384 && prop.height < 16384 && prop.yaw >= 0 && prop.yaw < 2048
            && prop.sequence >= -1 && prop.sequence <= 65535 && prop.frame >= 0 && prop.frame <= 65535,
            "invalid scene object");
      }
    }
  }

  private static boolean validLocalPoint(int x, int y) {
    return x >= 0 && x < (16384 << 7) && y >= 0 && y < (16384 << 7);
  }

  private static void validateIcons(int[][] icons, int max) throws IOException {
    check(icons.length <= max, "too many overhead icons");
    for (int[] icon : icons)
      check(icon[0] >= 0 && icon[0] <= 65535 && icon[1] >= 0 && icon[1] <= 255,
          "invalid overhead icon");
  }

  private static void validateOverrides(short[][] overrides) throws IOException {
    for (short[] override : overrides)
      check(override == null || override.length <= 256, "invalid outfit override");
  }

  private static void check(boolean valid, String explanation) throws IOException {
    if (!valid) throw new IOException(explanation);
  }

  private static final class Writer {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    void octet(int n) { out.write(n); }
    void stacks(ReplayItems.Stack[] stacks, int size) throws IOException {
      flag(stacks != null);
      if (stacks == null) return;
      check(stacks.length == size, "invalid container length");
      for (var item : stacks) {
        if (item == null) uint(0);
        else {
          check(item.id >= 0 && item.id <= ReplayItems.MAX_ID && item.quantity > 0, "invalid item stack");
          uint(item.id + 1);
          uint(item.quantity);
        }
      }
    }
    void flag(boolean value) { octet(value ? 1 : 0); }
    void sint(int n) { uint(((long) n << 1) ^ (n >> 31)); }

    void uint(long n) {
      while (n >= 128) {
        octet((int) n | 128);
        n >>>= 7;
      }
      octet((int) n);
    }

    void chunks(int[] chunks) {
      flag(chunks != null);
      if (chunks == null) return;
      uint(chunks.length);
      for (int chunk : chunks) sint(chunk);
    }

    void position(ReplayClip.Location location) {
      sint(location.x);
      sint(location.y);
      chunks(location.chunks);
    }

    void look(CacheRequest.Look look) {
      octet(look.gender);
      sint(look.morph);
      uint(look.slots.length);
      for (int item : look.slots) uint(item);
      uint(look.colors.length);
      for (int color : look.colors) octet(color);
      overrides(look.dyes);
      overrides(look.textures);
    }

    void overrides(short[][] colors) {
      uint(colors.length);
      for (short[] entry : colors) {
        flag(entry != null);
        if (entry == null) continue;
        uint(entry.length);
        for (short value : entry) sint(value);
      }
    }

    void actor(ActorData actor) {
      sint(actor.x);
      sint(actor.y);
      uint(actor.yaw);
      sint(actor.seq);
      uint(actor.frame);
    }

    void crowd(ReplayClip clip, ReplayNames retained) {
      ReplayCrowd crowd = clip.crowd;
      boolean rich = clip.rich;
      Map<Integer, Integer> keys = new HashMap<>();
      Map<Integer, ReplayCrowd.Member> previous = new HashMap<>();
      uint(crowd.frames.size());
      int time = 0;
      for (ReplayCrowd.Frame frame : crowd.frames) {
        uint(frame.time - time);
        time = frame.time;
        uint(frame.members.length);
        Map<Integer, ReplayCrowd.Member> current = new HashMap<>();
        for (ReplayCrowd.Member member : frame.members) {
          int key = rich ? member.key : keys.computeIfAbsent(member.key, ignored -> keys.size());
          if (retained != null && member.model < 0 && !previous.containsKey(key))
            retained.remember(key, clip.names.get(member.key));
          ReplayCrowd.Member last = previous.get(key);
          actorDelta(key, member, last);
          current.put(key, member);
        }
        previous = current;
      }
      uint(crowd.shots.size());
      time = 0;
      for (ReplayCrowd.Shot shot : crowd.shots) {
        uint(shot.time - time);
        time = shot.time;
        uint(shot.effect);
        sint(shot.delay);
        uint(shot.duration);
        uint(shot.fromX);
        uint(shot.fromY);
        uint(shot.toX);
        uint(shot.toY);
      }
    }

    private void actorDelta(int key, ReplayCrowd.Member member, ReplayCrowd.Member previous) {
      ActorData actor = member.actor;
      if (previous == null) {
        uint(key << 5 | ALL_FIELDS);
        sint(member.model);
        actor(actor);
        return;
      }
      ActorData old = previous.actor;
      int fields = 0;
      if (member.model != previous.model) fields |= MODEL;
      if (actor.x != old.x || actor.y != old.y) fields |= POSITION;
      if (actor.yaw != old.yaw) fields |= YAW;
      if (actor.seq != old.seq) fields |= SEQUENCE;
      if (actor.frame != old.frame) fields |= FRAME;
      uint(key << 5 | fields);
      if ((fields & MODEL) != 0) sint(member.model);
      if ((fields & POSITION) != 0) {
        sint(actor.x - old.x);
        sint(actor.y - old.y);
      }
      if ((fields & YAW) != 0) sint(((actor.yaw - old.yaw + 1024) & 2047) - 1024);
      if ((fields & SEQUENCE) != 0) sint(actor.seq);
      if ((fields & FRAME) != 0) uint(actor.frame);
    }

    void state(State state, boolean localMotion, boolean rich, boolean tenFour) {
      actor(state.actor);
      flag(state.npc != null);
      if (state.npc != null) {
        uint(state.npc.id);
        actor(state.npc.actor);
        sint(state.npc.hp);
        sint(state.npc.scale);
      }
      if (!rich) for (int angle : state.camera) uint(angle);
      uint(state.hp);
      uint(state.max_hp);
      flag(state.hit != null);
      if (state.hit != null) {
        sint(state.hit[0]);
        sint(state.hit[1]);
        if (tenFour) uint(state.hitPlayer + 1);
      }
      flag(state.shot != null);
      if (state.shot != null) {
        sint(state.shot.id);
        flag(state.shot.outgoing);
        sint(state.shot.dx);
        sint(state.shot.dy);
        sint(state.shot.delay);
        uint(state.shot.duration);
      }
      flag(state.visible);
      if (localMotion) {
        motion(state.actor.motion);
        if (state.npc != null) {
          motion(state.npc.actor.motion);
          uint(state.npc.index + 1);
          uint(state.npc.crowdKey + 1);
        }
      }
    }

    void motion(MotionData motion) {
      flag(motion != null);
      if (motion == null) return;
      octet(motion.x);
      octet(motion.y);
      uint(motion.movement + 1);
      if (motion.movement >= 0) uint(motion.frame);
      flag(motion.action);
    }

    void arena(ReplayArena arena, boolean objects) {
      uint(arena.frames.size());
      List<ReplayArena.Floor> previous = List.of();
      List<ReplayArena.Prop> previousProps = List.of();
      for (ReplayArena.Frame frame : arena.frames) {
        uint(frame.time);
        ReplayArena.Snapshot state = frame.snapshot;
        boolean floorChanged = !state.floor.equals(previous);
        flag(floorChanged);
        if (floorChanged) {
          uint(state.floor.size());
          for (ReplayArena.Floor floor : state.floor) {
            uint(floor.x);
            uint(floor.y);
            uint(floor.id);
            octet(floor.type);
            uint(floor.yaw);
          }
          previous = state.floor;
        }
        uint(state.tornadoes.size());
        for (ReplayArena.Tornado tornado : state.tornadoes) {
          uint(tornado.index);
          uint(tornado.id);
          uint(tornado.x);
          uint(tornado.y);
          uint(tornado.yaw);
          uint(tornado.sequence + 1);
          uint(tornado.frame);
        }
        uint(state.impacts.size());
        for (ReplayArena.Impact impact : state.impacts) {
          uint(impact.id);
          uint(impact.x);
          uint(impact.y);
          sint(impact.height);
          uint(impact.frame);
        }
        if (objects) {
          boolean changed = !state.props.equals(previousProps);
          flag(changed);
          if (changed) {
            uint(state.props.size());
            for (ReplayArena.Prop prop : state.props) {
              int index = previousProps.indexOf(prop);
              uint(index + 1);
              if (index < 0) prop(prop);
            }
            previousProps = state.props;
          }
        }
      }
    }

    void prop(ReplayArena.Prop prop) {
      uint(prop.key.x);
      uint(prop.key.y);
      uint(prop.key.id);
      octet(prop.key.type);
      uint(prop.model + 1);
      if (prop.model < 0) return;
      uint(prop.x);
      uint(prop.y);
      sint(prop.height);
      uint(prop.yaw);
      uint(prop.sequence + 1);
      uint(prop.frame);
    }

    void icons(int[][] icons) {
      uint(icons.length);
      for (int[] icon : icons) {
        uint(icon[0]);
        uint(icon[1]);
      }
    }
  }

  private static final class Reader {
    final ByteBuffer in;

    Reader(ByteBuffer in) { this.in = in; }

    ReplayItems.Stack[] stacks(int size) throws IOException {
      if (!flag()) return null;
      var stacks = new ReplayItems.Stack[size];
      for (int i = 0; i < size; i++) {
        int id = uint(ReplayItems.MAX_ID + 1) - 1;
        if (id < 0) continue;
        int quantity = uint(Integer.MAX_VALUE);
        check(quantity > 0, "empty item stack");
        stacks[i] = new ReplayItems.Stack(id, quantity);
      }
      return stacks;
    }

    int octet() throws IOException {
      check(in.hasRemaining(), "incomplete event data");
      return in.get() & 255;
    }

    boolean flag() throws IOException {
      int n = octet();
      check(n <= 1, "invalid event flag");
      return n != 0;
    }

    long uint() throws IOException {
      long result = 0;
      for (int shift = 0; shift <= 56; shift += 7) {
        int n = octet();
        result |= (long) (n & 127) << shift;
        if (n < 128) return result;
      }
      throw new IOException("event integer overflow");
    }

    int uint(int max) throws IOException {
      long value = uint();
      check(value <= max, "event field outside range");
      return (int) value;
    }

    int sint(long max) throws IOException {
      long n = uint();
      check(n <= max, "event field outside range");
      return (int) ((n >>> 1) ^ -(n & 1));
    }

    int sint16() throws IOException { return sint(65535); }

    String name() throws IOException {
      int size = uint(160);
      check(in.remaining() >= size, "truncated player name");
      byte[] bytes = new byte[size];
      in.get(bytes);
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    int[] chunks() throws IOException {
      if (!flag()) return null;
      check(uint(25) == 25, "invalid instance chunk count");
      int[] result = new int[25];
      for (int i = 0; i < result.length; i++) result[i] = sint(0xffffffffL);
      return result;
    }

    ReplayClip.Location location(int time, int plane) throws IOException {
      return new ReplayClip.Location(time, plane, sint16(), sint16(), chunks());
    }

    CacheRequest.Look look() throws IOException {
      CacheRequest.Look l = new CacheRequest.Look();
      l.gender = octet();
      l.morph = sint(0xffffffffL);
      l.slots = new int[uint(32)];
      for (int i = 0; i < l.slots.length; i++) l.slots[i] = uint(65535);
      l.colors = new int[uint(32)];
      for (int i = 0; i < l.colors.length; i++) l.colors[i] = octet();
      l.dyes = overrides();
      l.textures = overrides();
      return l;
    }

    short[][] overrides() throws IOException {
      short[][] entries = new short[uint(32)][];
      for (int i = 0; i < entries.length; i++) {
        if (!flag()) continue;
        entries[i] = new short[uint(256)];
        for (int j = 0; j < entries[i].length; j++) entries[i][j] = (short) sint16();
      }
      return entries;
    }

    ActorData actor() throws IOException {
      ActorData actor = new ActorData();
      actor.x = sint16();
      actor.y = sint16();
      actor.yaw = uint(2047);
      actor.seq = sint16();
      actor.frame = uint(65535);
      return actor;
    }

    void crowd(ReplayClip clip) throws IOException {
      Map<Integer, ReplayCrowd.Member> previous = new HashMap<>();
      int time = 0;
      for (int count = uint(ReplayCrowd.MAX_SNAPSHOTS); count > 0; count--) {
        time += uint(clip.duration);
        ReplayCrowd.Member[] members = new ReplayCrowd.Member[uint(ReplayCrowd.ACTOR_LIMIT)];
        Map<Integer, ReplayCrowd.Member> current = new HashMap<>();
        for (int index = 0; index < members.length; index++) {
          int field = uint(2097151), key = field >>> 5;
          ReplayCrowd.Member member = actorDelta(key, field & ALL_FIELDS, previous.get(key));
          check(current.putIfAbsent(key, member) == null, "duplicate crowd identity");
          members[index] = member;
        }
        clip.crowd.frames.add(new ReplayCrowd.Frame(time, members));
        previous = current;
      }
      time = 0;
      for (int count = uint(clip.rich && !clip.publicTrack ? ReplayCrowd.MAX_SHOTS : ReplayCrowd.LEGACY_SHOTS); count > 0; count--) {
        time += uint(clip.duration);
        clip.crowd.shots.add(new ReplayCrowd.Shot(time, uint(65535), sint16(), uint(5000),
            uint(16383), uint(16383), uint(16383), uint(16383)));
      }
    }

    private ReplayCrowd.Member actorDelta(int key, int fields, ReplayCrowd.Member previous) throws IOException {
      if (previous == null) {
        check(fields == ALL_FIELDS, "invalid first crowd pose");
        return new ReplayCrowd.Member(key, sint(131071), actor());
      }
      if (fields == 0) return previous;
      int model = (fields & MODEL) != 0 ? sint(131071) : previous.model;
      ActorData old = previous.actor, actor = new ActorData();
      actor.x = old.x + ((fields & POSITION) != 0 ? sint16() : 0);
      actor.y = old.y + ((fields & POSITION) != 0 ? sint16() : 0);
      actor.yaw = (old.yaw + ((fields & YAW) != 0 ? sint16() : 0)) & 2047;
      actor.seq = (fields & SEQUENCE) != 0 ? sint16() : old.seq;
      actor.frame = (fields & FRAME) != 0 ? uint(65535) : old.frame;
      return new ReplayCrowd.Member(key, model, actor);
    }

    State state(boolean localMotion, boolean rich, boolean tenFour) throws IOException {
      State state = new State();
      state.actor = actor();
      if (flag()) {
        state.npc = new NpcData();
        state.npc.id = uint(65535);
        state.npc.actor = actor();
        state.npc.hp = sint16();
        state.npc.scale = sint16();
      }
      state.camera = rich ? ReplayClip.standardCamera() : new int[] {uint(2047), uint(2047), uint(8192)};
      state.hp = uint(65535);
      state.max_hp = uint(65535);
      if (flag()) {
        state.hit = new int[] {sint16(), sint16()};
        if (tenFour) state.hitPlayer = uint(65536) - 1;
      }
      if (flag()) {
        state.shot = new ShotData();
        state.shot.id = sint16();
        state.shot.outgoing = flag();
        state.shot.dx = sint16();
        state.shot.dy = sint16();
        state.shot.delay = sint16();
        state.shot.duration = uint(5000);
      }
      state.visible = flag();
      if (localMotion) {
        state.actor.motion = motion();
        if (state.npc != null) {
          state.npc.actor.motion = motion();
          state.npc.index = uint(65536) - 1;
          state.npc.crowdKey = uint(65536) - 1;
        }
      }
      return state;
    }

    MotionData motion() throws IOException {
      if (!flag()) return null;
      int x = octet(), y = octet(), movement = uint(65536) - 1;
      int frame = movement >= 0 ? uint(65535) : 0;
      return new MotionData(x, y, movement, frame, flag());
    }

    void arena(ReplayArena arena, int duration, boolean objects) throws IOException {
      List<ReplayArena.Floor> floor = List.of();
      List<ReplayArena.Prop> props = List.of();
      for (int count = uint(ReplayClip.MAX_FRAMES); count > 0; count--) {
        int time = uint(duration);
        if (flag()) {
          List<ReplayArena.Floor> next = new ArrayList<>();
          for (int n = uint(ReplayArena.MAX_FLOORS); n > 0; n--) {
            next.add(new ReplayArena.Floor(uint(16383), uint(16383), uint(65535), octet(), uint(2047)));
          }
          floor = List.copyOf(next);
        }
        List<ReplayArena.Tornado> tornadoes = new ArrayList<>();
        for (int n = uint(ReplayArena.MAX_TORNADOES); n > 0; n--) {
          tornadoes.add(new ReplayArena.Tornado(uint(65535), uint(65535), uint((16384 << 7) - 1),
              uint((16384 << 7) - 1), uint(2047), uint(65536) - 1, uint(65535)));
        }
        List<ReplayArena.Impact> impacts = new ArrayList<>();
        for (int n = uint(ReplayArena.MAX_IMPACTS); n > 0; n--) {
          impacts.add(new ReplayArena.Impact(uint(65535), uint((16384 << 7) - 1), uint((16384 << 7) - 1),
              sint16(), uint(65535)));
        }
        if (objects && flag()) {
          List<ReplayArena.Prop> next = new ArrayList<>();
          for (int n = uint(ReplayArena.MAX_PROPS); n > 0; n--) {
            int reuse = uint(props.size());
            next.add(reuse == 0 ? prop() : props.get(reuse - 1));
          }
          props = List.copyOf(next);
        }
        arena.frames.add(new ReplayArena.Frame(time, new ReplayArena.Snapshot(floor, List.copyOf(tornadoes),
            List.copyOf(impacts), props)));
      }
    }

    ReplayArena.Prop prop() throws IOException {
      ReplayArena.PropKey key = new ReplayArena.PropKey(uint(16383), uint(16383), uint(MAX_OBJECT_ID), octet());
      int model = uint(MAX_OBJECT_ID + 1) - 1;
      if (model < 0) return ReplayArena.Prop.absent(key);
      return new ReplayArena.Prop(key, model, uint((16384 << 7) - 1), uint((16384 << 7) - 1),
          sint16(), uint(2047), uint(65536) - 1, uint(65535));
    }

    int[][] icons(int max) throws IOException {
      int[][] icons = new int[uint(max)][2];
      for (int[] icon : icons) {
        icon[0] = uint(65535);
        icon[1] = uint(255);
      }
      return icons;
    }
  }
}
