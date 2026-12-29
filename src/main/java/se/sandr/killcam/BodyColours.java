package se.sandr.killcam;

import net.runelite.api.ModelData;

/** Player design palettes from Creators Kit, licensed in META-INF/THIRD-PARTY-NOTICES.txt. */
final class BodyColours {
  private BodyColours() {}

  private static final short[][] PALETTE;
  static {
    var data = KillCamPlugin.table("body-colours.properties");
    String[] names = {"hair", "torso", "legs", "feet", "skin", "hair.secondary", "torso.secondary"};
    int[] choices = {30, 29, 29, 6, 14, 30, 29};
    PALETTE = new short[names.length][];
    for (int i = 0; i < names.length; i++) {
      var parts = data.getString(names[i]).split(",", -1);
      if (parts.length != choices[i] + 1) throw new IllegalArgumentException("Invalid palette: " + names[i]);
      short[] row = new short[parts.length];
      PALETTE[i] = row;
      for (int j = 0; j < parts.length; j++) row[j] = Short.parseShort(parts[j].trim());
    }
  }

  static void apply(ModelData model, int[] choices) {
    for (int body = 0; body < Math.min(choices.length, 5); body++) {
      int choice = choices[body];
      for (int i = body; i < PALETTE.length; i += 5) {
        short[] row = PALETTE[i];
        if (choice >= 0 && choice < row.length - 1) model.recolor(row[0], row[choice + 1]);
      }
    }
  }
}
