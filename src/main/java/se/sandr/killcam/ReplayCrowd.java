package se.sandr.killcam;

import java.util.ArrayList;
import java.util.List;
import se.sandr.killcam.KillCamRuntime.ActorData;

/** Additional actors observed in the game client. Player tracks have no account identifiers. */
final class ReplayCrowd {
  static final int NPC_LIMIT = 10;
  static final int PLAYER_LIMIT = 10;
  static final int ACTOR_LIMIT = NPC_LIMIT + PLAYER_LIMIT;
  static final int SAMPLE_MS = 100;
  static final int MAX_SNAPSHOTS = ReplayClip.LENGTH / SAMPLE_MS + ReplayClip.MAX_SCENE_CHANGES + 2;
  static final int MAX_SHOTS = 350;

  final List<Frame> frames = new ArrayList<>();
  final List<Shot> shots = new ArrayList<>();

  boolean empty() { return frames.isEmpty() && shots.isEmpty(); }

  static final class Observation {
    final int key, npc;
    final CacheRequest.Look look;
    final ActorData actor;
    final String combatant;

    Observation(int key, int npc, CacheRequest.Look look, ActorData actor) {
      this(key, npc, look, actor, null);
    }

    Observation(int key, int npc, CacheRequest.Look look, ActorData actor, String combatant) {
      this.key = key;
      this.npc = npc;
      this.look = look;
      this.actor = actor;
      this.combatant = combatant;
    }
  }

  static final class Member {
    final int key, model;
    final ActorData actor;

    Member(int key, int model, ActorData actor) {
      this.key = key;
      this.model = model;
      this.actor = actor;
    }

    Member matching(Frame next) {
      for (Member member : next.members)
        if (member.key == key) return member;
      return null;
    }
  }

  static final class Frame {
    final int time;
    final Member[] members;

    Frame(int time, Member[] members) {
      this.time = time;
      this.members = members;
    }
  }

  static final class Shot {
    final int time, effect, delay, duration, fromX, fromY, toX, toY;
    final String combatant;

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY) {
      this(time, effect, delay, duration, fromX, fromY, toX, toY, null);
    }

    final boolean npcShot;

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY, String combatant) {
      this(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, false);
    }

    Shot(int time, int effect, int delay, int duration, int fromX, int fromY, int toX, int toY,
        String combatant, boolean npcShot) {
      this.time = time;
      this.effect = effect;
      this.delay = delay;
      this.duration = duration;
      this.fromX = fromX;
      this.fromY = fromY;
      this.toX = toX;
      this.toY = toY;
      this.npcShot = npcShot;
      this.combatant = combatant;
    }

    Shot at(int time) { return new Shot(time, effect, delay, duration, fromX, fromY, toX, toY, combatant, npcShot); }
  }

  int frameAt(int time) {
    int lo = 0, hi = frames.size();
    while (lo < hi) {
      int mid = (lo + hi) / 2;
      if (frames.get(mid).time <= time) lo = mid + 1;
      else hi = mid;
    }
    return lo - 1;
  }
}
