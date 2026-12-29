package se.sandr.killcam;

import static se.sandr.killcam.ReplayCodec.check;
import static se.sandr.killcam.ReplayCrowd.LEGACY_SHOTS;
import static se.sandr.killcam.ReplayCrowd.MAX_SHOTS;
import java.io.IOException;
import java.nio.*;
import java.util.Arrays;

final class ReplayDetails {
  static final byte PRIVATE = 19, SHARED = 20;
  static final int HCW = 1, HCIM = 2, HCGIM = 4;
  static final String HEADER = "HCW-Death-Types";

  private static final int PROFILE = 64, TARGETS = 32, OVERFLOW = 16, LOOT = 8;
  private static final int OPTIONS = PROFILE | TARGETS | OVERFLOW | LOOT;
  private final ReplayLoot loot;
  final ReplayNames publicNames;
  private static final int SHOT_BYTES = 16;
  private static final byte[] EMPTY = new byte[0];
  private byte[] overflow, targets, bars;
  private int targetCount;
  private ReplayClip source;
  private boolean withPrecision = true;

  void omitPrecision() { withPrecision = false; }
  boolean isPk() { return source.pkVictim != null; }
  boolean exceedsStandard(int eventBytes, int limit) {
    int total = eventBytes + reserve();
    return limit <= ReplayCodec.STANDARD_LIMIT && (total > limit || ReplayCodec.needsBattle(source, total));
  }

  byte[] projectFiltered(int budget, boolean pvp, boolean rich, boolean detailed) throws IOException {
    return ReplayCodec.projectFiltered(source, budget, pvp, rich, detailed ? this : null);
  }

  private final int kind;
  private final byte[] profile, levels, snapshot;

  ReplayDetails(ReplayClip clip) throws IOException {
    this(clip, clip.publicTrack ? clip.sharedNames : ReplayNames.fighters(clip));
  }

  ReplayDetails(ReplayClip clip, ReplayNames publicNames) throws IOException {
    loot = clip.loot;
    this.publicNames = publicNames;
    kind = clip.kind;
    check(known(kind), "Unknown death category");
    RecordedProfile card = clip.profile;
    if (card == null && clip.stats != null) card = clip.stats.snapshot();
    profile = card == null ? EMPTY : card.encode();
    levels = clip.levels.encode();
    if (levels.length == 0) snapshot = EMPTY;
    else {
      int time = clip.eventTime();
      var single = new ReplayLevels();
      single.observe(time, clip.levels.at(time));
      snapshot = single.encode();
    }
    targets(clip);
  }

  void targets(ReplayClip clip) throws IOException {
    var shots = clip.crowd.shots;
    source = clip;
    bars = ReplayPrecision.encode(clip, kind, 65535, true);
    targetCount = shots.size();
    check(targetCount <= MAX_SHOTS, "Too many projectiles");
    overflow = EMPTY;
    if (clip.publicTrack && shots.size() > LEGACY_SHOTS) {
      ReplayCodec.validateCrowd(clip);
      int extra = shots.size() - LEGACY_SHOTS;
      var out = ByteBuffer.allocate(2 + extra * SHOT_BYTES).putShort((short)extra);
      for (int i = LEGACY_SHOTS; i < shots.size(); i++) {
        var s = shots.get(i);
        out.putShort((short)s.time).putShort((short)s.effect).putShort((short)s.delay).putShort((short)s.duration)
            .putShort((short)s.fromX).putShort((short)s.fromY).putShort((short)s.toX).putShort((short)s.toY);
      }
      overflow = out.array();
    }
    targets = EMPTY;
    if (targetCount == 0 || shots.stream().allMatch(s -> s.target == ReplayCrowd.Shot.TILE)) return;
    var out = ByteBuffer.allocate(targetCount * 3);
    for (var shot : shots) {
      check(shot.target >= -2 && shot.target <= 65535, "Bad projectile target");
      if (shot.target < 253) out.put((byte)(shot.target + 2));
      else out.put((byte)255).putShort((short)shot.target);
    }
    targets = out.hasRemaining() ? Arrays.copyOf(out.array(), out.position()) : out.array();
  }

  private static void readShots(ByteBuffer in, ReplayClip clip, int flags) throws IOException {
    var shots = clip.crowd.shots;
    if ((flags & OVERFLOW) != 0) {
      int count = in.getShort() & 65535;
      check(clip.publicTrack && shots.size() == LEGACY_SHOTS && count > 0
          && count <= MAX_SHOTS - LEGACY_SHOTS, "Bad projectile extension");
      for (int i = 0; i < count; i++)
        shots.add(new ReplayCrowd.Shot(in.getShort(), in.getShort() & 65535, in.getShort(), in.getShort(),
            in.getShort(), in.getShort(), in.getShort(), in.getShort()));
      ReplayCodec.validateCrowd(clip);
    }
    if ((flags & TARGETS) == 0) return;
    check(!shots.isEmpty(), "No projectiles for target table");
    for (int i = 0; i < shots.size(); i++) {
      int value = in.get() & 255;
      shots.set(i, shots.get(i).tracking(value == 255 ? in.getShort() & 65535 : value - 2));
    }
  }

  int reserve() {
    int bytes = mandatoryBytes() + snapshot.length;
    return kind == HCW && bytes == 0 && levels.length == 0 ? 0 : 4 + bytes;
  }

  private int mandatoryBytes() { return profile.length + targets.length + overflow.length + bars.length; }

  static boolean envelope(byte[] data) { return data[0] == SHARED || data[0] == PRIVATE; }
  static int detailsLength(byte[] data) { return Short.toUnsignedInt(ByteBuffer.wrap(data).getShort(2)); }

  static boolean known(int kind) { return kind == HCW || kind == HCIM || kind == HCGIM; }
  static int kind(byte[] data) { return data[0] != SHARED ? HCW : ReplayPrecision.present(data)
      ? data[4] & 255 : (data[1] & 255) & ~OPTIONS; }
  static boolean week(byte[] data) { return data[0] == SHARED || data[0] == ReplayNames.SHARED; }

  static int mask(String field) {
    return field == null ? HCW : field.matches("[0-7]") ? field.charAt(0)-'0' : 0;
  }

  byte[] wrap(byte[] events, boolean shared, int budget) throws IOException {
    return wrap(events, shared, budget, false, null);
  }

  // Only for the event bytes just written from this exact projection.
  byte[] encode(byte[] events, ReplayNames names, int budget, boolean scene) throws IOException {
    boolean shared = names != null;
    if (shared) events = names.share(source, events, budget);
    return wrap(events, shared, budget, scene, source);
  }

  private static int flag(byte[] block, int bit) { return block.length == 0 ? 0 : bit; }

  private byte[] wrap(byte[] events, boolean shared, int budget, boolean scene, ReplayClip decoded)
      throws IOException {
    boolean health = bars.length > 0;
    check(!health || source.publicTrack == shared, "Mismatched player bar source");
    if (shared && decoded == null && (targets.length > 0 || overflow.length > 0)) {
      decoded = ReplayCodec.decode(events);
      int remaining = decoded.crowd.shots.size();
      if (remaining == 0) targets = overflow = EMPTY;
      else check(remaining + overflow.length / SHOT_BYTES == targetCount, "Changed projectile order");
    }
    int reserved = reserve();
    check(events.length <= budget - reserved, "No room for event snapshot");
    byte[] combat = (shared ? publicNames : source.names).combatBlock(events);
    boolean precise = withPrecision && source.publicTrack == shared && !source.crowd.frames.isEmpty();
    int spare = Math.min(65535, budget - events.length - 4) - mandatoryBytes();
    byte[] timeline = levels.length <= spare ? levels : snapshot;
    if (combat.length > spare - timeline.length) combat = EMPTY;
    int extra = spare - timeline.length - combat.length;
    byte[] piles = scene ? EMPTY : loot.encode(extra);
    byte[] motion = precise ? ReplayPrecision.encode(source, kind, extra - piles.length, false) : EMPTY;
    if (decoded != source && (motion.length != 0 || health)
        && !sameRoster(source, decoded != null ? decoded : ReplayCodec.decode(events))) {
      motion = EMPTY;
      check(!health, "Changed player roster");
    }
    if (scene) piles = loot.encode(extra - motion.length);
    int tag = motion.length == 0 ? health ? ReplayPrecision.BARS : kind
        : health ? ReplayPrecision.BARS_AND_MOTION : ReplayPrecision.MOTION;
    if (reserved == 0 && piles.length == 0 && combat.length == 0 && motion.length == 0) return events;
    int length = mandatoryBytes() + timeline.length + piles.length + combat.length + motion.length;
    return ByteBuffer.allocate(4 + length + events.length).put(shared ? SHARED : PRIVATE)
        .put((byte)(tag | flag(profile, PROFILE) | flag(targets, TARGETS)
            | flag(overflow, OVERFLOW) | flag(piles, LOOT))).putShort((short)length)
        .put(bars).put(motion).put(profile).put(overflow).put(targets).put(piles).put(combat).put(timeline).put(events).array();
  }

  private static boolean sameRoster(ReplayClip a, ReplayClip b) {
    var before = a.crowd.frames;
    var after = b.crowd.frames;
    if (before.size() != after.size()) return false;
    for (int i = 0; i < before.size(); i++) {
      var x = before.get(i);
      var y = after.get(i);
      if (x.time != y.time || x.members.length != y.members.length) return false;
      for (int j = 0; j < x.members.length; j++)
        if (x.members[j].key != y.members[j].key || x.members[j].model != y.members[j].model) return false;
    }
    return true;
  }


  static byte[] inner(byte[] data) {
    if (!envelope(data)) return data;
    int start = 4 + detailsLength(data);
    return Arrays.copyOfRange(data, start, data.length);
  }

  static ReplayClip read(byte[] wire) throws IOException {
    boolean shared = wire[0] == SHARED;
    check(wire.length >= 6 && wire.length <= ReplayCodec.LOCAL_LIMIT, "Bad replay length");
    int flags = wire[1] & 255, offset = 4 + detailsLength(wire), tag = flags & ~OPTIONS;
    boolean unconfirmed = !shared && (tag & 128) != 0;
    if (unconfirmed) tag &= 127;
    boolean precise = (tag & 128) == 0 && ReplayPrecision.present(wire);
    int kind = precise ? wire[4] & 255 : tag;
    check(known(kind) && offset + 2 <= wire.length, "Bad replay details");
    byte inner = wire[offset];
    check(shared ? inner == ReplayNames.SHARED : inner == ReplayNames.PRIVATE || ReplayCodec.baseTrack(inner),
        "Bad replay details");
    var details = ByteBuffer.wrap(wire, 4, offset - 4);
    ReplayClip clip;
    try {
      ReplayPrecision columns = precise ? new ReplayPrecision(details, kind, tag) : null;
      clip = ReplayNames.read(wire, offset, columns);
      check(clip.rich && clip.publicTrack == shared && (kind == HCW || clip.pkVictim == null),
          "Inconsistent replay details");
      clip.kind = kind;
      clip.unconfirmed = unconfirmed;
      if (kind != HCW) clip.normalWorld = true;
      if ((flags & PROFILE) != 0) clip.profile = RecordedProfile.read(details);
      readShots(details, clip, flags);
      if ((flags & LOOT) != 0) clip.loot.read(details, clip);
      (shared ? clip.sharedNames : clip.names).readCombat(details);
      clip.levels.read(details, clip.availableFrom, clip.duration);
    } catch (BufferUnderflowException shortTrack) {
      throw new IOException("Truncated replay details", shortTrack);
    }
    ReplayLevels.State state = clip.levels.at(clip.eventTime());
    check(clip.profile == null || state == null || state.total == clip.profile.total, "Inconsistent event level");
    return clip;
  }
}
