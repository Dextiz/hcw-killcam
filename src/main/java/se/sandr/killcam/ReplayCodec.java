package se.sandr.killcam;

import static java.lang.Math.*;
import static se.sandr.killcam.ReplayClip.*;
import static se.sandr.killcam.ReplayCrowd.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import se.sandr.killcam.KillCamRuntime.*;
import static se.sandr.killcam.ReplayArena.*;
import se.sandr.killcam.ReplayClip.Frame;
import lombok.RequiredArgsConstructor;
import static se.sandr.killcam.ReplayItems.*;

final class ReplayCodec {
  static final int LEGACY_RELAY_LIMIT = 8 * 1024, STANDARD_LIMIT = 20 * 1024, LIMIT = 80_000;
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
  private static final int MAX_ITEM_BYTES = 2 + (CAPACITY + WORN.length) * 8, MAX_OBJECT_ID = (1 << 24) - 1;
  private static final int MODEL = 1, POSITION = 2, YAW = 4, SEQUENCE = 8, FRAME = 16;
  private static final int ALL_FIELDS = MODEL | POSITION | YAW | SEQUENCE | FRAME;

  static boolean eligibleForRelay(ReplayClip clip) {
    return !clip.test && !clip.unconfirmed && (clip.kind == ReplayDetails.HCW ? !clip.normalWorld :
        ReplayDetails.known(clip.kind) && clip.rich && clip.normalWorld && clip.pkVictim == null) && (!clip.localMotion || clip.rich) && clip.duration == LENGTH
        && clip.revision > 0;
  }

  static byte[] encodeForRelay(ReplayClip clip, boolean includePvp, int payloadLimit) throws IOException {
    check(clip.kind == ReplayDetails.HCW && eligibleForRelay(clip), "only confirmed HCW deaths can be shared");
    check(payloadLimit > 0 && payloadLimit <= LIMIT, "invalid relay budget");
    check(clip.availableFrom == 0, "partial replay requires version 15");
    Map<String, Integer> fighters = includePvp ? pvpFighters(clip) : Map.of();
    return clip.project(false, fighters, null).fit(min(payloadLimit, STANDARD_LIMIT));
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
    return clip.project(true, fighters, details).fit(budget);
  }

  static byte[] fullPublic(ReplayClip clip, Map<String, Integer> fighters, ReplayNames names) throws IOException {
    check(clip.isOwnRecording(), "expected own recording");
    var info = new ReplayDetails(clip, names);
    var events = clip.project(true, fighters, info).fit(LOCAL_LIMIT - names.bytes());
    return info.encode(events, names, LOCAL_LIMIT, true);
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
    return view.project(true, fighters, details).fit(budget);
  }

  static void trimLegacyShots(ReplayClip clip) {
    var shots = clip.crowd.shots;
    if (shots.size() > LEGACY_SHOTS) shots.subList(LEGACY_SHOTS, shots.size()).clear();
  }

  static byte[] adaptUpload(byte[] payload, int budget, boolean rich, boolean pvp, boolean pk) throws IOException {
    ReplayClip clip = decode(payload);
    check(validRelayPayload(clip) && budget > 0 && budget <= LIMIT, "invalid upload");
    check(pk || clip.pkVictim == null, "relay does not support PK replays");
    check(rich || clip.availableFrom == 0, "partial replay requires version 15");
    boolean compatible = (rich || !clip.rich) && (pvp || clip.crowd.empty());
    if (compatible && payload.length <= budget) return payload;
    return clip.project(rich && clip.rich, pvp, null).fit(budget);
  }

  static byte[] reduceUpload(byte[] payload, int budget) throws IOException {
    ReplayClip clip = decode(payload);
    check(validRelayPayload(clip) && budget > 0 && budget < payload.length, "invalid reduced upload");
    if (clip.items != null) {
      byte[] events = withoutItems(payload);
      if (events.length <= budget) return events;
    }
    return clip.project(clip.rich, !clip.crowd.empty(), null).fit(budget);
  }

  static ReplayClip previousWindow(ReplayClip clip) {
    return clip.tenFour ? new ReplayClip(clip).legacyWindow(clip) : clip;
  }

  static byte[] previousTrack(byte[] narrow) throws IOException {
    var named = ReplayDetails.inner(narrow);
    var inner = ReplayNames.withoutNames(named);
    if ((withoutItems(inner)[0] & TEN_FOUR) == 0) return named;
    ReplayClip from = decode(inner);
    check(validRelayPayload(from), "not a public track");
    ReplayClip view = previousWindow(from);
    try {
      return encode(view, STANDARD_LIMIT);
    } catch (IOException overBudget) {
      return view.project(view.rich, true, null).fit(STANDARD_LIMIT);
    }
  }

  static boolean needsBattle(ReplayClip clip, int bytes) {
    return bytes > STANDARD_LIMIT || !rosterFits(clip, true);
  }

  static byte[] standardCopy(ReplayClip clip, int limit) throws IOException {
    check(limit > 0 && limit <= STANDARD_LIMIT, "invalid standard budget");
    check(clip.rich && validRelayPayload(clip), "not a public battle");
    var info = new ReplayDetails(clip);
    info.omitPrecision();
    return clip.project(true, true, info).fit(limit);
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
        if (fighters.size() < PLAYER_LIMIT) fighters.putIfAbsent(fighter, fighters.size());
      }
    }
    return opponentObserved ? fighters : Map.of();
  }

  static boolean validRelayPayload(ReplayClip clip) {
    if (!clip.names.empty() || !eligibleForRelay(clip) || clip.rich && !clip.publicTrack) return false;
    return rosterFits(clip, false);
  }

  // Local battle selection considers occupancy. A shared track additionally
  // requires disjoint player and NPC keys, even when actors change over time.
  private static boolean rosterFits(ReplayClip clip, boolean standard) {
    int firstNpc = Integer.MAX_VALUE, lastPlayer = -1;
    int limit = standard ? STANDARD_PER_TYPE : NPC_LIMIT;
    if (!standard && clip.rich) for (var frame : clip.frames) {
      var primary = frame.state.npc;
      if (primary != null && primary.crowdKey >= 0) firstNpc = min(firstNpc, primary.crowdKey);
    }
    for (var frame : clip.crowd.frames) {
      var primary = standard || clip.rich ? clip.stateAt(frame.time).npc : null;
      int npcs = primary == null ? 0 : 1;
      for (var member : frame.members) {
        if (member.model < 0) lastPlayer = max(lastPlayer, member.key);
        else {
          if (++npcs > limit || !standard && (!clip.rich || primary != null && primary.crowdKey == member.key)) return false;
          firstNpc = min(firstNpc, member.key);
        }
      }
    }
    if (standard) return lastPlayer < STANDARD_PER_TYPE;
    if (!clip.rich) return clip.crowd.empty() || lastPlayer >= 0 && lastPlayer < STANDARD_PER_TYPE;
    return lastPlayer < PLAYER_LIMIT && firstNpc >= (lastPlayer < STANDARD_PER_TYPE ? STANDARD_PER_TYPE : PLAYER_LIMIT);
  }

  static byte[] encode(ReplayClip clip) throws IOException { return encode(clip, LOCAL_LIMIT); }

  static byte[] encodePrivate(ReplayClip clip) throws IOException {
    if (clip.publicTrack || clip.fromRelay) return encode(clip);
    var retained = new ReplayNames();
    ReplayDetails details = clip.rich ? new ReplayDetails(clip, clip.sharedNames) : null;
    int budget = details == null ? LOCAL_LIMIT : LOCAL_LIMIT - details.reserve();
    byte[] events = new Wire().encode(clip, budget, retained, false);
    var local = retained.local(events);
    if (!clip.rich) return local;
    byte[] result = details.encode(local.length <= budget ? local : events, null, LOCAL_LIMIT, true);
    if (clip.unconfirmed && clip.kind != ReplayDetails.HCW) result[1] |= (byte)128;
    return result;
  }

  private static byte[] encode(ReplayClip clip, int budget) throws IOException {
    return new Wire().encode(clip, budget, null, false);
  }

  private static int version(ReplayClip clip) {
    if (clip.rich) return RICH;
    if (!clip.arena.frames.isEmpty()) return clip.arena.frames.stream()
        .anyMatch(frame -> !frame.snapshot.props.isEmpty()) ? LOCAL_OBJECTS : LOCAL_ARENA;
    if (clip.localMotion) return LOCAL_MOTION;
    if (clip.pkVictim != null) return PK;
    if (!clip.crowd.empty()) return CROWD;
    if (clip.duration == LENGTH) return clip.normalWorld || !clip.sceneChanges.isEmpty() ? SCENES : LONG;
    return clip.bank != null ? BANK : clip.overheads.isEmpty() ? BASE : OVERHEADS;
  }

  static byte[] withoutItems(byte[] wire) {
    if (wire[0] != WITH_ITEMS) return wire;
    int offset = 3 + Short.toUnsignedInt(ByteBuffer.wrap(wire).getShort(1));
    return Arrays.copyOfRange(wire, offset, wire.length);
  }

  // Bind a saved sidecar to the exact replay bytes, excluding its own header.
  static int checksum(byte[] replay, byte[] sidecar, int header) {
    var crc = new CRC32();
    crc.update(replay);
    crc.update(sidecar, header, sidecar.length - header);
    return (int) crc.getValue();
  }

  // Raw DEFLATE is used by terrain and piles. Motion uses the zlib wrapper.
  // One output allocation and one compressor for all attempts at a given block.
  static final class Block extends Deflater implements AutoCloseable {
    final byte[] bytes;

    Block(boolean raw, int capacity) { this(BEST_SPEED, raw, new byte[capacity]); }

    Block(int level, boolean raw, byte[] output) {
      super(level, raw);
      bytes = output;
    }

    int encode(ByteBuffer input, int prefix) {
      reset();
      setInput(input.array(), 0, input.position());
      finish();
      int n = prefix + deflate(bytes, prefix, bytes.length - prefix);
      return finished() ? n : -1;
    }

    @Override public void close() { end(); }
  }

  static ReplayClip decode(byte[] wire) throws IOException {
    check(wire.length > 1 && wire.length <= LOCAL_LIMIT, "invalid event length");
    return ReplayDetails.envelope(wire) ? ReplayDetails.read(wire) : ReplayNames.read(wire);
  }

  // Optional blocks occur once in a fixed order. They all read from the same bounded packet.
  static ReplayClip readEvents(ByteBuffer input, ReplayPrecision columns) throws IOException {
    var clip = new ReplayClip();
    int tag = input.get();
    if (tag == WITH_ITEMS) {
      check(input.remaining() >= 6, "missing item header");
      int size = input.getShort() & 65535;
      check(size >= 2 && size <= MAX_ITEM_BYTES && size + 2 <= input.remaining(), "invalid item length");
      var items = new Wire(input.slice().limit(size));
      var inventory = items.stacks(null, CAPACITY);
      var equipment = items.stacks(null, WORN.length);
      check(!items.in.hasRemaining() && (inventory != null || equipment != null), "invalid item snapshot");
      clip.items = new ReplayItems(inventory, equipment);
      input.position(input.position() + size);
      tag = input.get();
      check((tag & ~TEN_FOUR) == RICH, "invalid item header");
    }
    check(baseTrack(tag), "invalid event version");
    int version = tag & ~TEN_FOUR;
    check(input.remaining() < wireLimit(version), "invalid event length for this version");
    var events = new Wire(inflate(input, rawLimit(version), true, max(1024L, 2L * input.remaining())));
    events.columns = columns;
    events.clip(clip, version, (tag & TEN_FOUR) != 0, null, false);
    if (columns != null) columns.finish(clip);
    check(!events.in.hasRemaining(), "trailing event data");
    return clip;
  }

  static ByteBuffer inflate(byte[] packed, int offset, int length, int max, boolean raw) throws IOException {
    return inflate(ByteBuffer.wrap(packed, offset, length), max, raw, max(1024L, 2L * length));
  }

  static ByteBuffer inflate(ByteBuffer packed, int max, boolean raw, long initial) throws IOException {
    check(max >= 0 && max < Integer.MAX_VALUE, "invalid expansion limit");
    int limit = max + 1;
    var result = new byte[(int)min(limit, initial)];
    var inflater = new Inflater(raw);
    try {
      inflater.setInput(packed);
      int size = 0;
      while (!inflater.finished()) {
        if (size == result.length) {
          check(result.length < limit, "invalid compressed events");
          result = Arrays.copyOf(result, (int)min(limit, 2L * result.length));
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

  // The uncompressed extension can also be constructed outside Wire. Run
  // the same roster checks there as when reading or writing an event stream.
  static void validateCrowd(ReplayClip clip) throws IOException {
    var crowd = clip.crowd;
    check((crowd.empty() || clip.duration == LENGTH) && crowd.frames.size() <= MAX_SNAPSHOTS
        && crowd.shots.size() <= MAX_SHOTS, "invalid crowd size");
    var identities = new BitSet();
    int previous = -1;
    for (var frame : crowd.frames) {
      check(frame.time > previous && frame.time <= clip.duration, "invalid crowd time");
      previous = frame.time;
      identities.clear();
      int players = 0;
      for (var member : frame.members) {
        int key = member.key;
        check(key >= 0 && key <= 65535 && !identities.get(key), "invalid crowd identity");
        identities.set(key);
        check(member.model >= 0 ? member.model <= 65535 : ~member.model < clip.looks.size(), "invalid crowd model");
        if (member.model < 0) players++;
        validateActor(member.actor);
      }
      check(players <= PLAYER_LIMIT && frame.members.length - players <= NPC_LIMIT, "invalid crowd size");
    }

    int last = 0;
    for (var shot : crowd.shots) {
      check(shot.time >= last && shot.time <= clip.duration && shot.effect >= 0 && shot.effect <= 65535
          && shot.delay >= -5000 && shot.delay <= 5000 && shot.duration > 0 && shot.duration <= 5000
          && mapPoint(shot.fromX, shot.fromY) && mapPoint(shot.toX, shot.toY), "invalid crowd projectile");
      last = shot.time;
    }
  }

  private static boolean mapPoint(int x, int y) { return x >= 0 && x < 16384 && y >= 0 && y < 16384; }

  private static void validateActor(ActorData actor) throws IOException {
    check(mapPoint(actor.x, actor.y) && actor.yaw >= 0 && actor.yaw < 2048, "actor outside map");
    MotionData m = actor.motion;
    check(m == null || m.x >= 0 && m.x < 128 && m.y >= 0 && m.y < 128 && validAnimation(m.movement, m.frame),
        "invalid local motion sample");
  }

  private static boolean validAnimation(int sequence, int frame) {
    return sequence >= -1 && sequence <= 65535 && frame >= 0 && frame <= 65535;
  }

  private static boolean validLocalPoint(int x, int y) {
    return x >= 0 && x < (16384 << 7) && y >= 0 && y < (16384 << 7);
  }

  static void check(boolean valid, String explanation) throws IOException {
    if (!valid) throw new IOException(explanation);
  }

  static final class Wire extends ByteArrayOutputStream implements ByteSource {
    final ByteBuffer in;
    final boolean reading;
    final WriteScratch scratch;
    ReplayPrecision columns;
    BitSet pendingHits;
    boolean marked;
    int duration;

    Wire() { this(null); }
    Wire(ByteBuffer in) {
      super(in == null ? 2048 : 0);
      this.in = in;
      reading = in != null;
      scratch = reading ? null : new WriteScratch();
    }

    byte[] encode(ReplayClip clip, int budget, ReplayNames retained, boolean overflow) throws IOException {
      reset();
      marked = false;
      if (pendingHits != null) pendingHits.clear();
      int version = version(clip);
      clip(clip, version, clip.tenFour, retained, overflow);
      int body = size();
      check(body <= rawLimit(version), "too many event bytes");
      if (clip.items != null) {
        var items = clip.items;
        check(clip.rich && (items.inventory != null || items.equipment != null), "invalid item snapshot");
        stacks(items.inventory, CAPACITY);
        stacks(items.equipment, WORN.length);
      }
      return packet(body, version, clip, budget);
    }

    byte[] packet(int body, int version, ReplayClip clip, int budget) throws IOException {
      int limit = min(budget, wireLimit(version));
      check(limit > 1, "replay exceeds encoded size limit");
      int items = count - body, available = items == 0 ? limit : limit - items - 3;
      var packed = new byte[min(limit, body + 256) + 1];
      int size = pack(body, packed, Deflater.DEFAULT_COMPRESSION);
      if (size < 0 && budget <= LIMIT) size = pack(body, packed, Deflater.BEST_COMPRESSION);
      else if (size > available && available > 1) {
        var smaller = new byte[available + 1];
        int reduced = pack(body, smaller, Deflater.BEST_COMPRESSION);
        if (reduced > 0) {
          size = reduced;
          packed = smaller;
        }
      }
      check(size > 0, "replay exceeds encoded size limit");
      packed[0] = (byte)(version | (clip.tenFour ? TEN_FOUR : 0));
      if (items == 0 || size > available) {
        check(items == 0 || clip.publicTrack, "local replay with items exceeds encoded size limit");
        return Arrays.copyOf(packed, size);
      }
      return ByteBuffer.allocate(3 + items + size).put((byte)WITH_ITEMS).putShort((short)items)
          .put(buf, body, items).put(packed, 0, size).array();
    }

    private int pack(int length, byte[] wire, int level) {
      try (var zip = new Block(level, true, wire)) {
        int n = zip.encode(ByteBuffer.wrap(buf).position(length), 1);
        return n < wire.length ? n : -1;
      }
    }

    private static final class WriteScratch {
      final CacheRequest.Look look = new CacheRequest.Look();
      final ActorData actor = new ActorData();
      final NpcData npc = new NpcData();
      final ShotData shot = new ShotData();
      final State state = new State();
      final OverheadData overhead = new OverheadData();
    }

    @Override public int read() { return in.hasRemaining() ? in.get() & 255 : -1; }

    int b(int value) throws IOException { return b(value, 255); }

    int b(int value, int max) throws IOException {
      if (reading) value = read();
      check(value >= 0 && value <= max, "event byte outside range");
      if (!reading) write(value);
      return value;
    }

    long bounded(long value, long max) throws IOException {
      if (reading) value = readUnsigned(this, 63);
      check(value >= 0 && value <= max, "event field outside range");
      if (!reading) writeUnsigned(this, value);
      return value;
    }

    int u(int value, int max) throws IOException { return (int) bounded(value, max); }

    int s(int value, long max) throws IOException {
      long n = bounded(((long)value << 1) ^ (value >> 31), max);
      return (int)((n >>> 1) ^ -(n & 1));
    }

    boolean f(boolean value) throws IOException { return b(value ? 1 : 0, 1) != 0; }

    String text(String value) throws IOException {
      if (!reading) {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        u(bytes.length, 160);
        write(bytes);
        return value;
      }
      int size = u(0, 160);
      check(in.remaining() >= size, "truncated player name");
      var bytes = in.slice().limit(size);
      in.position(in.position() + size);
      return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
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

    void clip(ReplayClip clip, int version, boolean tenFour, ReplayNames retained, boolean overflow) throws IOException {
      boolean rich = version == RICH, local = version >= LOCAL_MOTION;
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
        clip.duration = version < LONG ? 7000 : LENGTH;
      }
      check(clip.duration == (version < LONG ? 7000 : LENGTH) && (!tenFour || version >= LONG)
          && clip.localMotion == local && (!local || rich || clip.pkVictim == null), "invalid replay window");
      duration = clip.duration;
      int maxFrames = version < LONG ? 240 : MAX_FRAMES;
      transfer(clip.looks, version >= CROWD ? MAX_LOOKS : LEGACY_MAX_LOOKS, this::look);
      timed(clip.frames, maxFrames, false, false,
          (frame, time) -> {
            int look = b(reading ? 0 : frame.look, clip.looks.size() - 1);
            State pose = state(reading ? null : frame.state, local, rich, tenFour);
            if (time == clip.eventTime() && (test || victim != null || pose.hp == 0)) marked = true;
            if (pose.hitPlayer != -1) {
              check(tenFour && pose.hit != null && !npcHit(pose.hit) && pose.hitPlayer >= 0, "invalid player hit");
              if (pendingHits == null) pendingHits = new BitSet();
              pendingHits.set(pose.hitPlayer);
            }
            return reading ? new Frame(time, look, pose) : frame;
          });
      check(marked && clip.frames.get(0).time == start, "invalid start or missing replay event");
      if (version >= OVERHEADS) timed(clip.overheads, maxFrames, false, true, (frame, time) -> {
        OverheadData out = reading ? new OverheadData() : scratch.overhead;
        OverheadData source = reading ? out : frame.icons;
        out.player = icons(source.player, 2);
        out.npc = icons(source.npc, 8);
        out.player_bar = f(source.player_bar);
        return reading ? new Overheads(time, out) : frame;
      });
      if (version == BANK || version >= LONG && f(clip.bank != null)) {
        long gp = bounded(clip.bank == null ? 0 : clip.bank.gp, Long.MAX_VALUE);
        boolean partial = f(clip.bank != null && clip.bank.partial);
        if (reading) clip.bank = new LocalBankValue.Report(gp, partial);
      }
      if (version >= SCENES) {
        boolean normalWorld = f(clip.normalWorld);
        if (reading) clip.normalWorld = normalWorld;
        timed(clip.sceneChanges, MAX_SCENE_CHANGES, false, true, (map, time) -> location(map, time, false));
      }
      check(version >= LONG || !clip.normalWorld && clip.sceneChanges.isEmpty(), "invalid scene changes");
      check(victim == null || eligibleForRelay(clip) && clip.bank == null && ReplayNames.valid(victim)
          && !victim.isBlank() && !victim.replace('_', ' ').strip().equalsIgnoreCase(name.replace('_', ' ').strip()),
          "invalid PK subject");
      for (var scene : clip.sceneChanges)
        check(scene.time > clip.eventTime() && clip.frames.stream().anyMatch(f -> f.time == scene.time && f.state.visible),
            "invalid scene change time");
      if (version >= CROWD) crowd(clip, retained, overflow);
      check(rich || !clip.crowd.empty() || clip.looks.size() <= LEGACY_MAX_LOOKS, "invalid outfit count");
      check(pendingHits == null || pendingHits.isEmpty(), "missing player");
      if (version >= LOCAL_ARENA) {
        var snapshots = new ArenaRows(version >= LOCAL_OBJECTS);
        timed(clip.arena.frames, MAX_FRAMES, false, true, frame -> frame.time, snapshots::transfer);
      }
    }

    ReplayItems.Stack[] stacks(ReplayItems.Stack[] source, int size) throws IOException {
      if (!f(source != null)) return null;
      if (reading) source = new ReplayItems.Stack[size];
      check(source.length == size, "invalid container length");
      for (int i = 0; i < size; i++) {
        var item = source[i];
        if (item != null)
          check(item.id >= 0 && item.id <= MAX_ID && item.quantity > 0, "invalid item stack");
        int id = u(item == null ? 0 : item.id + 1, MAX_ID + 1) - 1;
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

    private static final ActorData INITIAL = new ActorData();

    // Primary poses and first appearances use the same absolute fields.
    // Later rows inherit values, never the mutable actor from an earlier tick.
    ActorData actor(ActorData source, ActorData previous, int fields) throws IOException {
      ActorData out = reading ? new ActorData() : scratch.actor;
      if (reading) source = out;
      ActorData old = previous == null ? INITIAL : previous;
      out.x = old.x + ((fields & POSITION) != 0 ? s16(source.x - old.x) : 0);
      out.y = old.y + ((fields & POSITION) != 0 ? s16(source.y - old.y) : 0);
      out.yaw = previous == null ? u(source.yaw, 2047)
          : (old.yaw + ((fields & YAW) != 0 ? s16(((source.yaw - old.yaw + 1024) & 2047) - 1024) : 0)) & 2047;
      out.seq = (fields & SEQUENCE) != 0 ? s16(source.seq) : old.seq;
      out.frame = (fields & FRAME) != 0 ? u16(source.frame) : old.frame;
      return out;
    }

    private static final MotionData EMPTY_MOTION = new MotionData(0, 0, -1, 0, false);

    MotionData motion(MotionData m) throws IOException {
      if (!f(m != null)) return null;
      if (reading) m = EMPTY_MOTION;
      int x = b(m.x, 127), y = b(m.y, 127), movement = optional(m.movement);
      int frame = movement >= 0 ? u16(m.frame) : 0;
      boolean action = f(m.action);
      return reading ? new MotionData(x, y, movement, frame, action) : null;
    }

    NpcData npc(NpcData source) throws IOException {
      if (!f(source != null)) return null;
      NpcData out = reading ? new NpcData() : scratch.npc;
      if (reading) source = out;
      out.id = u16(source.id);
      out.actor = actor(source.actor, null, ALL_FIELDS);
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
      out.actor = actor(source.actor, null, ALL_FIELDS);
      out.npc = npc(source.npc);
      if (reading) out.camera = rich ? standardCamera() : new int[] {u(0, 2047), u(0, 2047), u(0, 8192)};
      var camera = source.camera;
      check(camera != null && camera.length == 3 && camera[0] >= 0 && camera[0] < 2048
          && camera[1] >= 0 && camera[1] < 2048 && camera[2] >= 500 && camera[2] <= 8192, "invalid camera");
      if (!reading && !rich) for (int angle : camera) writeUnsigned(this, angle);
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
      if (!reading) out = source;
      validateActor(out.actor);
      if (out.npc != null) validateActor(out.npc.actor);
      if (!localMotion && out.npc != null)
        check(out.npc.index >= -1 && out.npc.index <= 65535 && out.npc.crowdKey >= -1
            && out.npc.crowdKey <= 65535, "invalid local NPC identity");
      check(out.shot == null || out.shot.duration > 0, "invalid projectile duration");
      return out;
    }

    private static final Shot EMPTY_SHOT = new Shot(0, 0, 0, 0, 0, 0, 0, 0);

    void crowd(ReplayClip clip, ReplayNames retained, boolean overflow) throws IOException {
      var crowd = clip.crowd;
      var rows = new CrowdRows(clip, retained);
      timed(crowd.frames, MAX_SNAPSHOTS, true, true, rows::transfer);
      List<Shot> shots = crowd.shots;
      if (overflow && shots.size() > LEGACY_SHOTS) shots = shots.subList(0, LEGACY_SHOTS);
      timed(shots, clip.rich && !clip.publicTrack ? MAX_SHOTS : LEGACY_SHOTS, true, false,
          shot -> shot.time, (shot, time) -> {
            if (reading) shot = EMPTY_SHOT;
            int effect = u16(shot.effect), delay = s16(shot.delay), duration = u(shot.duration, 5000);
            int x = u(shot.fromX, 16383), y = u(shot.fromY, 16383);
            int toX = u(shot.toX, 16383), toY = u(shot.toY, 16383);
            return reading ? new Shot(time, effect, delay, duration, x, y, toX, toY) : shot;
          });
      validateCrowd(clip);
    }

    @RequiredArgsConstructor
    private final class CrowdRows {
      final ReplayClip clip;
      final ReplayNames retained;
      final Map<Integer, Integer> keys = new HashMap<>();
      Member[] previous = new Member[0];

      ReplayCrowd.Frame transfer(ReplayCrowd.Frame frame, int time) throws IOException {
        int size = u(reading ? 0 : frame.members.length, ACTOR_LIMIT);
        Member[] members = reading ? new Member[size] : frame.members;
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
          if (columns != null) columns.apply(pose);
          if (reading) members[index] = pose;
          if (pendingHits != null && pose.model < 0 && pose.key >= 0) pendingHits.clear(pose.key);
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
      if (member == previous) return 0;
      if (previous == null) return ALL_FIELDS;
      var actor = member.actor;
      var old = previous.actor;
      return (member.model != previous.model ? MODEL : 0)
          | (actor.x != old.x || actor.y != old.y ? POSITION : 0)
          | (actor.yaw != old.yaw ? YAW : 0) | (actor.seq != old.seq ? SEQUENCE : 0)
          | (actor.frame != old.frame ? FRAME : 0);
    }

    private Member actorDelta(int key, int fields, Member member, Member previous) throws IOException {
      check(previous != null || fields == ALL_FIELDS, "invalid first crowd pose");
      int model = (fields & MODEL) != 0 ? s(reading ? 0 : member.model, 131071) : previous.model;
      var pose = actor(reading ? null : member.actor, previous == null ? null : previous.actor, fields);
      return reading ? new Member(key, model, pose) : member;
    }

    @FunctionalInterface
    interface Row<T> { T transfer(T value) throws IOException; }

    <T> void transfer(List<T> target, int max, Row<T> row) throws IOException {
      timed(target, max, false, false, null, (source, time) -> row.transfer(source));
    }

    <T> List<T> rows(List<T> source, int max, Row<T> row) throws IOException {
      List<T> result = reading ? new ArrayList<>() : source;
      transfer(result, max, row);
      return reading ? List.copyOf(result) : result;
    }

    @FunctionalInterface
    interface TimedRow<T> { T transfer(T source, int time) throws IOException; }

    <T> void timed(Track<T> target, int max, boolean delta, boolean strict, TimedRow<T> row) throws IOException {
      timed(target, max, delta, strict, target.timestamp, row);
    }

    <T> void timed(List<T> target, int max, boolean delta, boolean strict,
        java.util.function.ToIntFunction<T> timestamp, TimedRow<T> row) throws IOException {
      int count = u(target.size(), max), previous = 0;
      if (reading && target instanceof ArrayList) ((ArrayList<?>)target).ensureCapacity(count);
      for (int i = 0; i < count; i++) {
        T source = reading ? null : target.get(i);
        if (timestamp != null) {
          int base = delta ? previous : 0;
          int time = base + u(reading ? 0 : timestamp.applyAsInt(source) - base, duration - base);
          check(time >= previous && (!strict || i == 0 || time > previous), "invalid timeline order");
          previous = time;
        }
        T value = row.transfer(source, previous);
        if (reading) target.add(value);
      }
    }

    private static final Floor EMPTY_FLOOR = new Floor(0, 0, 0, 0, 0);
    private static final Tornado EMPTY_TORNADO = new Tornado(0, 0, 0, 0, 0, -1, 0);
    private static final Impact EMPTY_IMPACT = new Impact(0, 0, 0, 0, 0);
    private static final Prop EMPTY_PROP = Prop.absent(new PropKey(0, 0, 0, 0));

    Floor floor(Floor v) throws IOException {
      if (reading) v = EMPTY_FLOOR;
      int x = u(v.x, 16383), y = u(v.y, 16383), id = u16(v.id), type = b(v.type, 31), yaw = u(v.yaw, 2047);
      check(ReplayArena.dangerFloor(id), "invalid arena tile");
      return reading ? new Floor(x, y, id, type, yaw) : v;
    }

    Tornado tornado(Tornado v) throws IOException {
      if (reading) v = EMPTY_TORNADO;
      int index = u16(v.index), id = u16(v.id), x = coordinate(v.x), y = coordinate(v.y);
      int yaw = u(v.yaw, 2047), seq = optional(v.sequence), frame = u16(v.frame);
      check(ReplayArena.tornado(id), "invalid tornado");
      return reading ? new Tornado(index, id, x, y, yaw, seq, frame) : v;
    }

    Impact impact(Impact v) throws IOException {
      if (reading) v = EMPTY_IMPACT;
      int id = u16(v.id), x = coordinate(v.x), y = coordinate(v.y), height = s(v.height, 8192), frame = u16(v.frame);
      return reading ? new Impact(id, x, y, height, frame) : v;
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

    @RequiredArgsConstructor
    private final class ArenaRows {
      final boolean objects;
      List<Floor> floor = List.of();
      List<Prop> props = List.of();

      ReplayArena.Frame transfer(ReplayArena.Frame frame, int time) throws IOException {
        var snapshot = reading ? Snapshot.EMPTY : frame.snapshot;
        if (f(!snapshot.floor.equals(floor))) floor = rows(snapshot.floor, MAX_FLOORS, Wire.this::floor);
        var tornadoes = rows(snapshot.tornadoes, MAX_TORNADOES, Wire.this::tornado);
        var impacts = rows(snapshot.impacts, MAX_IMPACTS, Wire.this::impact);
        if (objects && f(!snapshot.props.equals(props))) {
          List<Prop> previous = props;
          props = rows(snapshot.props, MAX_PROPS, value -> {
            int reuse = u(reading ? 0 : previous.indexOf(value) + 1, previous.size());
            return reuse == 0 ? prop(value) : previous.get(reuse - 1);
          });
        }
        return reading ? new ReplayArena.Frame(time, new Snapshot(floor, tornadoes, impacts, props)) : frame;
      }
    }

  }

}
