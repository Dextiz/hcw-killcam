package se.sandr.killcam;

import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;

/** Olm's attack targets are NPCs. The visible models and animation frames live on scene objects. */
enum ReplayOlm {
  HEAD(NpcID.OLM_HEAD, "Great Olm"),
  LEFT(NpcID.OLM_HAND_LEFT, "Great Olm (Left claw)"),
  RIGHT(NpcID.OLM_HAND_RIGHT, "Great Olm (Right claw)");

  final int npc;
  final String label;

  ReplayOlm(int npc, String label) {
    this.npc = npc;
    this.label = label;
  }

  static ReplayOlm object(int id) {
    switch (id) {
      case ObjectID.OLM_HEAD_SPAWNING:
      case ObjectID.OLM_HEAD: return HEAD;
      case ObjectID.OLM_HAND_LEFT_SPAWNING:
      case ObjectID.OLM_HAND_LEFT: return LEFT;
      case ObjectID.OLM_HAND_RIGHT_SPAWNING:
      case ObjectID.OLM_HAND_RIGHT: return RIGHT;
      default: return null; // Includes the empty caves on the opposite wall.
    }
  }

  static ReplayOlm target(int id) {
    switch (id) {
      case NpcID.OLM_HEAD_SPAWNING:
      case NpcID.OLM_HEAD: return HEAD;
      case NpcID.OLM_HAND_LEFT_SPAWNING:
      case NpcID.OLM_HAND_LEFT_DYING:
      case NpcID.OLM_HAND_LEFT: return LEFT;
      case NpcID.OLM_HAND_RIGHT_SPAWNING:
      case NpcID.OLM_HAND_RIGHT_DYING:
      case NpcID.OLM_HAND_RIGHT: return RIGHT;
      default: return null;
    }
  }

  static ReplayOlm cave(int id) {
    switch (id) {
      case ObjectID.OLM_HEAD_CAVE: return HEAD;
      case ObjectID.OLM_HAND_LEFT_CAVE: return LEFT;
      case ObjectID.OLM_HAND_RIGHT_CAVE: return RIGHT;
      default: return null;
    }
  }
}
