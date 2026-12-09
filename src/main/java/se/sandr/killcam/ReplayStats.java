package se.sandr.killcam;

import java.awt.image.BufferedImage;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;

/** Snapshot of the local player's skill levels at the death event. */
final class ReplayStats {
  final int total;
  final int level;
  final HiscoreSkill skill;

  private ReplayStats(int total, int level, HiscoreSkill skill) {
    this.total = total;
    this.level = level;
    this.skill = skill;
  }

  static ReplayStats capture(Client client) {
    HiscoreSkill best = null;
    int bestLevel = 0, bestXp = -1;
    for (HiscoreSkill entry : HiscoreSkill.values()) {
      if (entry.getType() != HiscoreSkillType.SKILL) continue;
      Skill skill = Skill.valueOf(entry.name());
      int level = client.getRealSkillLevel(skill);
      int xp = client.getSkillExperience(skill);
      if (level > bestLevel || (level == bestLevel && xp > bestXp)) {
        best = entry;
        bestLevel = level;
        bestXp = xp;
      }
    }
    return new ReplayStats(client.getTotalLevel(), bestLevel, best);
  }

  BufferedImage icon(SpriteManager sprites) {
    return skill == null || skill.getSpriteId() < 0 ? null : sprites.getSprite(skill.getSpriteId(), 0);
  }
}
