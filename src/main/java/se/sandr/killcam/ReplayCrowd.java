package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import se.sandr.killcam.KillCamRuntime.ActorData;

/** Additional actors. Public member tracks contain only opaque keys. */
final class ReplayCrowd {
  static final int STANDARD_PER_TYPE = 10;
  static final int NPC_LIMIT = 50;
  static final int PLAYER_LIMIT = 50;
  static final int ACTOR_LIMIT = NPC_LIMIT + PLAYER_LIMIT;
  static final int SAMPLE_MS = 100;
  static final int MAX_SNAPSHOTS = ReplayClip.LENGTH / SAMPLE_MS + ReplayClip.MAX_SCENE_CHANGES + 2;
  static final int LEGACY_SHOTS = 350;
  static final int MAX_SHOTS = 700;

  final List<Frame> frames = new ArrayList<>();
  final List<Shot> shots = new ArrayList<>();

  boolean empty() { return frames.isEmpty() && shots.isEmpty(); }

  // One empty frame ends the previous group. Further empty frames carry no change.
  void addVisibleFrame(int time, List<Member> visible) {
    if (visible.isEmpty() && (frames.isEmpty() || frames.get(frames.size() - 1).members.length == 0)) return;
    frames.add(new Frame(time, visible.toArray(new Member[0])));
  }

  @AllArgsConstructor
  static final class Observation {
    final int key, npc;
    final CacheRequest.Look look;
    final ActorData actor;
    final String combatant;
    final long observedAt;
    final String localLabel;
    final int combatLevel;

    Observation(int key, int npc, CacheRequest.Look look, ActorData actor) {
      this(key, npc, look, actor, null, Long.MIN_VALUE);
    }

    Observation(int key, int npc, CacheRequest.Look look, ActorData actor, String combatant, long observedAt) {
      this(key, npc, look, actor, combatant, observedAt, null, 0);
    }

    boolean foughtBetween(long start, long end) {
      return combatant != null && observedAt >= start && observedAt <= end;
    }
  }

  @AllArgsConstructor
  static final class Member {
    final int key, model;
    final ActorData actor;
  }

  @AllArgsConstructor
  static final class Frame {
    final int time;
    final Member[] members;
  }

  @AllArgsConstructor(access = AccessLevel.PRIVATE)
  static final class Shot {
    static final int TILE = -1, LOCAL = -2;
    final int time, effect, delay, duration, fromX, fromY, toX, toY;
    final String combatant;
    final boolean npcShot;
    final int target;

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY) {
      this(time, effect, delay, duration, fromX, fromY, toX, toY, null);
    }

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY, String combatant) {
      this(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, false);
    }

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY,
        String combatant, boolean npcShot) {
      this(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, npcShot, TILE);
    }

    Shot at(int time) { return new Shot(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, npcShot, target); }

    Shot tracking(int key) {
      return new Shot(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, npcShot, key);
    }
  }

  int frameAt(int time) {
    return ReplayClip.lastAt(frames, time, f -> f.time);
  }

  int playerIndex(int frame, int key) {
    if (frame < 0) return -1;
    Member[] members = frames.get(frame).members;
    for (int i = 0; i < members.length; i++)
      if (members[i].key == key && members[i].model < 0) return i;
    return -1;
  }
}
