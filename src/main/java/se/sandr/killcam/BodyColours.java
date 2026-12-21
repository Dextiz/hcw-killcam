package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import net.runelite.api.ModelData;

/** Player design palettes from Creators Kit, licensed in META-INF/THIRD-PARTY-NOTICES.txt. */
final class BodyColours {
  private BodyColours() {}

  private static final short[][] PALETTE = load(BodyColours.class.getResourceAsStream("body-colours.properties"));

  static short[][] load(InputStream input) {
    String[] names = {"hair", "torso", "legs", "feet", "skin", "hair.secondary", "torso.secondary"};
    int[] choices = {30, 29, 29, 6, 14, 30, 29};
    short[][] rows = new short[names.length][];
    try (input) {
      if (input == null) throw new IllegalStateException("Missing body-colours.properties");
      Properties data = new Properties();
      data.load(input);
      for (int i = 0; i < names.length; i++) {
        String[] parts = data.getProperty(names[i], "").split(",", -1);
        if (parts.length != choices[i] + 1) throw new IllegalArgumentException("Invalid palette: " + names[i]);
        rows[i] = new short[parts.length];
        for (int j = 0; j < parts.length; j++) rows[i][j] = Short.parseShort(parts[j].trim());
      }
      return rows;
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read body-colours.properties", e);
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
