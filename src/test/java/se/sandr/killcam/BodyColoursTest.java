package se.sandr.killcam;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.runelite.api.ModelData;
import org.junit.Test;
import static org.junit.Assert.*;

public class BodyColoursTest {
  private final List<Short> calls = new ArrayList<>();
  private final ModelData model = (ModelData) Proxy.newProxyInstance(
      ModelData.class.getClassLoader(), new Class<?>[] {ModelData.class}, (proxy, method, args) -> {
        assertEquals("recolor", method.getName());
        calls.add((short) args[0]);
        calls.add((short) args[1]);
        return proxy;
      });

  @Test public void allDesignChoicesMatchOriginalCreatorsKitPalettes() {
    // List hashes of every (source, destination) call in the previous hardcoded palettes.
    int[] expected = {590934626, 199291111, -394503448, -756920488, -614484867};
    int[] pairs = {60, 58, 29, 6, 14};
    for (int slot = 0; slot < expected.length; slot++) {
      calls.clear();
      int[] choices = new int[5];
      Arrays.fill(choices, -1);
      for (int n = 0; n <= 30; n++) {
        choices[slot] = n;
        BodyColours.apply(model, choices);
      }
      assertEquals(2 * pairs[slot], calls.size());
      assertEquals("Design slot " + slot, expected[slot], calls.hashCode());
    }
  }

  @Test public void secondaryColourIsAppliedImmediatelyAfterPrimary() {
    BodyColours.apply(model, new int[] {8, 2});
    assertEquals(List.of(6798, -31839, -10304, -31835, 8741, -1506, 9104, 7595),
        calls.stream().map(Short::intValue).collect(java.util.stream.Collectors.toList()));
    calls.clear();
    BodyColours.apply(model, new int[] {-1, 29, 29, 6, Integer.MAX_VALUE, 0});
    assertTrue(calls.isEmpty());
  }

  @Test public void missingTruncatedAndOutOfRangePalettesAreRejected() throws IOException {
    assertThrows(IllegalStateException.class, () -> BodyColours.load(null));
    assertThrows(IllegalArgumentException.class, () -> BodyColours.load(new ByteArrayInputStream(new byte[0])));
    try (var in = BodyColours.class.getResourceAsStream("body-colours.properties")) {
      String data = new String(in.readAllBytes(), StandardCharsets.US_ASCII).replace("6798", "32768");
      assertThrows(NumberFormatException.class, () -> BodyColours.load(
          new ByteArrayInputStream(data.getBytes(StandardCharsets.US_ASCII))));
    }
  }
}
