package se.sandr.killcam;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static se.sandr.killcam.ReplayCodec.*;
import static se.sandr.killcam.RecentDeaths.playerKey;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.regex.Pattern;

final class ReplayNames {
  static final byte PRIVATE = 17, SHARED = 18;
  static final String HEADER = "HCW-Actor-Names", WEEK = "7d";
  static final long WEEK_MS = java.util.concurrent.TimeUnit.DAYS.toMillis(7);
  static final int MAX = 64;
  private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9 _-]{1,12}");
  private final Map<Integer, String> labels = new TreeMap<>();
  private final Map<Integer, Integer> combat = new HashMap<>();

  static String player(String value) {
    if (value == null) return null;
    String label = value.replace('\u00a0', ' ').strip();
    return valid(label) ? label : null;
  }

  static boolean valid(String value) { return NAME.matcher(value).matches(); }
  boolean empty() { return labels.isEmpty(); }
  String get(int key) { return labels.get(key); }
  int combat(int key) { return combat.getOrDefault(key, 0); }
  void remember(int key, String name) { remember(key, name, 0); }

  void remember(int key, String name, int level) {
    if (key < 0 || key > 65535) return;
    boolean measured = level >= 3 && level <= 126;
    String prior = get(key);
    if (prior == null ? labels.size() >= MAX : !measured || combat.containsKey(key)) return;
    name = player(name);
    if (name == null || prior != null && !name.equals(prior)) return;
    if (prior == null) labels.put(key, name);
    if (measured) combat.put(key, level);
  }

  int uniqueSlot(String name) {
    String player = name == null ? "" : playerKey(name);
    if (player.isEmpty()) return -1;
    int slot = -1;
    for (var entry : labels.entrySet()) {
      if (!player.equals(playerKey(entry.getValue()))) continue;
      if (slot != -1) return -1;
      slot = entry.getKey();
    }
    return slot;
  }

  byte[] combatBlock(byte[] named) throws IOException {
    if (combat.isEmpty() || named[0] != SHARED && named[0] != PRIVATE) return new byte[0];
    var actual = readTable(ByteBuffer.wrap(named)).labels;
    byte[] result = new byte[1 + actual.size()];
    result[0] = (byte)(128 | actual.size());
    int index = 1, total = 0;
    for (var entry : actual.entrySet()) {
      int id = entry.getKey();
      int level = entry.getValue().equals(get(id)) ? combat(id) : 0;
      result[index++] = (byte)level;
      total += level;
    }
    return total > 0 ? result : new byte[0];
  }

  void readCombat(ByteBuffer in) throws IOException {
    if (!in.hasRemaining() || in.get(in.position()) >= 0) return;
    int count = in.get() & 127;
    check(count > 0 && count == labels.size() && in.remaining() >= count, "Unmatched player levels");
    for (int id : labels.keySet()) {
      int level = in.get() & 255;
      if (level == 0) continue;
      check(level >= 3 && level <= 126, "Invalid player combat level");
      combat.put(id, level);
    }
    check(!combat.isEmpty(), "Empty combat levels");
  }

  int bytes() {
    int total = 2;
    for (String value : labels.values()) total += 3 + value.length();
    return total;
  }

  private byte[] wrap(byte[] events, byte type) {
    var out = ByteBuffer.allocate(events.length + bytes()).put(type).put((byte) labels.size());
    labels.forEach((key, name) -> out.putShort(key.shortValue()).put((byte) name.length()).put(name.getBytes(US_ASCII)));
    return out.put(events).array();
  }

  byte[] local(byte[] events) {
    return empty() || events.length + bytes() > LOCAL_LIMIT ? events : wrap(events, PRIVATE);
  }

  static ReplayNames fighters(ReplayClip source) { return fighters(source, pvpFighters(source)); }

  static ReplayNames fighters(ReplayClip source, Map<String, Integer> slots) {
    var selected = new ReplayNames();
    if (!slots.isEmpty()) source.combatants.forEach((key, fighter) -> {
      Integer slot = slots.get(fighter);
      if (slot != null) selected.remember(slot, source.names.get(key), source.names.combat(key));
    });
    return selected;
  }

  private void copyVisible(ReplayClip clip, ReplayNames to) {
    clip.crowd.players(key -> to.remember(key, get(key)));
  }

  byte[] share(byte[] payload, int limit) throws IOException {
    return share(decode(payload), payload, limit);
  }

  byte[] share(ReplayClip projected, byte[] payload, int limit) throws IOException {
    check(projected.publicTrack && validRelayPayload(projected) && baseTrack(payload[0]), "Expected filtered public track");
    var used = new ReplayNames();
    copyVisible(projected, used);
    check(payload.length + used.bytes() <= limit, "Name table exceeds replay budget");
    return used.wrap(payload, SHARED);
  }

  static byte[] withoutNames(byte[] payload) {
    if (payload[0] != SHARED) return payload;
    int start = 2;
    for (int i = 0; i < (payload[1] & 255); i++) start += 3 + (payload[start + 2] & 255);
    return Arrays.copyOfRange(payload, start, payload.length);
  }

  private static ReplayNames readTable(ByteBuffer in) throws IOException {
    boolean shared = in.get() == SHARED;
    int count = in.get() & 255;
    check(shared ? count <= ReplayCrowd.PLAYER_LIMIT && in.limit() <= LOCAL_LIMIT : count > 0 && count <= MAX,
        "Invalid actor count");
    var names = new ReplayNames();
    for (int i = 0; i < count; i++) {
      check(in.remaining() >= 3, "Missing actor");
      int key = in.getShort() & 65535, size = in.get() & 255;
      check(size > 0 && size <= 12 && in.remaining() >= size, "Invalid actor length");
      var name = new String(in.array(), in.position(), size, US_ASCII);
      check(name.equals(player(name)) && names.labels.put(key, name) == null, "Invalid actor label");
      in.position(in.position() + size);
    }
    return names;
  }

  static ReplayClip read(byte[] wire) throws IOException { return read(wire, 0, null); }

  static ReplayClip read(byte[] wire, int start, ReplayPrecision columns) throws IOException {
    var in = ByteBuffer.wrap(wire, start, wire.length - start);
    if (wire[start] != PRIVATE && wire[start] != SHARED) return readEvents(in, columns);
    ReplayNames names = readTable(in);
    check(in.remaining() >= 2 && baseTrack(wire[in.position()]), "Invalid nested replay");
    ReplayClip clip = readEvents(in, columns);
    if (wire[start] == SHARED) {
      check(clip.publicTrack && validRelayPayload(clip), "Invalid shared replay");
      names.copyVisible(clip, clip.sharedNames);
      check(names.labels.equals(clip.sharedNames.labels), "Unmatched actor label");
    } else {
      check(!clip.publicTrack, "Unexpected public track");
      clip.names.labels.putAll(names.labels);
    }
    return clip;
  }
}
