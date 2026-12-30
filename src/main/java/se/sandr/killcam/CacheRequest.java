package se.sandr.killcam;

import java.util.Arrays;
import java.util.List;
import net.runelite.api.ColorTextureOverride;
import net.runelite.api.PlayerComposition;
import net.runelite.api.kit.KitType;

final class CacheRequest {
  static final class TerrainMap {
    int x, y;
    int[][] tiles;
    List<ReplayArena.Prop> landmarks = List.of();

    int chunkAt(int worldX, int worldY) {
      int i = (worldX >> 3) - (x >> 3) + 2, j = (worldY >> 3) - (y >> 3) + 2;
      return i < 0 || i >= 5 || j < 0 || j >= 5 ? -1 : i * 5 + j;
    }
  }

  static final class Look {
    int gender, morph;
    int[] slots, colors;
    short[][] dyes, textures;

    static Look from(PlayerComposition composition) {
      var l = new Look();
      l.gender = composition.getGender();
      l.morph = composition.getTransformedNpcId();
      l.slots = composition.getEquipmentIds().clone();
      l.colors = composition.getColors().clone();
      l.dyes = new short[l.slots.length][];
      l.textures = new short[l.slots.length][];
      l.overrides(composition.getColorTextureOverrides(), true);
      return l;
    }

    boolean sameAs(Look other) {
      return gender == other.gender && morph == other.morph
          && Arrays.equals(slots, other.slots) && Arrays.equals(colors, other.colors)
          && Arrays.deepEquals(dyes, other.dyes) && Arrays.deepEquals(textures, other.textures);
    }

    boolean matches(PlayerComposition current) {
      return gender == current.getGender() && morph == current.getTransformedNpcId()
          && Arrays.equals(slots, current.getEquipmentIds()) && Arrays.equals(colors, current.getColors())
          && overrides(current.getColorTextureOverrides(), false);
    }

    private boolean overrides(ColorTextureOverride[] overrides, boolean capture) {
      for (int i = 0; i < slots.length; i++) {
        var override = overrides == null || i >= overrides.length ? null : overrides[i];
        short[] dye = override == null ? null : override.getColorToReplaceWith();
        if (!capture && !Arrays.equals(dyes[i], dye)) return false;
        short[] texture = override == null ? null : override.getTextureToReplaceWith();
        if (capture) {
          if (dye != null) dyes[i] = dye.clone();
          if (texture != null) textures[i] = texture.clone();
        } else if (!Arrays.equals(textures[i], texture)) return false;
      }
      return true;
    }

    Look withHandItems(int left, int right) {
      Look shield = item(this, KitType.SHIELD.getIndex(), left);
      return item(shield, KitType.WEAPON.getIndex(), right);
    }

    Look equipped(int[] gear) {
      if (morph >= 0 || gear == null || gear.length != ReplayItems.WORN.length * 2) return this;
      Look look = this;
      for (int i = 0; i < ReplayItems.WORN.length; i++) {
        int slot = ReplayItems.WORN[i], id = gear[i * 2];
        if (slot > KitType.BOOTS.getIndex() || slot >= slots.length || id > 65535 - PlayerComposition.ITEM_OFFSET) continue;
        if (id > 0) look = item(look, slot, id);
        else if (id == 0 && slots[slot] >= PlayerComposition.ITEM_OFFSET) look = item(look, slot, -2);
      }
      return look;
    }

    private Look item(Look look, int slot, int item) {
      int value = item < 0 ? 0 : PlayerComposition.ITEM_OFFSET + item;
      if (item == -1 || value < 0 || slot >= slots.length || slots[slot] == value) return look;
      if (look == this) {
        look = new Look();
        look.gender = gender;
        look.morph = morph;
        look.colors = colors;
        look.slots = slots.clone();
        look.dyes = dyes.clone();
        look.textures = textures.clone();
      }
      look.slots[slot] = value;
      look.dyes[slot] = null;
      look.textures[slot] = null;
      return look;
    }
  }
}
