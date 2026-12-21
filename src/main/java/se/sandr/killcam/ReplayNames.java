package se.sandr.killcam;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Separate, bounded tables for a private recording and a negotiated seven-day replay. */
final class ReplayNames {
  static final byte PRIVATE = 17;
  static final byte SHARED = 18;
  static final String HEADER = "HCW-Actor-Names";
  static final String WEEK = "7d";
  static final long WEEK_MS = java.util.concurrent.TimeUnit.DAYS.toMillis(7);
  static final int MAX = 64;
  private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9 _-]{1,12}");
  private final Map<Integer, String> labels = new TreeMap<>();
  private final Map<Integer, Integer> combat = new TreeMap<>();

  static String player(String value) {
    if (value == null) return null;
    String s = value.replace('\u00a0', ' ').strip();
    return NAME.matcher(s).matches() ? s : null;
  }

  void remember(int key, String name) {
    remember(key, name, 0);
  }

  void remember(int key, String name, int level) {
    if (key < 0 || key > 65535 || name == null) return;
    String existing = labels.get(key);
    if (existing == null) {
      if (labels.size() >= MAX) return;
      existing = player(name);
      if (existing == null) return;
      labels.put(key, existing);
    }
    if (level >= 3 && level <= 126 && existing.equals(name)) combat.putIfAbsent(key, level);
  }

  int combat(int key) { return combat.getOrDefault(key, 0); }

  // The optional details block uses one byte per name in the *final* table. A
  // reduced upload may have dropped players, so never use the original roster order.
  byte[] combatBlock(byte[] named) throws IOException {
    if (combat.isEmpty() || (named[0] != SHARED && named[0] != PRIVATE)) return new byte[0];
    ByteBuffer in = ByteBuffer.wrap(named);
    ReplayNames actual = readTable(in);
    byte[] result = new byte[1 + actual.labels.size()];
    result[0] = (byte)(128 | actual.labels.size());
    int index = 1;
    boolean any = false;
    for (var entry : actual.labels.entrySet()) {
      int id = entry.getKey();
      int level = entry.getValue().equals(get(id)) ? combat(id) : 0;
      result[index++] = (byte)level;
      any |= level != 0;
    }
    return any ? result : new byte[0];
  }

  void readCombat(ByteBuffer in) throws IOException {
    // A skills timeline starts with a time from 0 to 14000, so its top bit is always clear.
    if (!in.hasRemaining() || in.get(in.position()) >= 0) return;
    int count = in.get() & 127;
    if (count == 0 || count != labels.size() || in.remaining() < count)
      throw new IOException("Unmatched player levels");
    for (int id : labels.keySet()) {
      int level = in.get() & 255;
      if (level == 0) continue;
      if (level < 3 || level > 126) throw new IOException("Invalid player combat level");
      combat.put(id,level);
    }
    if (combat.isEmpty()) throw new IOException("Empty combat levels");
  }

  String get(int key) { return labels.get(key); }
  boolean empty() { return labels.isEmpty(); }

  byte[] local(byte[] events) {
    if (empty()) return events;
    return wrap(events, PRIVATE, ReplayCodec.LOCAL_LIMIT);
  }

  int bytes() {
    int total = 2;
    for (String value : labels.values()) total += 3 + value.length();
    return total;
  }

  private byte[] wrap(byte[] events, byte type, int limit) {
    int extra = bytes();
    if (events.length + extra > limit) return events;
    ByteBuffer out = ByteBuffer.allocate(events.length + extra);
    out.put(type).put((byte) labels.size());
    labels.forEach((key, name) -> out.putShort(key.shortValue()).put((byte) name.length())
        .put(name.getBytes(StandardCharsets.US_ASCII)));
    return out.put(events).array();
  }

  // Only slots already present in the filtered public track can receive a name.
  static ReplayNames fighters(ReplayClip source) {
    ReplayNames selected = new ReplayNames();
    Map<String, Integer> slots = ReplayCodec.pvpFighters(source);
    if (slots.isEmpty()) return selected;
    source.combatants.forEach((key, fighter) -> {
      Integer slot = slots.get(fighter);
      if (slot != null) selected.remember(slot, source.names.get(key), source.names.combat(key));
    });
    return selected;
  }

  byte[] share(byte[] payload, int limit) throws IOException {
    ReplayClip publicClip = ReplayCodec.decode(payload);
    if (!publicClip.publicTrack || !ReplayCodec.validRelayPayload(publicClip) || payload[0] == SHARED)
      throw new IOException("Expected filtered public track");
    ReplayNames used = new ReplayNames();
    for (ReplayCrowd.Frame frame : publicClip.crowd.frames)
      for (ReplayCrowd.Member member : frame.members)
        if (member.model < 0) used.remember(member.key, get(member.key));
    byte[] result = used.wrap(payload, SHARED, limit);
    if (result == payload) throw new IOException("Name table exceeds replay budget");
    return result;
  }

  // Caller has already validated the envelope. Older clients receive the original v15/v16 stream.
  static byte[] withoutNames(byte[] payload) {
    if (payload[0] != SHARED) return payload;
    int start = 2;
    for (int i = 0; i < (payload[1] & 255); i++) start += 3 + (payload[start + 2] & 255);
    return Arrays.copyOfRange(payload, start, payload.length);
  }

  private static ReplayNames readTable(ByteBuffer in) throws IOException {
    byte[] wire = in.array();
    boolean shared = in.get() == SHARED;
    int count = in.get() & 255;
    if (shared ? count > ReplayCrowd.PLAYER_LIMIT || wire.length > ReplayCodec.LIMIT : count < 1 || count > MAX)
      throw new IOException("Invalid actor count");
    ReplayNames names = new ReplayNames();
    for (int i = 0; i < count; i++) {
      if (in.remaining() < 3) throw new IOException("Missing actor");
      int key = in.getShort() & 65535, size = in.get() & 255;
      if (size < 1 || size > 12 || in.remaining() < size) throw new IOException("Invalid actor length");
      String name = new String(wire, in.position(), size, StandardCharsets.US_ASCII);
      if (!name.equals(player(name)) || names.labels.put(key, name) != null)
        throw new IOException("Invalid actor label");
      in.position(in.position() + size);
    }
    return names;
  }

  static ReplayClip read(byte[] wire) throws IOException {
    ByteBuffer in = ByteBuffer.wrap(wire);
    boolean shared = wire[0] == SHARED;
    ReplayNames names = readTable(in);
    if (in.remaining() < 2 || !ReplayCodec.baseTrack(wire[in.position()]))
      throw new IOException("Invalid nested replay");
    ReplayClip clip = ReplayCodec.decode(Arrays.copyOfRange(wire, in.position(), wire.length));
    if (shared) {
      if (!clip.publicTrack || !ReplayCodec.validRelayPayload(clip)) throw new IOException("Invalid shared replay");
      for (ReplayCrowd.Frame frame : clip.crowd.frames)
        for (ReplayCrowd.Member member : frame.members)
          if (member.model < 0) clip.sharedNames.remember(member.key, names.get(member.key));
      if (!names.labels.equals(clip.sharedNames.labels)) throw new IOException("Unmatched actor label");
    } else {
      if (clip.publicTrack) throw new IOException("Unexpected public track");
      clip.names.labels.putAll(names.labels);
    }
    return clip;
  }
}
