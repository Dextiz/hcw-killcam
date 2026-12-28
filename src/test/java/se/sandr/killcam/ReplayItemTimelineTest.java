package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.BAG;
import static se.sandr.killcam.PovTrack.GEAR;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import net.runelite.api.gameval.SpriteID;
import org.junit.Test;

public class ReplayItemTimelineTest {
  private static final int EMPTY = 0xff34adcd;
  private static int color(int id, int quantity) {
    return 0xff000000 | id << 8 | quantity;
  }

  private static BufferedImage icon(int rgb) {
    var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
    image.setRGB(2, 2, rgb);
    return image;
  }

  private static void row(ReplayClip clip, int channel, int time, int... slots) {
    int[] data = new int[PovTrack.WIDTHS[channel]];
    for (int i = 0; i < slots.length; i += 3) {
      data[slots[i] * 2] = slots[i + 1];
      data[slots[i] * 2 + 1] = slots[i + 2];
    }
    clip.pov.rows(channel).add(new PovTrack.Row(time, data));
  }

  private static final class Screen {
    final ReplayItemPanel panel;
    final BufferedImage screen = new BufferedImage(800, 500, BufferedImage.TYPE_INT_RGB);
    final List<Long> requests = new ArrayList<>();
    int queued, schedules;

    Screen(ReplayClip clip, int tab) {
      this(new ReplayItemPanel(clip), tab);
    }

    Screen(ReplayItemPanel panel, int tab) {
      this.panel = panel;
      panel.configureIcons(id -> null, () -> {
        assertEquals("duplicate tick request", 0, queued++);
        schedules++;
      });
      panel.select(tab);
    }

    void tick() {
      assertEquals(1, queued);
      int before = requests.size();
      boolean done = panel.loadIcons(id -> icon(id == SpriteID.Miscgraphics.EQUIPMENT_SLOT_TILE
          ? 0xff111111 : EMPTY), (id, count) -> {
            requests.add(PovHud.key(id, count));
            return icon(color(id, count));
          }, 50000);
      assertTrue(requests.size() - before <= 5);
      if (done) queued--;
    }

    int pixel(int time, int x, int y, boolean wait) {
      panel.time = time;
      for (int i = 0; i < 10; i++) {
        var g = screen.createGraphics();
        try {
          panel.paint(g, 5, 50, 800, 490, 750, -1, -1);
        } finally {
          g.dispose();
        }
        if (!wait || queued == 0) return screen.getRGB(panel.panel.x + x, panel.panel.y + y);
        tick();
      }
      throw new AssertionError("Panel did not settle");
    }

    int bag(int time, int slot) {
      return pixel(time, 35 + (slot % 4) * 42, 25 + (slot / 4) * 36, true);
    }

    int worn(int time, int slot) {
      return pixel(time, ReplayItemPanel.X[slot], ReplayItemPanel.Y[slot], true);
    }
  }

  @Test public void consumptionAndQuantityChangesNeverReuseThePreviousSprite() {
    var clip = ReplayPairTest.recording(false);
    clip.items = ReplayItemsTest.recorded().items;
    row(clip, BAG, 0, 0, 385, 1, 27, 995, 42);
    row(clip, BAG, 100, 27, 995, 41);
    row(clip, BAG, 200);
    var screen = new Screen(clip, 1);
    assertEquals(color(385, 1), screen.bag(99, 0));
    assertEquals(color(995, 42), screen.bag(99, 27));
    assertNotEquals(color(995, 42), screen.pixel(100, 161, 241, false));
    assertEquals(2, screen.requests.size());
    assertEquals(color(995, 41), screen.bag(100, 27));
    assertNotEquals(color(385, 1), screen.bag(100, 0));
    assertNotEquals(color(995, 41), screen.bag(200, 27));
    assertEquals(color(995, 42), screen.bag(0, 27));
    assertEquals(color(995, 41), screen.bag(101, 27));
    assertEquals(3, screen.requests.size());
    assertEquals(2, screen.schedules);
    assertEquals(385, clip.items.inventory[0].id);
    assertEquals(42, clip.pov.at(BAG, 99)[55]);
  }

  @Test public void eachSharedPerspectiveHasItsOwnWeaponAndAmmoAtPresentedTime() throws Exception {
    for (boolean pk : new boolean[]{true, false}) {
      var clip = ReplayPairTest.recording(pk);
      int change = pk ? 300 : 700;
      row(clip, GEAR, 0, 4, 1305, 1, 3, 892, 8);
      row(clip, GEAR, change, 4, 4151, 1, 3, 892, 7);
      row(clip, GEAR, 900);
      var packet = RealViewPacket.received(ReplayPairTest.packet(clip));
      ReplayClip replay = ReplayArchiveClient.decodePublic(packet);
      replay.pov = PovTrack.playable(packet.companion, packet.base);
      var screen = new Screen(replay, 2);
      for (int t : new int[]{200, 500, 800, 900, 500, 200}) {
        assertEquals(t >= 900 ? EMPTY : color(t < change ? 1305 : 4151, 1), screen.worn(t, 4));
        assertEquals(t >= 900 ? EMPTY : color(892, t < change ? 8 : 7), screen.worn(t, 3));
        assertEquals(210, screen.panel.panel.height);
      }
      assertEquals(4, screen.requests.size());
    }
  }

  @Test public void missingChannelsRetainSnapshotOrVisibleOnlyFallbackIndependently() {
    var clip = ReplayPairTest.recording(false);
    clip.items = ReplayItemsTest.recorded().items;
    row(clip, BAG, 100, 0, 379, 1);
    var screen = new Screen(clip, 1);
    assertEquals(color(385, 1), screen.bag(99, 0));
    assertEquals(color(379, 1), screen.bag(100, 0));
    screen.panel.select(2);
    assertEquals(color(4151, 1), screen.worn(100, 4));
    screen.panel.select(1);
    assertEquals(color(385, 1), screen.bag(99, 0));

    var legacy = ReplayPairTest.recording(true);
    legacy.items = null;
    row(legacy, GEAR, 100, 10, 2550, 1);
    var partial = new Screen(legacy, 2);
    partial.worn(99, 4);
    assertEquals(226, partial.panel.panel.height);
    assertEquals(color(2550, 1), partial.worn(100, 10));
    assertEquals(210, partial.panel.panel.height);
    partial.worn(0, 4);
    assertEquals(226, partial.panel.panel.height);
    partial.panel.select(1);
    partial.bag(100, 0);
    assertEquals(44, partial.panel.panel.height);
  }

  @Test public void visibleOnlyEquipmentFollowsEachRecordedAppearanceOnSeek() {
    var clip = ReplayPairTest.recording(true);
    clip.items = null;
    int start = clip.frames.get(0).look;
    int offset = net.runelite.api.PlayerComposition.ITEM_OFFSET;
    clip.looks.get(start).slots[3] = offset + 1305;
    var gear = ReplayFixture.sample(0, 243).look;
    gear.slots[3] = offset + 4151;
    int at = clip.frameAt(3000);
    var old = clip.frames.get(at);
    clip.frames.set(at, new ReplayClip.Frame(old.time, clip.looks.size(), old.state));
    clip.looks.add(gear);
    var screen = new Screen(clip, 2);
    assertEquals(color(1305, 1), screen.worn(0, 4));
    assertEquals(color(4151, 1), screen.worn(3000, 4));
    assertEquals(color(1305, 1), screen.worn(0, 4));
    assertEquals(226, screen.panel.panel.height);
  }

  @Test public void pendingLoadsFollowASeekAndNeverApplyIconsToTheWrongSlot() {
    var clip = ReplayPairTest.recording(true);
    row(clip, BAG, 0, 0, 100, 1, 1, 101, 1, 2, 102, 1, 3, 103, 1, 4, 104, 1, 5, 105, 1);
    row(clip, BAG, 200, 0, 101, 1, 1, 100, 1, 5, 106, 1);
    var screen = new Screen(clip, 1);
    screen.tick();
    assertEquals(5, screen.requests.size());
    assertEquals(color(101, 1), screen.pixel(200, 35, 25, false));
    assertEquals(color(100, 1), screen.bag(200, 1));
    assertEquals(color(106, 1), screen.bag(200, 5));
    assertFalse(screen.requests.contains(PovHud.key(105, 1)));
    assertEquals(1, screen.schedules);
    assertEquals(color(105, 1), screen.bag(0, 5));
    assertEquals(7, screen.requests.size());
    assertEquals(2, screen.schedules);
  }

  @Test public void visibleWindowFollowsTheFrameAndCanSeekBackWithoutAnotherLoad() {
    try (var viewer = new ReplayPairPlaybackTest.Viewer()) {
      viewer.size.setSize(1100, 700);
      viewer.window.setReplayArea(85);
      var clip = ReplayPairTest.recording(true);
      row(clip, BAG, 0, 0, 385, 1);
      row(clip, BAG, 400, 0, 379, 1);
      var track = viewer.window.open(9, clip);
      track.profile.minimized = false;
      var screen = new Screen(track.items, 1);
      viewer.paint();
      var raster = new ReplayRaster();
      for (int t : new int[]{200, 400, 200}) {
        raster.header.clear().putInt(9).put((byte)2).put((byte)2).putShort((short)t)
            .putShort((short)42).putShort((short)50);
        viewer.window.frame(raster.header.array(), raster);
        viewer.paint();
        if (screen.queued > 0) screen.tick();
        var image = viewer.paint();
        var bounds = viewer.window.getBounds();
        assertEquals(t, track.items.time);
        assertEquals(color(t < 400 ? 385 : 379, 1), image.getRGB(
            bounds.x + track.items.panel.x + 35, bounds.y + track.items.panel.y + 25));
      }
      assertEquals(2, screen.requests.size());
    }
  }

  @Test public void boundedCacheEvictsOldStacksAndKeepsRecentOnes() {
    var clip = ReplayPairTest.recording(false);
    for (int i = 0; i < 200; i++) row(clip, BAG, i * 50, 0, 995, 200 - i);
    var screen = new Screen(clip, 1);
    for (int i = 0; i < 200; i++) assertEquals(color(995, 200 - i), screen.bag(i * 50, 0));
    assertEquals(color(995, 2), screen.bag(9900, 0));
    assertEquals(200, screen.requests.size());
    assertEquals(color(995, 200), screen.bag(0, 0));
    assertEquals(201, screen.requests.size());
  }

  @Test public void unavailableItemCannotLeaveTheOldSpriteOrBlockLaterTicks() {
    var clip = ReplayPairTest.recording(false);
    row(clip, BAG, 0, 0, 385, 1);
    row(clip, BAG, 100, 0, 379, 1, 1, 995, 42);
    row(clip, BAG, 200, 0, 391, 1);
    var screen = new Screen(clip, 1);
    assertEquals(color(385, 1), screen.bag(0, 0));
    assertNotEquals(color(385, 1), screen.pixel(100, 35, 25, false));
    assertTrue(screen.panel.loadIcons(id -> null, (id, count) -> {
      if (id == 379) throw new IllegalStateException("missing image");
      return icon(color(id, count));
    }, 50000));
    screen.queued--;
    assertNotEquals(color(385, 1), screen.bag(100, 0));
    assertEquals(color(995, 42), screen.bag(100, 1));
    assertEquals(color(391, 1), screen.bag(200, 0));
  }
}
