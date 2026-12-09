package se.sandr.killcam;

import java.util.HashSet;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import net.runelite.api.SpritePixels;
import se.sandr.killcam.cache.ConfigType;
import se.sandr.killcam.cache.IndexType;
import se.sandr.killcam.cache.definitions.HitSplatDefinition;
import se.sandr.killcam.cache.definitions.loaders.HitSplatLoader;

/** Copies sprite and font pixels from RuneLite's cache for the replay renderer. */
final class ReplaySprites {
  // HitsplatID and FontID are constants in the RuneLite API source, stripped from runtime jars.
  static final int BLOCK_ME = 12, DAMAGE_ME = 16;
  private static final int PLAIN_11 = 494;
  private final Client client;
  private final ReplayEngine.Assets assets;
  private final Set<Integer> sent = new HashSet<>();

  ReplaySprites(Client client, ReplayEngine.Assets assets) {
    this.client = client;
    this.assets = assets;
  }

  static final class Style {
    int id, cycles, fade, dx, dy, baseline, color, font;
    String format;
    int[] sprites;
  }

  boolean hitsplat(int id, boolean waitForCache) {
    HitSplatDefinition def = resolveHitsplat(id);
    if (def == null) return !waitForCache;
    Style style = new Style();
    style.id = id;
    style.cycles = def.getDisplayCycles();
    style.fade = def.getFadeStartCycle();
    style.dx = def.getScrollToOffsetX();
    style.dy = def.getScrollToOffsetY();
    style.baseline = def.getTextOffsetY();
    style.color = def.getTextColor();
    style.font = def.getFontType() >= 0 ? def.getFontType() : PLAIN_11;
    style.format = def.getStringFormat();
    style.sprites =
        new int[] {
          def.getLeftSprite(),
          def.getLeftSprite2(),
          def.getBackgroundSprite(),
          def.getRightSpriteId()
        };
    IndexDataBase index = client.getIndexSprites();
    boolean ready = true;
    for (int sprite : style.sprites) {
      if (sprite < 0 || sent.contains(sprite)) continue;
      SpritePixels[] images = client.getSprites(index, sprite, 0);
      if (images == null || images.length == 0) ready = false;
      else if (!send(sprite, images[0], 0)) return false;
    }
    SpritePixels[] glyphs = client.getSprites(index, style.font, 0);
    IndexDataBase fonts = client.getIndex(IndexType.FONTS.getNumber());
    byte[] metrics = fonts == null ? null : fonts.loadData(style.font, 0);
    if (glyphs != null) {
      String characters = "0123456789-" + style.format.replace("%1", "");
      for (int c : characters.chars().toArray()) {
        if (c >= glyphs.length || c > 255) continue;
        int key = 0x40000000 | style.font << 8 | c;
        SpritePixels glyph = glyphs[c];
        int advance =
            metrics != null && metrics.length >= 256 ? metrics[c] & 255 : glyph.getWidth() + 1;
        if (!sent.contains(key) && !send(key, glyph, advance)) return false;
      }
    }
    if (waitForCache && (!ready || glyphs == null)) return false;
    org.slf4j.LoggerFactory.getLogger(ReplaySprites.class)
        .info(
            "Replay hitsplat {} with sprite IDs {} (ready={})",
            id,
            java.util.Arrays.toString(style.sprites),
            ready);
    return assets.style(style);
  }

  boolean overhead(int archive, int frame, boolean waitForCache) {
    int key = 0x80000000 | archive << 8 | frame;
    if (sent.contains(key)) return true;
    SpritePixels[] images = client.getSprites(client.getIndexSprites(), archive, 0);
    if (images == null || frame >= images.length || images[frame] == null) return !waitForCache;
    return send(key, images[frame], 0);
  }

  private HitSplatDefinition resolveHitsplat(int id) {
    for (int depth = 0; depth < 8 && id >= 0; depth++) {
      byte[] data = client.getIndexConfig().loadData(ConfigType.HITSPLAT.getId(), id);
      if (data == null) return null;
      HitSplatDefinition def = new HitSplatLoader().load(data);
      int[] variants = def.getMultihitsplats();
      if (variants == null || variants.length == 0) return def;
      int index = -1;
      if (def.getVarbitID() >= 0) index = client.getVarbitValue(def.getVarbitID());
      else if (def.getVarpID() >= 0) index = client.getVarpValue(def.getVarpID());
      id = variants[index >= 0 && index < variants.length - 1 ? index : variants.length - 1];
    }
    return null;
  }

  private boolean send(int id, SpritePixels sprite, int advance) {
    int w = sprite.getWidth(), h = sprite.getHeight();
    if (w < 0 || h < 0 || w > 256 || h > 256 || sprite.getPixels().length != w * h) return true;
    if (!assets.sprite(id, w, h, sprite.getOffsetX(), sprite.getOffsetY(), advance, sprite.getPixels()))
      return false;
    sent.add(id);
    return true;
  }
}
