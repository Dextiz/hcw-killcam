package se.sandr.killcam;

import static net.runelite.api.gameval.ItemID.*;
import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.Test;

public final class PovCursorTest {
  @Test
  public void nineOrdinaryRollsAndAllSixteenSpecialItemsAreReachable() {
    for (int first = 1; first < 10; first++) assertEquals(0, roll(first));
    assertEquals(DRAGON_SCIMITAR, roll(0, 0));
    assertEquals(DRAGON_DAGGER_P__, roll(0, 1));
    Set<Integer> swords = new HashSet<>(), hats = new HashSet<>();
    for (int i = 0; i < 5; i++) swords.add(roll(0, 2, i));
    for (int i = 0; i < 9; i++) hats.add(roll(0, 3, i));
    assertEquals(Set.of(AGS, BGS, SGS, ZGS, ANCIENT_GODSWORD), swords);
    assertEquals(
        Set.of(
            RED_PARTYHAT,
            YELLOW_PARTYHAT,
            BLUE_PARTYHAT,
            GREEN_PARTYHAT,
            PURPLE_PARTYHAT,
            WHITE_PARTYHAT,
            BLACK_PARTYHAT,
            RAINBOW_PARTYHAT,
            OSB10_SILVER_PARTYHAT),
        hats);
  }

  private static int roll(int... values) {
    return PovCursor.pick(
        new Random(0) {
          private int i;

          @Override
          public int nextInt(int bound) {
            assertEquals(i == 0 ? 10 : i == 1 ? 4 : values[1] == 2 ? 5 : 9, bound);
            assertTrue(i < values.length && values[i] < bound);
            return values[i++];
          }
        });
  }

  @Test
  public void nativeSpriteIsRotatedAroundItsPaddedTipWithoutMovingTheClick() {
    BufferedImage item = blade();
    for (int id : new int[] {DRAGON_SCIMITAR, AGS, BGS, SGS, ZGS, ANCIENT_GODSWORD}) {
      var cursor = new PovCursor(id);
      cursor.prepare(item);
      assertTrue(cursor.decorated());
      BufferedImage up = paint(cursor, false), down = paint(cursor, true);
      assertEquals(Color.RED.getRGB(), up.getRGB(8, 8));
      assertEquals(Color.RED.getRGB(), down.getRGB(8, 8));
      assertEquals(Color.BLUE.getRGB(), up.getRGB(32, 29));
      assertNotEquals(up.getRGB(7, 8), down.getRGB(7, 8));
      assertEquals(Color.RED.getRGB(), item.getRGB(30, 2));
    }
  }

  @Test
  public void daggerAndPartyhatPointAtTheOriginalPixel() {
    BufferedImage item = new BufferedImage(36, 32, BufferedImage.TYPE_INT_ARGB);
    var g = item.createGraphics();
    g.setColor(Color.GREEN);
    g.fillRect(20, 2, 4, 4);
    g.setColor(Color.RED);
    g.fillRect(7, 24, 5, 5);
    g.dispose();
    var knife = new PovCursor(DRAGON_DAGGER_P__);
    knife.prepare(item);
    var art = paint(knife, false);
    assertEquals(Color.GREEN.getRGB(), art.getRGB(8, 8));
    assertTrue(
        Arrays.stream(art.getRGB(21, 21, 21, 21, null, 0, 21))
            .anyMatch(c -> c == Color.RED.getRGB()));
    var hat = new PovCursor(RAINBOW_PARTYHAT);
    hat.prepare(item);
    assertEquals(paint(new PovCursor(0), false).getRGB(8, 8), paint(hat, false).getRGB(8, 8));
  }

  @Test
  public void unavailableItemStaysAVisibleArrowWithPressedFeedback() {
    var cursor = new PovCursor(DRAGON_SCIMITAR);
    cursor.prepare(null);
    cursor.prepare(new BufferedImage(36, 32, BufferedImage.TYPE_INT_ARGB));
    cursor.prepare(new BufferedImage(65, 65, BufferedImage.TYPE_INT_RGB));
    assertFalse(cursor.decorated());
    var up = paint(cursor, false);
    var down = paint(cursor, true);
    assertEquals(255, up.getRGB(8, 8) >>> 24);
    assertEquals(0, up.getRGB(7, 7));
    assertEquals(Color.WHITE.getRGB(), up.getRGB(10, 14));
    assertNotEquals(up.getRGB(10, 14), down.getRGB(10, 14));
  }

  @Test
  public void fixedAndResizableKeepTheSameTipWhenSeekingAndRespectHiddenPointer() throws Exception {
    for (boolean fixed : new boolean[] {true, false}) {
      var data = new Buffer();
      data.put(CAM, 0, fixed ? PovFixedTest.eye() : PovResizableTest.eye(1200, 820));
      data.put(POINTER, 50, 304, 155, 0);
      data.put(POINTER, 90, 314, 165, 0);
      data.put(POINTER, 135, NONE);
      var tape = data.take(0, 0);
      byte[] base = {1, 2, 3}, before = tape.encode(base);
      var skin = new PovCursor(DRAGON_SCIMITAR);
      var hud = new PovHud(tape, null, "Player", skin);
      int version = hud.assetVersion();
      skin.prepare(blade());
      assertNotEquals(version, hud.assetVersion());
      for (int t : new int[] {70, 140, 50, 70}) {
        int w = fixed ? 765 : 1200, h = fixed ? 503 : 820;
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        if (fixed) hud.composeFixed(image, null, null, t);
        else {
          var g = image.createGraphics();
          hud.paintResizable(g, w, h, t, null, hud.resizeAt(t));
          g.dispose();
        }
        if (t == 140) assertEquals(0, image.getRGB(314, 165));
        else
          assertEquals(Color.RED.getRGB(), image.getRGB(t == 50 ? 304 : 309, t == 50 ? 155 : 160));
      }
      assertArrayEquals(before, tape.encode(base));
    }
  }

  private static BufferedImage blade() {
    BufferedImage sprite = new BufferedImage(36, 32, BufferedImage.TYPE_INT_ARGB);
    sprite.setRGB(30, 2, Color.RED.getRGB());
    sprite.setRGB(9, 26, Color.BLUE.getRGB());
    return sprite;
  }

  private static BufferedImage paint(PovCursor cursor, boolean down) {
    BufferedImage image = new BufferedImage(72, 72, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    cursor.paint(g, 8, 8, down);
    g.dispose();
    return image;
  }
}
