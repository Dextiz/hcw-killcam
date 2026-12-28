package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.runelite.api.gameval.InterfaceID;
import org.junit.Test;

public final class PovArchitectureTest {
  @Test
  public void existingProtocolPrefixesRemainReadableAndRoundTripExactly() throws Exception {
    byte[] base = {1, 4, 9};
    PovTrack tape = new PovTrack();
    tape.rows(CAM).add(new Row(0, PovFixedTest.eye()));
    int[] channels = {MINIMAP, LAYOUT, SOUND, PROJECTILE, DRAG};
    int[][] samples = {{0, 1024}, PovResizableTest.geometry(InterfaceID.TOPLEVEL_PRE_EOC, 765, 503, 0),
        {1, 0, 0, -1}, {1, 6, 0, 5, 0, 0, 0, 2047}, {4, 995, -20, 18}};
    for (int version = 0; version < 6; version++) {
      if (version > 0) tape.rows(channels[version - 1]).add(new Row(0, samples[version - 1]));
      byte[] bytes = tape.encode(base);
      assertEquals(MAGIC + version, ByteBuffer.wrap(bytes).getInt());
      PovTrack read = PovTrack.playable(bytes, base);
      assertEquals(Math.max(3, version + 1), read.sizes.length);
      assertArrayEquals(bytes, read.encode(base));
      for (int channel = 0; channel < COUNT; channel++)
        assertArrayEquals(tape.at(channel, 0), read.at(channel, 0));
    }
  }

  @Test
  public void inclusiveSchemaBoundsKeepRejectingOnePastEachEdge() throws Exception {
    int[] shot = {65535, 65535, 250, 250, -PovProjectiles.RANGE, PovProjectiles.RANGE, -4096, 2047};
    assertTrue(PovSchema.projectile(shot));
    int[] invalid = shot.clone();
    invalid[PovProjectiles.AGE] = 251;
    assertFalse(PovSchema.projectile(invalid));
    invalid = shot.clone();
    invalid[PovProjectiles.YAW] = 2048;
    assertFalse(PovSchema.projectile(invalid));
    PovSchema.publicRow(CLICKS, new int[] {0, 16383, 5});
    assertThrows(IOException.class, () -> PovSchema.publicRow(CLICKS, new int[] {0, 16384, 5}));
    assertThrows(IOException.class, () -> PovSchema.publicRow(CLICKS, new int[] {0, 0, 0}));
    PovSchema.publicRow(POINTER, new int[] {0, 0, 0});
    assertThrows(IOException.class, () -> PovSchema.publicRow(ICONS, new int[] {0, 0, 0, 1, 1, 0}));
    PovSchema.publicRow(ICONS, new int[] {-256, -640, 16384, 190, 60, 65535});
    assertThrows(IOException.class, () -> PovSchema.publicRow(ICONS, new int[] {-257, 0, 0, 1, 1, 0}));
  }

  @Test
  public void captureAndPublicPanelUseOneImmutableAllowlist() throws Exception {
    assertEquals(6, PovSchema.TABS.size());
    for (int tab : PovSchema.TABS) {
      assertTrue(PovSchema.tab(tab));
      PovSchema.publicRow(PANEL, new int[] {tab, 0, 0, 190, 261, 1});
    }
    assertFalse(PovSchema.tab(0));
    PovSchema.publicRow(PANEL, new int[] {0, 0, 0, 0, 0, 0});
    assertFalse(PovSchema.tab(InterfaceID.BANKPIN_KEYPAD));
    assertThrows(IOException.class, () -> PovSchema.publicRow(PANEL,
        new int[] {InterfaceID.BANKPIN_KEYPAD, 0, 0, 190, 261, 1}));
    assertThrows(UnsupportedOperationException.class, () -> PovSchema.TABS.add(0));
  }

  @Test
  public void nativeAndFallbackOrbAndAmountInterpretationsRemainExact() {
    int[] vital = {31, 99, 2, 0, 9910, 300, 1, 0, 0, 1, 0, -1, -1, 0, 0, 0};
    assertArrayEquals(new int[] {31, 2, 99, 30}, java.util.stream.IntStream.range(0, 4)
        .map(i -> PovStatus.value(vital, i)).toArray());
    assertArrayEquals(new int[] {99, 1, 100, 100}, java.util.stream.IntStream.range(0, 4)
        .map(i -> PovStatus.maximum(vital, i)).toArray());
    assertFalse(PovStatus.active(vital, 0));
    assertTrue(PovStatus.active(vital, 1));
    assertTrue(PovStatus.active(vital, 2));
    assertFalse(PovStatus.active(vital, 3));
    assertEquals("99999", PovPaint.amount(99999, 100_000));
    assertEquals("100K", PovPaint.amount(100000, 100_000));
    assertEquals("9999", PovPaint.amount(9999, 10_000));
    assertEquals("10K", PovPaint.amount(10000, 10_000));
    assertEquals("10M", PovPaint.amount(10_000_000, 10_000));
  }

  @Test
  public void nativeSpriteCenteringKeepsTheTwoLegacyRoundingConventions() {
    BufferedImage icon = new BufferedImage(3, 3, BufferedImage.TYPE_INT_ARGB);
    icon.setRGB(0, 0, Color.RED.getRGB());
    BufferedImage frame = new BufferedImage(12, 12, BufferedImage.TYPE_INT_ARGB);
    var g = frame.createGraphics();
    try {
      PovPaint.center(g, icon, 4, 4);
      PovPaint.centerInBox(g, icon, 7, 7, 4, 4);
    } finally { g.dispose(); }
    assertEquals(Color.RED.getRGB(), frame.getRGB(3, 3));
    assertEquals(Color.RED.getRGB(), frame.getRGB(7, 7));
    assertEquals(2, Arrays.stream(frame.getRGB(0, 0, 12, 12, null, 0, 12))
        .filter(p -> p == Color.RED.getRGB()).count());
  }
}
