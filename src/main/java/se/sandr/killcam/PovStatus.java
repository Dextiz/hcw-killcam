package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.SpriteID.OrbFiller;
import net.runelite.api.gameval.SpriteID.OrbIcon;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;

final class PovStatus {
  private final int[] art = new int[8];

  static int value(int[] v, int orb) {
    return orb < 2 ? v[orb * 2] : orb == 2 ? v[4] / 100 : v[5] / 10;
  }

  static int maximum(int[] v, int orb) {
    return orb < 2 ? Math.max(1, v[orb * 2 + 1]) : 100;
  }

  static boolean active(int[] v, int orb) {
    return orb > 0 && v[orb == 1 ? 9 : orb + 4] != 0;
  }

  void read(Client c, Buffer out, long t) {
    for (int i = 0; i < art.length; i++)
      art[i] = PovLayout.sprite(c.getWidget(InterfaceID.ORBS, PovLayout.ORB_ART[i]));
    if (art[0] == 0) {
      int poison = c.getVarpValue(VarPlayerID.POISON);
      if (poison > 0)
        art[0] = poison >= 1_000_000 ? OrbFiller.HITPOINTS_VENOM : OrbFiller.HITPOINTS_POISON;
    }
    if (art[5] == 0 && c.getVarbitValue(VarbitID.STAMINA_ACTIVE) > 0)
      art[5] = OrbIcon.RUN_ICON_SLOWED_DEPLETION;
    out.put(STATUS, t, art);
  }
}
