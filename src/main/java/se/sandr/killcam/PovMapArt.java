package se.sandr.killcam;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.IndexedSprite;
import net.runelite.api.SpritePixels;
import se.sandr.killcam.cache.definitions.ObjectDefinition;

final class PovMapArt {
  private static final int MAX_MARKS = 2048, MAX_ART = 128, MAX_EDGE = 64;

  private static final class Mark {
    final BufferedImage image;
    final float x, y;

    Mark(BufferedImage image, double x, double y) {
      this.image = image;
      this.x = (float) x;
      this.y = (float) y;
    }
  }

  private final List<Mark> scenery = new ArrayList<>(), icons = new ArrayList<>();
  private final Map<Integer, BufferedImage> cache = new HashMap<>();
  private int pixels;

  void add(Client client, ObjectDefinition def, double cx, double cy, double x, double y) {
    add(client, def.getMapSceneId(), false, cx, cy);
    add(client, def.getMapIconId(), true, x, y);
  }

  private void add(Client client, int id, boolean upright, double x, double y) {
    if (id < 0 || id >= 65535 || scenery.size() + icons.size() >= MAX_MARKS) return;
    int key = upright ? ~id : id;
    if (!cache.containsKey(key)) {
      if (cache.size() >= MAX_ART || pixels >= 65536) return;
      BufferedImage image = null;
      try {
        if (upright) {
          var config = client.getMapElementConfig(id);
          SpritePixels sprite = config == null ? null : config.getMapIcon(false);
          if (sprite != null && fits(sprite.getWidth(), sprite.getHeight()))
            image = sprite.toBufferedImage();
        } else {
          IndexedSprite[] sprites = client.getMapScene();
          if (sprites != null && id < sprites.length) image = unpack(sprites[id]);
        }
      } catch (RuntimeException | LinkageError unavailable) {
      }
      if (image != null) pixels += image.getWidth() * image.getHeight();
      cache.put(key, image);
    }
    BufferedImage image = cache.get(key);
    if (image != null) (upright ? icons : scenery).add(new Mark(image, x, y));
  }

  private static boolean fits(int w, int h) {
    return w > 0 && h > 0 && w <= MAX_EDGE && h <= MAX_EDGE;
  }

  private static BufferedImage unpack(IndexedSprite sprite) {
    if (sprite == null) return null;
    int w = sprite.getWidth(),
        h = sprite.getHeight(),
        ow = sprite.getOriginalWidth(),
        oh = sprite.getOriginalHeight();
    int ox = sprite.getOffsetX(), oy = sprite.getOffsetY();
    if (!fits(w, h) || !fits(ow, oh) || ox < 0 || oy < 0 || ox > ow - w || oy > oh - h) return null;
    byte[] indices = sprite.getPixels();
    int[] palette = sprite.getPalette();
    if (indices == null || palette == null || indices.length < w * h) return null;
    BufferedImage image = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB);
    for (int i = 0; i < w * h; i++) {
      int index = indices[i] & 255;
      if (index != 0 && index < palette.length)
        image.setRGB(ox + i % w, oy + i / w, palette[index] | 0xff000000);
    }
    return image;
  }

  void terrain(Graphics2D g, int res) {
    for (Mark mark : scenery) {
      int w = mark.image.getWidth(), h = mark.image.getHeight();
      g.drawImage(
          mark.image,
          Math.round(mark.x * res) - w / 2,
          Math.round(mark.y * res) + (h + 1) / 2,
          w,
          -h,
          null);
    }
  }

  void symbols(Graphics2D g, int cx, int cy, float x, float y, double c, double s) {
    for (Mark mark : icons) {
      double dx = mark.x - x, dy = mark.y - y;
      int px = cx + (int) Math.round(c * dx + s * dy), py = cy + (int) Math.round(s * dx - c * dy);
      g.drawImage(
          mark.image, px - mark.image.getWidth() / 2, py - mark.image.getHeight() / 2, null);
    }
  }
}
