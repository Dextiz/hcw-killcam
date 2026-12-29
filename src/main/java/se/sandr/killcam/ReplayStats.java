package se.sandr.killcam;

import java.awt.image.BufferedImage;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;

@lombok.RequiredArgsConstructor
final class ReplayStats {
  final int total, level;
  final HiscoreSkill skill, boss;
  final int kc, rank;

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

  ReplayStats withRanking(ReplayStats result) {
    if (result == null || result.total != total || result.boss == null || result.kc <= 0 ||
        result.rank <= 0 || result.level != level) return this;
    return new ReplayStats(total, level, skill, result.boss, result.kc, result.rank);
  }

  RecordedProfile snapshot() {
    if (total <= 0 || total > 3000) return null;
    int index = skill != null && level > 0 && level <= 99 ? SkillTab.ORDER.indexOf(skill) : -1;
    boolean ranked = boss != null && boss.getType() == HiscoreSkillType.BOSS && kc > 0 && rank > 0;
    return new RecordedProfile(total, index, index < 0 ? 0 : level, ranked ? boss.name() : null,
        ranked ? kc : 0, ranked ? rank : 0);
  }

  private static HiscoreSkill boss(String name) {
    if (name == null) return null;
    try {
      HiscoreSkill entry = HiscoreSkill.valueOf(name);
      return entry.getType() == HiscoreSkillType.BOSS ? entry : null;
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  static ReplayStats forClip(ReplayClip clip) {
    RecordedProfile p = clip.profile;
    if (p != null) {
      HiscoreSkill skill = p.skill < 0 ? null : SkillTab.ORDER.get(p.skill);
      HiscoreSkill boss = boss(p.boss);
      return new ReplayStats(p.total, skill == null ? 0 : p.level, skill, boss,
          boss == null ? 0 : p.kc, boss == null ? 0 : p.rank);
    }
    ReplayLevels.State state = clip.levels.at(clip.eventTime());
    if (clip.stats != null && (state == null || clip.stats.total == state.total)) return clip.stats;
    if (state != null) {
      int best = 0;
      for (int i = 1; i < ReplayLevels.COUNT; i++) if (state.base(i) > state.base(best)) best = i;
      return new ReplayStats(state.total, state.base(best),
          SkillTab.ORDER.get(best), null, 0, 0);
    }
    return clip.pkVictim == null && clip.archiveTotalLevel > 0
        ? new ReplayStats(clip.archiveTotalLevel, 0, null, null, 0, 0) : null;
  }

  static BufferedImage icon(SpriteManager sprites, HiscoreSkill entry) {
    return entry == null || entry.getSpriteId() < 0 ? null : sprites.getSprite(entry.getSpriteId(), 0);
  }
}
