package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import net.runelite.api.gameval.InterfaceID;
import java.util.Arrays;

final class PovLabels {
  private PovLabels() {}

  static final int VERB_COUNT = 110;

  private static final class Book {
    static final String[] PRAYER = load("prayers", 32), SPELL = load("spells", 199);
  }

  static String[] load(String name, int count) {
    // The line number is part of the recording format. Empty spell names reserve unused slots.
    try (var in = PovLabels.class.getResourceAsStream("replay/" + name + ".txt")) {
      if (in == null) throw new IOException(name);
      String[] words = new String(in.readNBytes(8192), StandardCharsets.UTF_8).lines().toArray(String[]::new);
      if (words.length != count) throw new IOException(name);
      return words;
    } catch (IOException missing) {
      throw new IllegalStateException("Invalid replay vocabulary", missing);
    }
  }

  static int[][] positions(String name, int count) {
    return Arrays.stream(load(name, count))
        .map(row -> Arrays.stream(row.split(" ")).mapToInt(Integer::parseInt).toArray())
        .toArray(int[][]::new);
  }

  // One positive game id per line, in the same slot order as the recording.
  static int[] ids(String name, int count) {
    int[] values = Arrays.stream(load(name, count)).mapToInt(Integer::parseInt).toArray();
    for (int id : values) if (id <= 0 || id >= 65536) throw new IllegalStateException(name);
    return values;
  }

  static final int[] OFF = {
    135, 136, 137, 153, 154, 138, 139, 140, 141, 142, 143, 506, 507, 144, 145, 146, 147, 148, 149,
    508, 509, 151, 150, 152, 949, 1426, 1427, 950, 951, 1424, 1425, 8599
  };

  // In the original set, lit prayer sprites precede their dim partners by 20.
  // Expansion sets use an offset of four. The relay has no image resources.
  static int prayer(int sprite) {
    for (int i = 0; i < OFF.length; i++) {
      int dim = OFF[i];
      if (sprite == dim || sprite == dim - (dim <= 154 ? 20 : 4)) return i;
    }
    return -1;
  }

  static int slot(int group, int button, int sprite) {
    if (group == InterfaceID.MAGIC_SPELLBOOK)
      return button >= 5 && button <= 198 && button != 160 ? button : -1;
    return group == InterfaceID.PRAYERBOOK ? prayer(sprite) : -1;
  }

  static String name(int group, int button, int sprite) {
    int index = slot(group, button, sprite);
    return index < 0 ? null : group == InterfaceID.MAGIC_SPELLBOOK ? Book.SPELL[index] : Book.PRAYER[index];
  }

  static boolean rune(int id) {
    return id == 0
        || id >= 554 && id <= 566
        || id >= 4694 && id <= 4699
        || id == 9075
        || id == 21880
        || id == 22201;
  }
}
