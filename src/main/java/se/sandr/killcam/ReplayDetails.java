package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Optional outer envelope. Its inner track remains readable by HCW-only viewers after stripping it. */
final class ReplayDetails {
  static final byte PRIVATE = 19, SHARED = 20;
  static final int HCW = 1, HCIM = 2, HCGIM = 4;
  static final String HEADER = "HCW-Death-Types";

  private static final int PROFILE = 64, TARGETS = 32, OVERFLOW = 16, LOOT = 8;
  private final ReplayLoot loot;
  private final ReplayNames localNames;
  final ReplayNames publicNames;
  private static final int SHOT_BYTES = 16;
  private byte[] overflow = new byte[0];
  private byte[] targets = new byte[0];
  private byte[] bars;
  private int targetCount;
  private ReplayClip source;
  private boolean withPrecision = true;

  void omitPrecision() { withPrecision = false; }
  boolean needsBattle(int eventBytes) { return ReplayCodec.needsBattle(source, eventBytes + reserve()); }
  private final int kind;
  private final byte[] profile, levels, snapshot;

  ReplayDetails(ReplayClip clip) throws IOException {
    this(clip, clip.publicTrack ? clip.sharedNames : ReplayNames.fighters(clip));
  }

  ReplayDetails(ReplayClip clip, ReplayNames publicNames) throws IOException {
    loot = clip.loot;
    localNames = clip.names;
    this.publicNames = publicNames;
    kind = clip.kind;
    if (!known(kind)) throw new IOException("Unknown death category");
    RecordedProfile card = clip.profile;
    if (card == null && clip.stats != null) card = clip.stats.snapshot();
    profile = card == null ? new byte[0] : card.encode();
    levels = clip.levels.encode();
    ReplayLevels single = new ReplayLevels();
    // If the history won't fit, show the death snapshot throughout the available clip.
    single.observe(clip.availableFrom, clip.levels.at(clip.eventTime()));
    snapshot = single.encode();
    targets(clip);
  }

  // One byte per shot for normal rosters. Large local keys use an escaped unsigned short.
  void targets(ReplayClip clip) throws IOException {
    var shots = clip.crowd.shots;
    source = clip;
    // Reserve visible HP on the final roster before spending any room on motion or optional detail.
    bars = ReplayPrecision.encodeBars(clip, kind);
    targetCount = shots.size();
    if (shots.size() > ReplayCrowd.MAX_SHOTS) throw new IOException("Too many projectiles");
    overflow = new byte[0];
    if (clip.publicTrack && shots.size() > ReplayCrowd.LEGACY_SHOTS) {
      // Only already-filtered shots go here. Older clients receive the unchanged inner track.
      ReplayCodec.validateCrowd(clip);
      int extra = shots.size() - ReplayCrowd.LEGACY_SHOTS;
      ByteBuffer out = ByteBuffer.allocate(2 + extra * SHOT_BYTES).putShort((short)extra);
      for (int i = ReplayCrowd.LEGACY_SHOTS; i < shots.size(); i++) {
        var s = shots.get(i);
        out.putShort((short)s.time).putShort((short)s.effect).putShort((short)s.delay).putShort((short)s.duration)
            .putShort((short)s.fromX).putShort((short)s.fromY).putShort((short)s.toX).putShort((short)s.toY);
      }
      overflow = out.array();
    }
    if (shots.stream().allMatch(s -> s.target == ReplayCrowd.Shot.TILE)) {
      targets = new byte[0];
      return;
    }
    ByteBuffer out = ByteBuffer.allocate(shots.size() * 3);
    for (var shot : shots) {
      if (shot.target < -2 || shot.target > 65535) throw new IOException("Bad projectile target");
      if (shot.target < 253) out.put((byte)(shot.target + 2));
      else out.put((byte)255).putShort((short)shot.target);
    }
    targets = Arrays.copyOf(out.array(), out.position());
  }

  private static void readOverflow(ByteBuffer input, ReplayClip clip) throws IOException {
    if (!clip.publicTrack || clip.crowd.shots.size() != ReplayCrowd.LEGACY_SHOTS || input.remaining() < 2)
      throw new IOException("Missing projectile base");
    int count = input.getShort() & 65535;
    if (count < 1 || count > ReplayCrowd.MAX_SHOTS - ReplayCrowd.LEGACY_SHOTS || input.remaining() < count * SHOT_BYTES)
      throw new IOException("Bad projectile extension");
    for (int i = 0; i < count; i++)
      clip.crowd.shots.add(new ReplayCrowd.Shot(input.getShort(),input.getShort() & 65535,input.getShort(),
          input.getShort(),input.getShort(),input.getShort(),input.getShort(),input.getShort()));
    ReplayCodec.validateCrowd(clip);
  }

  private static void readTargets(ByteBuffer input, ReplayClip clip) throws IOException {
    var shots = clip.crowd.shots;
    if (shots.isEmpty()) throw new IOException("No projectiles for target table");
    for (int i = 0; i < shots.size(); i++) {
      if (!input.hasRemaining()) throw new IOException("Short projectile target table");
      int value = input.get() & 255;
      if (value == 255 && input.remaining() < 2) throw new IOException("Missing projectile target");
      int target = value == 255 ? input.getShort() & 65535 : value - 2;
      shots.set(i, shots.get(i).tracking(target));
    }
  }

  int reserve() {
    int bytes = profile.length + snapshot.length + targets.length + overflow.length + bars.length;
    return kind == HCW && bytes == 0 && levels.length == 0 ? 0 : 4 + bytes;
  }

  static boolean known(int kind) { return kind == HCW || kind == HCIM || kind == HCGIM; }
  static String label(int kind) { return kind == HCIM ? "HCIM" : kind == HCGIM ? "HCGIM" : "HCW"; }
  static int kind(byte[] data) { return data[0] != SHARED ? HCW : ReplayPrecision.present(data)
      ? data[4] & 255 : data[1] & (255 ^ PROFILE ^ TARGETS ^ OVERFLOW ^ LOOT); }
  static boolean week(byte[] data) { return data[0] == SHARED || data[0] == ReplayNames.SHARED; }

  static int mask(String field) {
    return field == null ? HCW : field.matches("[0-7]") ? field.charAt(0)-'0' : 0;
  }

  byte[] wrap(byte[] events, boolean shared, int budget) throws IOException {
    if (bars.length != 0 && source.publicTrack != shared) throw new IOException("Mismatched player bar source");
    ReplayClip decoded = null;
    if (shared && (targets.length > 0 || overflow.length > 0)) {
      decoded = ReplayCodec.decode(events);
      int remaining = decoded.crowd.shots.size();
      if (remaining == 0) targets = overflow = new byte[0];
      else if (remaining + overflow.length / SHOT_BYTES != targetCount) throw new IOException("Changed projectile order");
    }
    if (events.length > budget - reserve()) throw new IOException("No room for event snapshot");
    byte[] combat = (shared ? publicNames : localNames).combatBlock(events);
    boolean precise = withPrecision && source.publicTrack == shared && !source.crowd.frames.isEmpty();
    if (!precise && reserve() == 0 && loot.drops.isEmpty() && combat.length == 0) return events;
    int spare = Math.min(65535, budget - events.length - 4) - profile.length - targets.length - overflow.length
        - bars.length;
    byte[] timeline = levels.length <= spare ? levels : snapshot;
    if (combat.length > spare - timeline.length) combat = new byte[0];
    byte[] piles = loot.encode(spare - timeline.length - combat.length);
    int extra = spare - timeline.length - piles.length - combat.length;
    byte[] motion = precise ? ReplayPrecision.encode(source, kind, extra) : new byte[0];
    if ((motion.length != 0 || bars.length != 0)
        && !sameRoster(source, decoded != null ? decoded : ReplayCodec.decode(events))) {
      motion = new byte[0];
      if (bars.length != 0) throw new IOException("Changed player roster");
    }
    int tag = bars.length == 0 ? (motion.length == 0 ? kind : ReplayPrecision.MOTION)
        : (motion.length == 0 ? ReplayPrecision.BARS : ReplayPrecision.BARS_AND_MOTION);
    if (reserve() == 0 && piles.length == 0 && combat.length == 0 && motion.length == 0) return events;
    int length = profile.length + timeline.length + targets.length + overflow.length + piles.length + combat.length
        + motion.length + bars.length;
    return ByteBuffer.allocate(4 + length + events.length).put(shared ? SHARED : PRIVATE)
        .put((byte)(tag | (profile.length > 0 ? PROFILE : 0) | (targets.length > 0 ? TARGETS : 0)
            | (overflow.length > 0 ? OVERFLOW : 0) | (piles.length > 0 ? LOOT : 0))).putShort((short)length)
        .put(bars).put(motion).put(profile).put(overflow).put(targets).put(piles).put(combat).put(timeline).put(events).array();
  }

  // A negotiated downgrade can thin or remap the roster after the optional data was prepared.
  private static boolean sameRoster(ReplayClip a, ReplayClip b) {
    if (a.crowd.frames.size() != b.crowd.frames.size()) return false;
    for (int i = 0; i < a.crowd.frames.size(); i++) {
      var x = a.crowd.frames.get(i);
      var y = b.crowd.frames.get(i);
      if (x.time != y.time || x.members.length != y.members.length) return false;
      for (int j = 0; j < x.members.length; j++)
        if (x.members[j].key != y.members[j].key || x.members[j].model != y.members[j].model) return false;
    }
    return true;
  }

  static byte[] inner(byte[] data) {
    if (data[0] != SHARED && data[0] != PRIVATE) return data;
    int start = 4 + (ByteBuffer.wrap(data).getShort(2) & 65535);
    return Arrays.copyOfRange(data, start, data.length);
  }

  static ReplayClip read(byte[] wire) throws IOException {
    boolean shared = wire[0] == SHARED;
    if (wire.length < 6 || (shared && wire.length > ReplayCodec.LIMIT)) throw new IOException("Bad replay length");
    int kind = wire[1] & 255, n = ByteBuffer.wrap(wire).getShort(2) & 65535;
    boolean hasProfile = (kind & PROFILE) != 0;
    boolean hasTargets = (kind & TARGETS) != 0;
    boolean hasOverflow = (kind & OVERFLOW) != 0;
    boolean hasLoot = (kind & LOOT) != 0;
    kind &= ~(PROFILE | TARGETS | OVERFLOW | LOOT);
    boolean unconfirmed = !shared && (kind & 128) != 0;
    if (unconfirmed) kind &= 127;
    int tag = kind;
    boolean precise = (kind & 128) == 0 && ReplayPrecision.present(wire);
    if (precise) kind = wire[4] & 255;
    if (!known(kind) || n+6 > wire.length || (shared ? wire[4+n] != ReplayNames.SHARED :
        (wire[4+n] != ReplayNames.PRIVATE && !ReplayCodec.baseTrack(wire[4+n])))) throw new IOException("Bad replay details");
    ReplayClip clip = ReplayCodec.decode(inner(wire));
    if (!clip.rich || clip.publicTrack != shared || (kind != HCW && clip.pkVictim != null))
      throw new IOException("Inconsistent replay details");
    clip.kind = kind;
    clip.unconfirmed = unconfirmed;
    if (kind != HCW) clip.normalWorld = true;
    ByteBuffer details = ByteBuffer.wrap(wire,4,n);
    if (precise) ReplayPrecision.read(details, clip, tag);
    if (hasProfile) clip.profile = RecordedProfile.read(details);
    if (hasOverflow) readOverflow(details,clip);
    if (hasTargets) readTargets(details,clip);
    if (hasLoot) clip.loot.read(details, clip);
    (shared ? clip.sharedNames : clip.names).readCombat(details);
    clip.levels.read(details,clip.availableFrom,clip.duration);
    ReplayLevels.State state = clip.levels.at(clip.eventTime());
    if (clip.profile != null && state != null && state.total != clip.profile.total)
      throw new IOException("Inconsistent event level");
    return clip;
  }
}
