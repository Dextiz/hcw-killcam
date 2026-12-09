package se.sandr.killcam;

import java.util.Arrays;
import net.runelite.api.ColorTextureOverride;
import net.runelite.api.PlayerComposition;

/** Local-only description of the assets to resolve on RuneLite's client thread. */
final class CacheRequest {
  int revision;
  TerrainMap[] maps;
  Look[] looks;
  Pose[] poses;
  int[] hitsplats;
  int[][] overhead_sprites;
  Effect[] effects;

  static final class TerrainMap {
    int x, y;
    int[][] tiles;
  }

  static final class Effect {
    int id, spot, elapsed;
  }

  static final class Pose {
    int id, look, npc, seq, frame, elapsed, confirmed, gait, gait_elapsed;
    boolean hold;
  }

  static final class Look {
    int gender, morph;
    int[] slots, colors;
    short[][] dyes, textures;

    static Look from(PlayerComposition composition) {
      Look l = new Look();
      l.gender = composition.getGender();
      l.morph = composition.getTransformedNpcId();
      l.slots = composition.getEquipmentIds().clone();
      l.colors = composition.getColors().clone();
      l.dyes = new short[l.slots.length][];
      l.textures = new short[l.slots.length][];
      ColorTextureOverride[] overrides = composition.getColorTextureOverrides();
      if (overrides != null)
        for (int i = 0; i < Math.min(l.slots.length, overrides.length); i++)
          if (overrides[i] != null) {
            short[] dyes = overrides[i].getColorToReplaceWith();
            short[] textures = overrides[i].getTextureToReplaceWith();
            l.dyes[i] = dyes == null ? null : dyes.clone();
            l.textures[i] = textures == null ? null : textures.clone();
          }
      return l;
    }

    boolean sameAs(Look other) {
      return gender == other.gender && morph == other.morph
          && Arrays.equals(slots, other.slots) && Arrays.equals(colors, other.colors)
          && Arrays.deepEquals(dyes, other.dyes) && Arrays.deepEquals(textures, other.textures);
    }
  }
}
