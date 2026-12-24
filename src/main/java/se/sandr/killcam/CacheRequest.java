package se.sandr.killcam;

import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import net.runelite.api.ColorTextureOverride;
import net.runelite.api.PlayerComposition;
import net.runelite.api.kit.KitType;

/** Local-only description of the assets to resolve on RuneLite's client thread. */
final class CacheRequest {
  int revision;
  TerrainMap[] maps;
  Look[] looks;
  Pose[] poses;
  int[] hitsplats;
  int[][] overhead_sprites;
  Effect[] effects;
  List<ReplayLoot.Drop> loot = List.of();
  Prop[] props = new Prop[0];

  @AllArgsConstructor
  static final class Prop {
    final int mesh, object, type, sequence, frame;

    Prop(int mesh, int object, int type) { this(mesh, object, type, -1, 0); }
  }

  static final class TerrainMap {
    int x, y;
    int[][] tiles;
    List<ReplayArena.Prop> landmarks = List.of();
  }

  static final class Effect {
    int id, spot, elapsed;
    int frame = -1;

    static Effect observed(int id, int spot, int frame) {
      Effect effect = new Effect();
      effect.id = id;
      effect.spot = spot;
      effect.frame = frame;
      return effect;
    }
  }

  static final class Pose {
    int id, look, npc, seq, frame, elapsed, confirmed, gait, gait_elapsed;
    int movement = -1, movementFrame;
    boolean hold, observed, action;
    int cycles = 1;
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

    // Compare with the live composition in place. Copy only when something has changed.
    boolean matches(PlayerComposition current) {
      if (gender != current.getGender() || morph != current.getTransformedNpcId()
          || !Arrays.equals(slots, current.getEquipmentIds()) || !Arrays.equals(colors, current.getColors()))
        return false;
      ColorTextureOverride[] overrides = current.getColorTextureOverrides();
      for (int i = 0; i < slots.length; i++) {
        var override = overrides == null || i >= overrides.length ? null : overrides[i];
        if (!Arrays.equals(dyes[i], override == null ? null : override.getColorToReplaceWith())
            || !Arrays.equals(textures[i], override == null ? null : override.getTextureToReplaceWith())) return false;
      }
      return true;
    }

    Look withHandItems(int left, int right) {
      int shield = KitType.SHIELD.getIndex(), weapon = KitType.WEAPON.getIndex();
      int shieldValue = handEquipment(left), weaponValue = handEquipment(right);
      boolean replaceShield = shield < slots.length && shieldValue >= 0 && slots[shield] != shieldValue;
      boolean replaceWeapon = weapon < slots.length && weaponValue >= 0 && slots[weapon] != weaponValue;
      if (!replaceShield && !replaceWeapon) return this;
      Look look = new Look();
      look.gender = gender;
      look.morph = morph;
      look.colors = colors;
      look.slots = slots.clone();
      look.dyes = dyes.clone();
      look.textures = textures.clone();
      if (replaceShield) look.replaceHand(shield, shieldValue);
      if (replaceWeapon) look.replaceHand(weapon, weaponValue);
      return look;
    }

    private static int handEquipment(int itemId) {
      // Animation exposes item IDs. The cache's empty-slot override is exposed as -512.
      if (itemId == -1) return -1;
      return itemId < 0 ? 0 : PlayerComposition.ITEM_OFFSET + itemId;
    }

    private void replaceHand(int slot, int encodedItem) {
      slots[slot] = encodedItem;
      dyes[slot] = null;
      textures[slot] = null;
    }
  }
}
