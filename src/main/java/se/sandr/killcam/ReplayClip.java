package se.sandr.killcam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
  // Both full-length formats are 14 s. Never infer the marker from HP or duration alone.
  boolean tenFour;
  // Transient auto-save instruction. On disk these remain non-shareable test clips.
  boolean devDeath;
  boolean unconfirmed;
  // v15 has two variants. Only the filtered copy may be accepted by the relay.
  boolean rich, publicTrack;
  // Local provenance only. Decoding bytes never authorizes a lookup.
  boolean fromRelay;
  int availableFrom;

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
  // Used to select the PvP track before encoding. Neither field is written to a replay.
  final Map<Integer, String> combatants = new HashMap<>();
  String killer;

  boolean isOwnRecording() {
    return rich && !publicTrack && !fromRelay && ReplayCodec.eligibleForRelay(this);
  }

  boolean isOwnDeath() {
    return pkVictim == null && isOwnRecording();
  }

  String deceased() { return pkVictim == null ? name : pkVictim; }

  static final class Location {
    final int time, plane, x, y;
    final int[] chunks;

    Location(int time, int plane, int x, int y, int[] chunks) {
      this.time = time;
      this.plane = plane;
      this.x = x;
      this.y = y;
      this.chunks = chunks;
    }
  }

  static final class Frame {
    final int time, look;
    final State state;

    Frame(int time, int look, State state) {
      this.time = time;
      this.look = look;
      this.state = state;
    }
  }

  static final class Overheads {
    final int time;
    final OverheadData icons;

    Overheads(int time, OverheadData icons) {
      this.time = time;
      this.icons = icons;
    }
  }

  int eventTime() { return duration != LENGTH ? 5000 : tenFour ? BEFORE : LEGACY_BEFORE; }

  int frameAt(int time) {
    int lo = 0, hi = frames.size();
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      if (frames.get(mid).time <= time) lo = mid + 1;
      else hi = mid;
    }
    return Math.max(0, lo - 1);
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
