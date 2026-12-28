package se.sandr.killcam;

import static org.junit.Assert.*;
import org.junit.Test;

public class RenderSharedPathsTest {
  @Test public void sharedSamplerDoesNotReadOutsideAnUnscaledPixel() {
    assertEquals(0x80112233, ReplayScale.Grid.sample(new int[] {0x80112233}, 1, 0, 0, 0));
  }

  @Test public void sharedSamplerPreservesBothPremultipliedAxes() {
    int[] src = {0xffff0000, 0xff0000ff, 0x80008000, 0};
    int expected = ReplayScale.Grid.mix(
        ReplayScale.Grid.mix(src[0], src[1], 64), ReplayScale.Grid.mix(src[2], src[3], 64), 192);
    assertEquals(expected, ReplayScale.Grid.sample(src, 2, 0, 64, 192));
    assertEquals(ReplayScale.Grid.mix(src[1], src[3], 192), ReplayScale.Grid.sample(src, 2, 1, 0, 192));
    assertEquals(ReplayScale.Grid.mix(src[2], src[3], 64), ReplayScale.Grid.sample(src, 2, 2, 64, 0));
  }
  @Test public void clippedHitsShareTheHudBlitWithoutTouchingOtherPixels() {
    int[] src = {0xffff0000, 0xff0000ff, 0x80008000, 0};
    int background = 0x778899;
    int[] full = new int[24], clipped = new int[6];
    java.util.Arrays.fill(full, background);
    java.util.Arrays.fill(clipped, background);
    ReplayScale.Grid grid = new ReplayScale.Grid();
    grid.blit(src, 2, 2, full, 6, 0, 0, 4, 4, 6, 4, true, 180, 0xffffff);
    grid.blit(src, 2, 2, clipped, 3, -1, -1, 4, 4, 3, 2, true, 180, 0xffffff);
    for (int y = 0; y < 2; y++) for (int x = 0; x < 3; x++)
      assertEquals(full[(y + 1) * 6 + x + 1], clipped[y * 3 + x]);
    for (int y = 0; y < 4; y++) for (int x = 4; x < 6; x++)
      assertEquals(background, full[y * 6 + x]);
  }
  @Test public void sharedFlightIndexKeepsBaseAndCrowdOrderingAndIdentity() {
    ReplayClip clip = ReplayFixture.multiPvpClip(243);
    ReplayFlightIndex shots = new ReplayFlightIndex(clip);
    int next = 0;
    for (var frame : clip.frames) {
      var shot = frame.state.shot;
      if (shot == null || shot.id < 0) continue;
      var event = shots.all.get(next++);
      assertSame(frame, event.identity());
      assertEquals(frame.time + shot.delay, event.start);
      assertEquals(shot.duration, event.duration());
      assertEquals(clip.sceneAt(frame.time), event.scene);
      assertEquals(shot.outgoing, event.outgoing());
      assertTrue(shots.effect(shot.id).contains(event));
    }
    for (var shot : clip.crowd.shots) {
      var event = shots.all.get(next++);
      assertSame(shot, event.identity());
      assertEquals(shot.time + shot.delay + shot.duration, event.end());
      assertEquals(clip.sceneAt(shot.time), event.scene);
      assertTrue(shots.effect(shot.effect).contains(event));
    }
    assertEquals(next, shots.all.size());
    assertTrue(shots.effect(-1).isEmpty());
  }
}
