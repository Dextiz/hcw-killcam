package se.sandr.killcam;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.SpritePixels;
import net.runelite.api.gameval.InterfaceID.CombatInterface;
import net.runelite.api.gameval.SpriteID;
import static se.sandr.killcam.PovPaint.*;

final class PovAttack {
  private static final int GREY = SpriteID.MISCGRAPHICS_BUTTONTILE_NW_GREY;
  private static final int RED = SpriteID.MISCGRAPHICS_BUTTONTILE_NW_RED;
  private static final Color ORANGE = new Color(0xff981f);
  static final int SPECIAL_BAR = -1;
  private static final String[] STYLES = {
    "Chop",
    "Hack",
    "Smash",
    "Block",
    "Slash",
    "Stab",
    "Lunge",
    "Pound",
    "Pummel",
    "Spike",
    "Punch",
    "Kick",
    "Swipe",
    "Focus",
    "Bash",
    "Accurate",
    "Rapid",
    "Longrange",
    "Jab",
    "Reap",
    "Impale",
    "Long fuse",
    "Medium fuse",
    "Short fuse",
    "Flick",
    "Lash",
    "Deflect",
    "Scorch",
    "Flare",
    "Blaze",
    "Spell",
    "Poke",
    "Shove",
    "Stomp",
    "Crush",
    "Puncture",
    "Flail",
    "Stake",
    "Fend",
    "Slice",
    "Parry",
    "Hit",
    "Smack",
    "Long range"
  };

  static boolean styleText(int id) {
    return id == CombatInterface._0_TEXT
        || id == CombatInterface._1_TEXT
        || id == CombatInterface._2_TEXT
        || id == CombatInterface._3_TEXT;
  }

  static int captionCode(String text) {
    if (text != null && text.length() <= 20)
      for (int i = 0; i < STYLES.length; i++) if (STYLES[i].equalsIgnoreCase(text)) return -2 - i;
    return 0;
  }

  private static final String[] LEGACY = {
    "Block", "Chop", "Hack", "Smash", "Block", "Slash", "Chop", "Stab", "Lunge", "Pound",
    "Block", "Pummel", "Spike", "Pound", "Punch", "Kick", "Block", "Block", "Swipe", "Focus",
    "Block", "", "Pound", "Pummel", "Stake", "Accurate", "Rapid", "Longrange", "Block", "Chop",
    "Accurate", "Rapid", "Longrange", "Bash", "Pound", "Accurate", "Rapid", "Longrange", "Jab",
        "Reap",
    "Block", "Spike", "Smash", "Impale", "Lunge", "Slash", "Chop", "Block", "Long fuse",
        "Medium fuse",
    "Block", "Jab", "Swipe", "Flick", "Lash", "Short fuse", "Scorch", "Flare", "Blaze"
  };

  static String style(int[] icons, int component, int sprite) {
    for (int i = 0; i < icons.length; i += 6)
      if (icons[i + 5] == component + 1) {
        int index = -2 - icons[i];
        if (index >= 0 && index < STYLES.length) return STYLES[index];
      }
    int index = sprite - SpriteID.Combaticons.AXE_BLOCK;
    return index >= 0 && index < LEGACY.length ? LEGACY[index] : "";
  }

  private final Map<Integer, BufferedImage> art;
  private BufferedImage layer;
  private int[] lastIcons;
  private int lastX, lastY, lastLevel, lastSpecial, lastArt;
  private String lastName;

  static BufferedImage pad(Client client, int id, BufferedImage image) {
    if (image == null) return null;
    boolean style =
        id >= SpriteID.Combaticons.AXE_BLOCK && id <= SpriteID.Combaticons3.SALAMANDER_BLAZE;
    boolean edge = id >= 6800 && id <= 6803;
    if (!(style && (image.getWidth() < 34 || image.getHeight() < 24)
        || edge && (image.getWidth() < 5 || image.getHeight() < 5))) return image;
    try {
      SpritePixels[] set = client.getSprites(client.getIndexSprites(), id, 0);
      if (set == null || set.length == 0 || set[0] == null) return image;
      SpritePixels sprite = set[0];
      int x = sprite.getOffsetX(),
          y = sprite.getOffsetY(),
          w = sprite.getMaxWidth(),
          h = sprite.getMaxHeight();
      if (w > 64
          || h > 64
          || x < 0
          || y < 0
          || image.getWidth() > w - x
          || image.getHeight() > h - y
          || image.getWidth() != sprite.getWidth()
          || image.getHeight() != sprite.getHeight()) return image;
      var padded = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
      Graphics2D g = padded.createGraphics();
      try {
        g.drawImage(image, x, y, null);
      } finally {
        g.dispose();
      }
      return padded;
    } catch (RuntimeException ignored) {
      return image;
    }
  }

  PovAttack(Map<Integer, BufferedImage> art) {
    this.art = art;

    for (int i = 0; i < 9; i++) {
      art.putIfAbsent(GREY + i, null);
      art.putIfAbsent(RED + i, null);
    }
  }

  synchronized void paint(
      Graphics2D g, int[] panel, int[] icons, int[] vitals, String name, int level, int loaded) {
    int x = panel[1], y = panel[2], w = panel[3], h = panel[4];
    int special =
        vitals.length == 16
            ? Math.max(0, Math.min(100, vitals[5] / 10)) + (vitals[7] != 0 ? 128 : 0)
            : -1;
    if (name == null || name.isEmpty()) name = "Combat Options";
    if (layer == null
        || layer.getWidth() != w
        || layer.getHeight() != h
        || icons != lastIcons
        || x != lastX
        || y != lastY
        || level != lastLevel
        || !name.equals(lastName)
        || loaded != lastArt
        || special != lastSpecial) {
      if (layer == null || layer.getWidth() != w || layer.getHeight() != h)
        layer = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
      Graphics2D d = layer.createGraphics();
      try {
        d.setComposite(AlphaComposite.Clear);
        d.fillRect(0, 0, w, h);
        d.setComposite(AlphaComposite.SrcOver);
        pixelHints(d, true);
        draw(d, x, y, w, icons, name, level, special);
      } finally {
        d.dispose();
      }
      lastX = x;
      lastY = y;
      lastLevel = level;
      lastName = name;
      lastIcons = icons;
      lastArt = loaded;
      lastSpecial = special;
    }
    g.drawImage(layer, x, y, null);
  }

  private void draw(
      Graphics2D g, int x, int y, int width, int[] icons, String name, int level, int special) {
    boolean toggle = false;
    for (int i = 0; i < icons.length; i += 6) {
      int id = icons[i];
      if (id < 1) continue;
      int px = icons[i + 1] - x,
          py = icons[i + 2] - y,
          w = icons[i + 3],
          h = icons[i + 4],
          component = icons[i + 5];
      if (px < 0
          || py < 0
          || px >= width
          || py >= layer.getHeight()
          || w < 1
          || w > 190
          || h < 1
          || h > 60) continue;
      if (id == GREY || id == RED) {
        for (int j = i + 6; j < icons.length; j += 6)
          if (icons[j] == id + 8 && icons[j + 5] == component) {
            int bw = icons[j + 1] - x + icons[j + 3] - px,
                bh = icons[j + 2] - y + icons[j + 4] - py;
            if (bw >= 12 && bw <= 190 && bh >= 12 && bh <= 60) {
              button(g, id, px, py, bw, bh);
              if (component == (CombatInterface.RETALIATE_BACK & 65535)) {
                int centre = px + 36 + (bw - 38) / 2;
                label(g, "Auto Retaliate", NORMAL, centre, py + 19, bw - 38);
                label(g, id == RED ? "(On)" : "(Off)", NORMAL, centre, py + 32, bw - 38);
              }
            }
            break;
          }
      } else if (id >= GREY && id <= RED + 8) {
        continue;
      } else if (component == (CombatInterface.SWITCH_BUTTON & 65535)) {
        toggle = true;
        if (id == SpriteID.TRADEBACKING) {
          BufferedImage bg = art.get(id);
          if (bg != null) g.drawImage(bg, px, py, w, h, null);
        } else if (w == 5 || h == 5) tile(g, id, px, py, w, h);
        else icon(g, id, px, py, w, h);
      } else {
        icon(g, id, px, py, w, h);
        if (styleText(CombatInterface.UNIVERSE + component + 1))
          label(g, style(icons, component, id), SMALL, px + w / 2, py + h + 11, 68);
        if (component == (CombatInterface.DEFENSIVE_CONTAINER_GRAPHIC0 & 65535)
            || component == (CombatInterface.NORMAL_CONTAINER_GRAPHIC0 & 65535))
          label(g, "Spell", SMALL, px + w / 2, py + h + 5, 58);
      }
    }
    int mid = toggle ? (width + 21) / 2 : width / 2;
    label(g, name, BOLD, mid, 20, width - (toggle ? 38 : 4));
    if (level > 0) label(g, "Combat Lvl: " + level, SMALL, mid, 36, width - 24);
    if (special >= 0)
      for (int i = 0; i < icons.length; i += 6)
        if (icons[i] == SPECIAL_BAR && icons[i + 5] == (CombatInterface.SP_EMPTY & 65535)) {
          int px = icons[i + 1] - x, py = icons[i + 2] - y, w = icons[i + 3], h = icons[i + 4];
          if (w > 12 && w <= 190 && h >= 8 && h <= 40) special(g, px, py, w, h, special);
        }
  }

  private void button(Graphics2D g, int base, int x, int y, int w, int h) {
    if (art.get(base + 4) == null) {
      g.setColor(new Color(base == RED ? 0x812d22 : 0x544e42));
      g.fill3DRect(x, y, w, h, true);
    }
    for (int k = 0; k < 9; k++) {
      int col = k % 3, row = k / 3;
      tile(
          g,
          base + k,
          x + (col == 0 ? 0 : col == 1 ? 6 : w - 6),
          y + (row == 0 ? 0 : row == 1 ? 6 : h - 6),
          col == 1 ? w - 12 : 6,
          row == 1 ? h - 12 : 6);
    }
  }

  private void tile(Graphics2D g, int id, int x, int y, int w, int h) {
    BufferedImage image = art.get(id);
    if (image == null || w <= 0 || h <= 0) return;
    g.setPaint(new TexturePaint(image, new Rectangle(x, y, image.getWidth(), image.getHeight())));
    g.fillRect(x, y, w, h);
  }

  private void icon(Graphics2D g, int id, int x, int y, int w, int h) {
    centerInBox(g, art.get(id), x, y, w, h);
  }

  private static void label(Graphics2D g, String text, Font font, int cx, int y, int maxWidth) {
    if (text.isEmpty() || maxWidth < 6) return;
    g.setFont(font);
    if (g.getFontMetrics().stringWidth(text) > maxWidth) g.setFont(SMALL);
    FontMetrics metrics = g.getFontMetrics();
    if (metrics.stringWidth(text) > maxWidth) {
      int n = text.length();
      while (n > 0 && metrics.stringWidth(text.substring(0, n) + "...") > maxWidth) n--;
      text = text.substring(0, n) + "...";
    }
    centerText(g, text, cx, y, ORANGE);
  }

  private static void special(Graphics2D g, int x, int y, int w, int h, int state) {
    int percent = state & 127;
    g.setColor(new Color(0x2c2a23));
    g.fillRect(x - 1, y - 1, w + 2, h + 2);
    g.setColor(new Color(0x730606));
    g.fillRect(x, y, w, h);
    g.setColor(new Color(0x397d3b));
    g.fillRect(x, y, w * percent / 100, h);
    g.setColor(state >= 128 ? Color.YELLOW : Color.BLACK);
    g.setFont(SMALL);
    String text = "Special Attack (" + percent + "%)";
    g.drawString(text, x + (w - g.getFontMetrics().stringWidth(text)) / 2, y + h / 2 + 4);
  }
}
