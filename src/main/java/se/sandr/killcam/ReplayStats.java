package se.sandr.killcam;

import java.awt.image.BufferedImage;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;

/** Skill and boss details for the replay's subject. */
final class ReplayStats {
  final int total, level, kc, rank;
  final HiscoreSkill skill, boss;

  ReplayStats(int total, int level, HiscoreSkill skill, HiscoreSkill boss, int kc, int rank) {
    this.total = total;
    this.level = level;
    this.skill = skill;
    this.boss = boss;
    this.kc = kc;
    this.rank = rank;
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
    return new ReplayStats(client.getTotalLevel(), bestLevel, best, null, 0, 0);
  }

  static BufferedImage icon(SpriteManager sprites, HiscoreSkill entry) {
    return entry == null || entry.getSpriteId() < 0 ? null : sprites.getSprite(entry.getSpriteId(), 0);
  }
}
