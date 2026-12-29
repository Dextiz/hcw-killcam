package se.sandr.killcam;

import static se.sandr.killcam.PovPaint.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.client.hiscore.HiscoreSkill;

final class SkillTab {
  static final List<HiscoreSkill> ORDER = Arrays.stream(PovLabels.load("skills", 24))
      .map(HiscoreSkill::valueOf).collect(java.util.stream.Collectors.toUnmodifiableList());
  private static final Skill[] SKILLS = ORDER.stream()
      .map(entry -> Skill.valueOf(entry.name())).toArray(Skill[]::new);

  static ReplayLevels.State capture(Client c, ReplayLevels.State previous, boolean death) {
    byte[] values = previous == null ? new byte[48] : previous.levels;
    int total = c.getTotalLevel();
    if (total <= 0 || total > 3000) return previous;
    for (int i = 0; i < SKILLS.length; i++) {
      Skill skill = SKILLS[i];
      int base = c.getRealSkillLevel(skill);
      int current = death && skill == Skill.HITPOINTS ? 0 : c.getBoostedSkillLevel(skill);
      if (base < 1 || base > 99 || current < 0 || current > 255) return previous;
      int offset = 2 * i;
      if (base == values[offset] && current == (values[offset + 1] & 255)) continue;
      if (previous != null && values == previous.levels) values = values.clone();
      values[offset] = (byte) base;
      values[offset + 1] = (byte) current;
    }
    return previous != null && values == previous.levels && total == previous.total
        ? previous : new ReplayLevels.State(values,total);
  }

  private BufferedImage image;
  ReplayLevels.State drawn;

  BufferedImage draw(ReplayLevels.State state, Map<Integer, BufferedImage> art) {
    if (drawn != null && state.total == drawn.total && Arrays.equals(state.levels, drawn.levels)) return image;
    image = raster(image, 190, 261, BufferedImage.TYPE_INT_ARGB, g -> {
      g.setBackground(new Color(0, true));
      g.clearRect(0, 0, 190, 261);
      noTextAA(g);
      g.setFont(SMALL);
      for (int i = 0; i < ORDER.size(); i++) {
        int x = 1 + i % 3 * 63, y = 1 + i / 3 * 30;
        g.drawImage(art.get(187), x, y, null);
        g.drawImage(art.get(188), x + 31, y, null);
        center(g, art.get(ORDER.get(i).getSpriteId()), x + 15, y + 15);
        centerText(g, "" + state.current(i), x + 37, y + 12, Color.YELLOW);
        centerText(g, "" + state.base(i), x + 53, y + 25, Color.YELLOW);
      }
      for (int x = 36; x <= 144; x += 36) g.drawImage(art.get(191), x, 241, null);
      g.drawImage(art.get(189), 1, 241, null);
      g.drawImage(art.get(190), 153, 241, null);
      centerText(g, "Total level: " + state.total, 95, 255, Color.YELLOW);
    });
    drawn = state;
    return image;
  }
}
