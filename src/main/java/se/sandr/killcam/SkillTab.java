package se.sandr.killcam;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import net.runelite.api.Client;
import net.runelite.api.Skill;
import net.runelite.api.gameval.SpriteID.Staticons;
import net.runelite.api.gameval.SpriteID.Staticons2;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.ui.FontManager;

final class SkillTab {
  private static final Skill[] ORDER = {
      Skill.ATTACK, Skill.HITPOINTS, Skill.MINING, Skill.STRENGTH, Skill.AGILITY, Skill.SMITHING,
      Skill.DEFENCE, Skill.HERBLORE, Skill.FISHING, Skill.RANGED, Skill.THIEVING, Skill.COOKING,
      Skill.PRAYER, Skill.CRAFTING, Skill.FIREMAKING, Skill.MAGIC, Skill.FLETCHING, Skill.WOODCUTTING,
      Skill.RUNECRAFT, Skill.SLAYER, Skill.FARMING, Skill.CONSTRUCTION, Skill.HUNTER, Skill.SAILING
  };
  static Skill at(int index) { return ORDER[index]; }

  private static final int[] ICONS = {
      Staticons.ATTACK, Staticons.HITPOINTS, Staticons.MINING, Staticons.STRENGTH, Staticons.AGILITY, Staticons.SMITHING,
      Staticons.DEFENCE, Staticons.HERBLORE, Staticons.FISHING, Staticons.RANGED, Staticons.THIEVING, Staticons.COOKING,
      Staticons.PRAYER, Staticons.CRAFTING, Staticons.FIREMAKING, Staticons.MAGIC, Staticons.FLETCHING, Staticons.WOODCUTTING,
      Staticons2.RUNECRAFT, Staticons2.SLAYER, Staticons2.FARMING, Staticons2.CONSTRUCTION, Staticons2.HUNTER, Staticons2.SAILING
  };
  static ReplayLevels.State capture(Client c, ReplayLevels.State previous, boolean death) {
    byte[] values = previous == null ? new byte[48] : previous.levels;
    int total = c.getTotalLevel();
    if (total <= 0 || total > 3000) return previous;
    for (int i=0; i<ORDER.length; i++) {
      int base = c.getRealSkillLevel(ORDER[i]);
      int current = death && ORDER[i] == Skill.HITPOINTS ? 0 : c.getBoostedSkillLevel(ORDER[i]);
      if (base < 1 || base > 99 || current < 0 || current > 255) return previous;
      if (base == values[2*i] && current == (values[2*i+1]&255)) continue;
      if (previous != null && values == previous.levels) values = values.clone();
      values[2*i] = (byte)base;
      values[2*i+1] = (byte)current;
    }
    return previous != null && values == previous.levels && total == previous.total
        ? previous : new ReplayLevels.State(values,total);
  }

  private final BufferedImage[] icons = new BufferedImage[24];
  private int loaded;
  private ReplayLevels.State drawn;
  private BufferedImage image;

  boolean load(SpriteManager sprites) {
    for (int n=0; loaded<24 && n<6; n++,loaded++) {
      icons[loaded] = sprites.getSprite(ICONS[loaded],0);
      drawn = null;
    }
    return loaded == 24;
  }

  private static void number(Graphics2D g,String text,int center,int y) {
    int x = center - g.getFontMetrics().stringWidth(text)/2;
    g.setColor(Color.BLACK);
    g.drawString(text,x+1,y+1);
    g.setColor(Color.YELLOW);
    g.drawString(text,x,y);
  }

  /** Cache one native-size panel until a level or a sprite changes. */
  BufferedImage draw(ReplayLevels.State state) {
    if (drawn == state && image != null) return image;
    if (image == null) image = new BufferedImage(196,266,BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g.setFont(FontManager.getRunescapeSmallFont());
    g.setColor(new Color(47,40,33));
    g.fillRect(0,0,196,266);
    for (int i=0;i<24;i++) {
      int x=5+i%3*62, y=5+i/3*30;
      ReplayProfileCard.inset(g,x,y,62,30,ReplayProfileCard.STONE,ReplayProfileCard.LIP,ReplayProfileCard.SHADOW);
      g.setColor(Color.BLACK);
      g.drawLine(x+33,y+25,x+55,y+3);
      if (icons[i]!=null) g.drawImage(icons[i],x+15-icons[i].getWidth()/2,y+15-icons[i].getHeight()/2,null);
      number(g,""+state.current(i),x+36,y+12);
      number(g,""+state.base(i),x+52,y+25);
    }
    g.setColor(Color.BLACK);
    g.fillRect(5,245,186,17);
    number(g,"Total level: "+state.total,98,257);
    g.setColor(ReplayProfileCard.LIP);
    g.drawRect(1,1,193,263);
    g.dispose();
    drawn = state;
    return image;
  }
}
