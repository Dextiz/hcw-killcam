package se.sandr.killcam;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Random;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemManager;

final class PovCursor {
  private static final int[] SWORDS = {
    ItemID.AGS, ItemID.BGS, ItemID.SGS, ItemID.ZGS, ItemID.ANCIENT_GODSWORD
  };
  private static final int[] HATS = {
    ItemID.RED_PARTYHAT,
    ItemID.YELLOW_PARTYHAT,
    ItemID.BLUE_PARTYHAT,
    ItemID.GREEN_PARTYHAT,
    ItemID.PURPLE_PARTYHAT,
    ItemID.WHITE_PARTYHAT,
    ItemID.BLACK_PARTYHAT,
    ItemID.RAINBOW_PARTYHAT,
    ItemID.OSB10_SILVER_PARTYHAT
  };
  private static final String[] ARROW = {
    "#",
    "##",
    "#w#",
    "#ww#",
    "#www#",
    "#wwww#",
    "#wwwww#",
    "#wwwwww#",
    "#wwwwwww#",
    "#wwwwwwww#",
    "#wwwwwwwww#",
    "#wwwwwwwwwl#",
    "#wwwwwwlllll#",
    "#wwwlllssssss#",
    "#wwl#lls######",
    "#wl###ll#",
    "#l## #wls#",
    "###   #ll#",
    "#     #wls#",
    "       #ls#",
    "       #s#",
    "        #"
  };
  private static final String[] TIP = {
    "#", "##", "#w#", "#ww#", "#www#", "#wwww#", "#wwlls#", "#wl####", "#l#", "##"
  };
  private static final Image DEFAULT = new Image(arrow(ARROW, false), arrow(ARROW, true), 0, 0);
  private final int itemId;
  private boolean requested;
  private volatile Image image = DEFAULT;

  PovCursor(int itemId) {
    this.itemId = itemId;
  }

  static int pick(Random random) {
    if (random.nextInt(10) != 0) return 0;
    switch (random.nextInt(4)) {
      case 0:
        return ItemID.DRAGON_SCIMITAR;
      case 1:
        return ItemID.DRAGON_DAGGER_P__;
      case 2:
        return SWORDS[random.nextInt(SWORDS.length)];
      default:
        return HATS[random.nextInt(HATS.length)];
    }
  }

  void load(ItemManager items, int maxId) {
    if (requested || itemId <= 0 || itemId >= maxId || items == null) return;
    requested = true;
    try {
      var sprite = items.getImage(itemId, 1, false);
      if (sprite != null) sprite.onLoaded(() -> prepare(sprite));
    } catch (RuntimeException unavailable) {
    }
  }

  boolean decorated() {
    return image != DEFAULT;
  }

  private static BufferedImage arrow(String[] shape, boolean pressed) {
    BufferedImage result =
        new BufferedImage(shape.length + 2, shape.length + 2, BufferedImage.TYPE_INT_ARGB_PRE);
    int white = pressed ? 0xffffe798 : 0xffffffff;
    int light = pressed ? 0xffffbf46 : 0xffe1e9ef;
    int shade = pressed ? 0xffcf7927 : 0xff98aabc;
    for (int y = 0; y < shape.length; y++) {
      for (int x = 0; x < shape[y].length(); x++) {
        char c = shape[y].charAt(x);
        if (c == ' ') continue;
        result.setRGB(x + 1, y + 2, 0x54000000);
        result.setRGB(x, y, c == '#' ? 0xff121013 : c == 'w' ? white : c == 'l' ? light : shade);
      }
    }
    return result;
  }

  void prepare(BufferedImage sprite) {
    if (itemId == 0 || sprite == null || sprite.getWidth() > 64 || sprite.getHeight() > 64) return;
    boolean hat = false;
    for (int id : HATS) if (id == itemId) hat = true;
    BufferedImage art = new BufferedImage(56, 56, BufferedImage.TYPE_INT_ARGB_PRE);
    Graphics2D g = art.createGraphics();
    try {
      if (hat) {
        g.drawImage(sprite, 2, 1, 28, 25, null);
      } else {
        g.translate(28, 28);
        if (itemId == ItemID.DRAGON_DAGGER_P__) {
          g.setRenderingHint(
              RenderingHints.KEY_INTERPOLATION,
              RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
          g.rotate(Math.toRadians(-73));
        } else {
          g.rotate(-Math.PI / 2);
        }
        g.drawImage(sprite, -sprite.getWidth() / 2, -sprite.getHeight() / 2, null);
      }
    } finally {
      g.dispose();
    }

    int tipX = -1, tipY = -1, nearest = Integer.MAX_VALUE;
    for (int y = 0; y < art.getHeight(); y++) {
      for (int x = 0; x < art.getWidth(); x++) {
        if ((art.getRGB(x, y) >>> 24) < 128) continue;
        if (x + y < nearest) {
          nearest = x + y;
          tipX = x;
          tipY = y;
        }
      }
    }
    if (tipX < 0) return;
    image =
        new Image(
            outline(art, hat, false), outline(art, hat, true), hat ? 0 : tipX, hat ? 0 : tipY);
  }

  private static BufferedImage outline(BufferedImage art, boolean hat, boolean pressed) {
    BufferedImage result =
        new BufferedImage(art.getWidth(), art.getHeight(), BufferedImage.TYPE_INT_ARGB_PRE);
    int edge = pressed ? 0xffffcb58 : 0x69fff5db;
    for (int y = 1; y < art.getHeight() - 1; y++) {
      for (int x = 1; x < art.getWidth() - 1; x++) {
        if ((art.getRGB(x, y) >>> 24) < 128) continue;
        result.setRGB(x - 1, y, edge);
        result.setRGB(x + 1, y, edge);
        result.setRGB(x, y - 1, edge);
        result.setRGB(x, y + 1, edge);
      }
    }
    Graphics2D g = result.createGraphics();
    try {
      g.drawImage(art, 0, 0, null);
      if (hat) g.drawImage(arrow(TIP, pressed), 0, 0, null);
    } finally {
      g.dispose();
    }
    return result;
  }

  void paint(Graphics2D g, int x, int y, boolean pressed) {
    Image skin = image;
    g.drawImage(pressed ? skin.down : skin.up, x - skin.x, y - skin.y, null);
  }

  private static final class Image {
    final BufferedImage up, down;
    final int x, y;

    Image(BufferedImage up, BufferedImage down, int x, int y) {
      this.up = up;
      this.down = down;
      this.x = x;
      this.y = y;
    }
  }
}
