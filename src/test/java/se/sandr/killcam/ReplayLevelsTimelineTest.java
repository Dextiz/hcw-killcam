package se.sandr.killcam;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;

public class ReplayLevelsTimelineTest {
  private static ReplayLevels.State stats(int hitpoints) {
    byte[] levels = new byte[ReplayLevels.COUNT * 2];
    Arrays.fill(levels, (byte)99);
    levels[1] = (byte)hitpoints;
    return new ReplayLevels.State(levels, 2376);
  }

  @Test public void replacementAndDeduplicationPreserveTimelineBytes() throws Exception {
    var timeline = new ReplayLevels();
    timeline.observe(100, stats(99));
    timeline.observe(200, stats(60));
    timeline.observe(200, stats(99));
    timeline.observe(300, stats(99));
    timeline.observe(400, stats(70));
    timeline.observe(400, stats(50));
    timeline.observe(500, stats(50));
    var expected = new ReplayLevels();
    expected.observe(100, stats(99));
    expected.observe(400, stats(50));
    byte[] encoded = timeline.encode();
    assertArrayEquals(expected.encode(), encoded);
    var decoded = new ReplayLevels();
    decoded.read(ByteBuffer.wrap(encoded), 100, 14000);
    assertNull(decoded.at(99));
    assertEquals(99, decoded.at(399).current(0));
    assertEquals(50, decoded.at(400).current(0));
    assertEquals(50, decoded.at(14000).current(0));
    assertArrayEquals(encoded, decoded.encode());
  }
}
