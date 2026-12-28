package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;

public class RealViewPacketTest {
  private static final byte[] BASE = {2, 5, 6, 9};

  static PovTrack view() {
    var ring = new PovTrack.Buffer();
    ring.put(CAM, 0, 0, -2000, 2000, 9801, 2048, 512, 4, 4, 512, 334, 765, 503);
    ring.put(POINTER, 500, 101, 201, 1);
    ring.put(CLICKS, 500, 101, 201, 1);
    ring.put(ACTION, 500, 2, 149, 995, 27, 101, 201);
    ring.put(VITAL, 500, 88, 99, 70, 80, 9000, 500, 1, 1, 0x55ff, 0, 1, -1, -1, 88, 1, 900);
    ring.put(DOTS, 500, 78, 4, 81, 3);
    ring.put(MENU, 500, 20, 30, 128, 52, 4, 2, 149, 995, 2, 0, 0);
    ring.put(OPTIONS, 500, 110, 1, 81, 100, 2, 50, 53);
    ring.put(HOVER, 500, 2, 1, 110, 1, 78, 100);
    ring.put(SOUND, 820, 530, 0, 0, -1);
    return ring.take(0, 0);
  }

  @Test
  public void onlyDisplayDataLeavesTheDevice() throws Exception {
    var original = view();
    var sent = RealViewPacket.encode(BASE, original, ReplayCodec.LIMIT);
    var packet = RealViewPacket.read(sent);
    assertArrayEquals(BASE, packet.base);
    var visible = playable(packet.companion, BASE);
    assertArrayEquals(new int[] {2, 1, 995, 0, 0, 0}, visible.at(ACTION, 500));
    assertEquals(0, visible.total(DOTS));
    assertArrayEquals(new int[] {110, 0, 0, 0, 2, 50, 53}, visible.at(OPTIONS, 500));
    assertArrayEquals(new int[] {2, 1, 110, 0, 0, 0}, visible.at(HOVER, 500));
    assertArrayEquals(new int[] {20, 30, 128, 52, 0, 2, 0, 995, 2, 0, 0}, visible.at(MENU, 500));
    for (int i : new int[] {8, 13, 14, 15}) assertEquals(0, visible.at(VITAL, 500)[i]);
    assertEquals(1, visible.total(CLICKS));
    assertEquals(1, visible.total(SOUND));
    assertEquals(1, original.total(DOTS));
    assertEquals(81, original.at(OPTIONS, 500)[2]);
    assertEquals(27, original.at(ACTION, 500)[3]);
    assertEquals(0x55ff, original.at(VITAL, 500)[8]);
  }

  @Test
  public void malformedExtraCannotBreakTheBaseAndBadBaseIsRejected() throws Exception {
    byte[] packet = RealViewPacket.encode(BASE, view(), ReplayCodec.LIMIT);
    assertTrue(packet.length > BASE.length);
    byte[] bad = packet.clone();
    bad[bad.length - 1] ^= 1;
    var stripped = RealViewPacket.read(bad);
    assertNull(stripped.companion);
    assertArrayEquals(BASE, stripped.base);
    bad[RealViewPacket.PREFIX] ^= 1;
    assertThrows(IOException.class, () -> RealViewPacket.read(bad));
    for (int n : new int[] {-1, 0, 1, packet.length, Integer.MAX_VALUE}) {
      byte[] altered = packet.clone();
      ByteBuffer.wrap(altered).putInt(4, n);
      assertThrows(IOException.class, () -> RealViewPacket.read(altered));
    }
    assertThrows(IOException.class, () -> RealViewPacket.read(new byte[ReplayCodec.LIMIT + 1]));
    assertArrayEquals(BASE, RealViewPacket.encode(BASE, view(), BASE.length + 4));
    assertArrayEquals(BASE, RealViewPacket.encode(BASE, new PovTrack(), ReplayCodec.LIMIT));
    assertSame(BASE, RealViewPacket.read(BASE).base);
  }

  @Test
  public void correctlyChecksummedPrivateCompanionIsNotAPublicTrack() throws Exception {
    var raw = view().encode(BASE);
    var unsafe = RealViewPacket.join(BASE, raw);
    assertNull(RealViewPacket.read(unsafe).companion);
    var valid = RealViewPacket.read(RealViewPacket.encode(BASE, view(), ReplayCodec.LIMIT));
    var other = Arrays.copyOf(BASE, BASE.length + 2);
    assertNull(RealViewPacket.read(RealViewPacket.join(other, valid.companion)).companion);
  }

  @Test
  public void neverForwardImpossibleControls() throws Exception {
    for (int ch : new int[] {CLICKS, POINTER, MENU, ACTION, VITAL, PANEL, ICONS, DEST}) {
      var tape = view();
      int[] fields = new int[ch == ICONS ? 6 : ch == MENU ? 8 : WIDTHS[ch]];
      fields[0] = Integer.MAX_VALUE;
      tape.rows(ch).add(new Row(800, fields));
      var sent = RealViewPacket.encode(BASE, tape, ReplayCodec.LIMIT);
      assertArrayEquals("channel " + ch, BASE, sent);
    }
  }
}
