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

  ReplayStats withRanking(ReplayStats result) {
    // A reset or a stale Hiscores response must never replace levels read from the game.
    if (result == null || result.total != total || result.boss == null || result.kc <= 0 ||
        result.rank <= 0 || result.level != level) return this;
    return new ReplayStats(total, level, skill, result.boss, result.kc, result.rank);
  }

  RecordedProfile snapshot() {
    if (total <= 0 || total > 3000) return null;
    int index = -1;
    if (skill != null && level > 0 && level <= 99) {
      for (int i = 0; i < ReplayLevels.COUNT; i++)
        if (SkillTab.at(i).name().equals(skill.name())) index = i;
    }
    boolean ranked = boss != null && boss.getType() == HiscoreSkillType.BOSS && kc > 0 && rank > 0;
    return new RecordedProfile(total, index, index < 0 ? 0 : level, ranked ? boss.name() : null,
        ranked ? kc : 0, ranked ? rank : 0);
  }

  private static HiscoreSkill resolve(String name, HiscoreSkillType type) {
    if (name == null) return null;
    try {
      HiscoreSkill entry = HiscoreSkill.valueOf(name);
      return entry.getType() == type ? entry : null;
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }

  static ReplayStats forClip(ReplayClip clip) {
    RecordedProfile p = clip.profile;
    if (p != null) {
      HiscoreSkill skill = p.skill < 0 ? null : resolve(SkillTab.at(p.skill).name(), HiscoreSkillType.SKILL);
      HiscoreSkill boss = resolve(p.boss, HiscoreSkillType.BOSS);
      return new ReplayStats(p.total, skill == null ? 0 : p.level, skill, boss,
          boss == null ? 0 : p.kc, boss == null ? 0 : p.rank);
    }
    ReplayLevels.State state = clip.levels.at(clip.eventTime());
    if (clip.stats != null && (state == null || clip.stats.total == state.total)) return clip.stats;
    if (state != null) {
      int best = 0;
      for (int i = 1; i < ReplayLevels.COUNT; i++) if (state.base(i) > state.base(best)) best = i;
      return new ReplayStats(state.total, state.base(best),
          resolve(SkillTab.at(best).name(), HiscoreSkillType.SKILL), null, 0, 0);
    }
    // A PK archive row describes the victim, while the card shows the recorder.
    return clip.pkVictim == null && clip.archiveTotalLevel > 0
        ? new ReplayStats(clip.archiveTotalLevel, 0, null, null, 0, 0) : null;
  }

  static BufferedImage icon(SpriteManager sprites, HiscoreSkill entry) {
    return entry == null || entry.getSpriteId() < 0 ? null : sprites.getSprite(entry.getSpriteId(), 0);
  }
}
