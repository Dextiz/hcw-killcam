package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.io.IOException;
import org.junit.Test;

public class PovBudgetParityTest {
  private static final byte[] BASE = {2, 5, 6, 9};

  private static byte[] oldBudget(PovTrack source, int budget) throws IOException {
    if (BASE.length + RealViewPacket.PREFIX >= budget) return BASE;
    PovTrack display = RealViewPacket.forDisplay(source);
    int room = budget - RealViewPacket.PREFIX - BASE.length;
    byte[] extra = display.encode(BASE);
    if (extra.length > room && display.sizes.length >= 6)
      extra = display.encode(BASE, true, true, false);
    if (extra.length > room && display.total(PROJECTILE) > 0)
      extra = display.encode(BASE, true, false, false);
    if (extra.length > room && display.total(SOUND) > 0)
      extra = display.encode(BASE, false, false, false);
    return extra.length > room ? BASE : RealViewPacket.join(BASE, extra);
  }

  @Test
  public void everyTightBudgetSelectsTheSameCompleteCompanion() throws Exception {
    var tape = RealViewPacketTest.view();
    for (int i = 0; i < 80; i++) tape.rows(PROJECTILE).add(new Row(800 + i * 20,
        new int[] {1, 530, i, 100, i * 17, -i * 3, 5, 1024}));
    int full = RealViewPacket.encode(BASE, tape, ReplayCodec.LIMIT).length;
    assertTrue(full > BASE.length);
    for (int budget = BASE.length + RealViewPacket.PREFIX; budget <= full + 1; budget++)
      assertArrayEquals("budget " + budget, oldBudget(tape, budget), RealViewPacket.encode(BASE, tape, budget));
  }

  @Test
  public void channelSamplesHaveIndependentStateAcrossRepeatedSeeks() {
    var tape = new PovTrack();
    tape.rows(POINTER).add(new Row(100, new int[] {5, 6, 0}));
    tape.rows(POINTER).add(new Row(200, NONE));
    Sample before = tape.sample(150), after = tape.sample(250), empty = tape.sample(0);
    assertArrayEquals(new int[] {5, 6, 0}, before.at(POINTER));
    assertSame(NONE, after.at(POINTER));
    assertSame(NONE, empty.at(POINTER));
    assertSame(before.row(POINTER).v, before.at(POINTER));
    assertSame(NONE, before.at(HOVER));
  }
  @Test
  public void reusedCaptureScratchCopiesOnlyTheVisiblePrefix() {
    var ring = new Buffer();
    ring.put(CAM, 0, PovFixedTest.eye());
    int[] icons = {115, 10, 20, 30, 30, 1, 999, 999, 999, 999, 999, 999};
    ring.putPrefix(ICONS, 100, icons, 6);
    icons[6] = 123;
    ring.putPrefix(ICONS, 120, icons, 6);
    icons[0] = 116;
    ring.putPrefix(ICONS, 140, icons, 6);
    icons[0] = 999;
    ring.putPrefix(ICONS, 150, icons, 7);
    ring.putPrefix(ICONS, 160, icons, -1);
    ring.putPrefix(ICONS, 180, icons, 0);
    var tape = ring.take(0, 0);
    assertEquals(3, tape.total(ICONS));
    assertArrayEquals(new int[] {115, 10, 20, 30, 30, 1}, tape.at(ICONS, 130));
    assertArrayEquals(new int[] {116, 10, 20, 30, 30, 1}, tape.at(ICONS, 170));
    assertSame(NONE, tape.at(ICONS, 200));
  }

}
