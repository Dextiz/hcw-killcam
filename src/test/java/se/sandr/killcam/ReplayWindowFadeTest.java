package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import javax.swing.JPanel;
import org.junit.Test;

public class ReplayWindowFadeTest {
  private static final Color GAME = new Color(0x24649b);
  private final AtomicLong now = new AtomicLong();
  private final Dimension size = new Dimension(765, 503);
  private final ReplayWindow replay = new ReplayWindow(
      () -> size, null, p -> {}, a -> {}, (id, op, a, b) -> {}, now::get);

  static LongSupplier settledClock() {
    var clock = new AtomicLong();
    return () -> clock.getAndAdd(420);
  }

  private BufferedImage render() {
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.setColor(GAME);
    graphics.fillRect(0, 0, size.width, size.height);
    graphics.translate(replay.getBounds().x, replay.getBounds().y);
    Dimension drawn = replay.render(graphics);
    if (drawn != null) replay.getBounds().setSize(drawn);
    graphics.dispose();
    return image;
  }

  private void frame(int id, int t) {
    ByteBuffer frame = ByteBuffer.allocate(12 + ReplayWindow.WIDTH * ReplayWindow.HEIGHT * 3);
    frame.putInt(id).put((byte) 1).put((byte) 2).putShort((short) t).putInt(0);
    while (frame.hasRemaining()) frame.put((byte) 0).put((byte) 255).put((byte) 0);
    PackedFrames.display(replay, frame.array());
  }

  private void revealControls() {
    Rectangle r = replay.getBounds();
    replay.mouseMoved(new MouseEvent(new JPanel(), MouseEvent.MOUSE_MOVED, 0, 0,
        r.x + r.width / 2, r.y + r.height / 2, 0, false, 0));
  }

  private static int[] pixels(BufferedImage image) {
    return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
  }

  @Test public void viewedRequiresAPaintedFrameAfterTheIntro() {
    var ids = new java.util.ArrayList<java.util.UUID>();
    replay.onViewed(ids::add);
    var clip = ReplayFixture.clip(243);
    clip.playedId = java.util.UUID.randomUUID();
    replay.open(1, clip);
    render();
    frame(1, 0);
    now.set(419);
    render();
    replay.end();
    assertTrue(ids.isEmpty());
    replay.open(2, clip);
    render();
    now.set(900);
    render();
    frame(2, 0);
    assertTrue(ids.isEmpty());
    render();
    frame(2, 800);
    render();
    assertEquals(java.util.List.of(clip.playedId), ids);
  }

  @Test public void demoViewedIdsAreStableAcrossLoadsAndDistinct() throws Exception {
    var ids = new java.util.HashSet<java.util.UUID>();
    for (var demo : ReplayDemo.values()) {
      assertTrue(ids.add(demo.id()));
      assertEquals(demo.id(), demo.load(243).playedId);
      assertEquals(demo.id(), demo.load(244).playedId);
    }
  }

  @Test public void crtRevealsFromCenterAndSettlesWithoutChangingFrames() {
    replay.open(1, ReplayFixture.clip(243));
    now.set(5000);
    render();
    frame(1, 1000);
    revealControls();
    assertTrue(java.util.Arrays.stream(pixels(render())).allMatch(pixel -> (pixel & 0xffffff) == (GAME.getRGB() & 0xffffff)));
    now.set(5070);
    BufferedImage opening = render();
    Rectangle r = replay.getBounds();
    int cx = r.x + r.width / 2, cy = r.y + r.height / 2;
    assertEquals(GAME.getRGB(), opening.getRGB(cx, r.y + 1));
    int center = opening.getRGB(cx, cy);
    assertNotEquals(GAME.getRGB(), center);
    assertEquals(center >> 16 & 255, center >> 8 & 255);
    assertEquals(center >> 8 & 255, center & 255);
    now.set(5210);
    BufferedImage halfway = render();
    assertNotEquals(GAME.getRGB(), halfway.getRGB(cx, r.y + 1));
    now.set(5419);
    render();
    now.set(5420);
    BufferedImage finalImage = render();
    assertEquals(Color.GREEN.getRGB(), finalImage.getRGB(cx, cy));
    now.set(5500);
    assertArrayEquals(pixels(finalImage), pixels(render()));
  }
  @Test public void cameraNotificationDoesNotFadeAndNewWindowDoes() {
    var inbox = new ReplayInbox();
    var camera = new ReplayCamera(inbox, id -> {}, new Point(30, 60), p -> {});
    replay.camera(camera, true);
    inbox.offer(Replay12Test.entry(1, 1));
    replay.open(1, ReplayFixture.clip(243));
    BufferedImage start = render();
    assertNotEquals(GAME.getRGB(), start.getRGB(46, 76));
    now.set(420);
    render();
    replay.end();
    assertNotEquals(GAME.getRGB(), render().getRGB(46, 76));
    replay.open(2, ReplayFixture.clip(243));
    render();
    frame(2, 900);
    Rectangle r = replay.getBounds();
    assertEquals(GAME.getRGB(), render().getRGB(r.x + r.width / 2, r.y + r.height / 2));
  }

  @Test public void wrappedKillCountAndRankStaySeparatedInsideTheHoverRow() {
    var stats = new ReplayStats(1920, 87, null, null, 999, 9999);
    for (double scale : new double[]{.626, .65, .879, .882}) {
      var card = new ReplayProfileCard("Sample", stats, "1B");
      card.layout(0, 0, scale);
      var image = new BufferedImage(card.area.width, card.area.height, BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      try { card.paint(g, scale, false); } finally { g.dispose(); }
      boolean previous = false;
      int lines = 0;
      for (int y = (int)Math.round(42*scale); y < Math.round(72*scale); y++) {
        boolean ink = false;
        for (int x = 0; x < image.getWidth(); x++) {
          if (image.getRGB(x,y) != ReplayProfileCard.YELLOW.getRGB()) continue;
          assertEquals("scale " + scale, "Highest KC", card.hintAt(x,y));
          ink = true;
        }
        if (ink && !previous) lines++;
        previous = ink;
      }
      assertEquals("scale " + scale, 2, lines);
    }
  }

  @Test public void profileHintsFollowTheVisibleRowsAndLeaveTheUnderlyingReplayAlone() {
    var track = replay.open(1, ReplayFixture.clip(243));
    var card = track.profile;
    replay.setReplayArea(100);
    render();
    frame(1, 2000);
    now.set(5000);
    render();
    var canvas = new JPanel();
    var r = replay.getBounds();
    int x = card.area.x + card.area.width / 2;
    int y = card.area.y + card.area.height / 2;
    replay.mouseMoved(new MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 1, 0,
        r.x + r.width / 2, r.y + r.height / 2, 0, false));
    var before = render();
    replay.mouseMoved(new MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 2, 0, r.x + x, r.y + y, 0, false));
    var during = render();
    assertFalse(java.util.Arrays.equals(pixels(before), pixels(during)));
    for (var tab : new Rectangle[]{track.items.bag, track.items.worn, track.items.stats}) {
      assertFalse(tab.isEmpty());
      assertArrayEquals(before.getRGB(r.x + tab.x, r.y + tab.y, tab.width, tab.height, null, 0, tab.width),
          during.getRGB(r.x + tab.x, r.y + tab.y, tab.width, tab.height, null, 0, tab.width));
    }
    assertEquals("Highest KC", card.hintAt(x, y));
    replay.mouseMoved(new MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 3, 0,
        r.x + r.width / 2, r.y + r.height / 2, 0, false));
    assertArrayEquals(pixels(before), pixels(render()));
    card.minimized = true;
    render();
    assertNull(card.hintAt(x, y));
  }

  @Test public void onlyVisibleMetricRowsHaveTooltipsAcrossReplayScales() {
    var card = new ReplayProfileCard("Pilot", null, "-");
    for (double scale : new double[]{.55, .65, .85, 1, 1.10}) {
      card.layout(8, 41, scale);
      for (int x : new int[]{20, 91}) {
        int px = card.area.x + (int)Math.round(x * scale);
        assertEquals("Highest Stat", card.hintAt(px, card.area.y + (int)Math.round(32 * scale)));
        assertEquals("Highest KC", card.hintAt(px, card.area.y + (int)Math.round(57 * scale)));
        assertEquals("Bank Value", card.hintAt(px, card.area.y + (int)Math.round(83 * scale)));
        assertNull(card.hintAt(px, card.area.y + (int)Math.round(104 * scale)));
      }
      assertNull(card.hintAt(card.toggle.x, card.toggle.y));
      assertNull(card.hintAt(7, 64));
    }
    card.layout(8, 41, .5);
    assertNull(card.hintAt(25, 71));
  }

  @Test public void fadeDoesNotRestartOnViewChangeOrFrameSeek() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    replay.open(1, clip);
    render();
    now.set(420);
    replay.setReplayStyle(KillCamConfig.ReplayStyle.REPLAY_3D_ONLY);
    frame(1, 1234);
    BufferedImage first = render();
    Rectangle r = replay.getBounds();
    assertEquals(Color.GREEN.getRGB(), first.getRGB(r.x + r.width / 2, r.y + r.height / 2));
    replay.setReplayStyle(KillCamConfig.ReplayStyle.BOTH);
    frame(1, 9300);
    assertEquals(Color.GREEN.getRGB(), render().getRGB(r.x + r.width / 2, r.y + r.height / 2));
    replay.end();
    assertEquals(0, replay.replayWidth());
  }

  @Test public void oversizedWindowUsesBoundedBufferAndReleasesItAfterFade() throws Exception {
    size.setSize(2300, 1300);
    var clip = ReplayFixture.clip(243);
    var track = new PovTrack.Buffer();
    track.put(PovTrack.CAM, 0, PovResizableTest.eye(size.width, size.height));
    clip.pov = track.take(0, 0);
    replay.setReplayArea(100);
    replay.open(1, clip);
    render();
    var raster = new ReplayRaster(clip.pov, true);
    raster.sizeFor(clip.pov.at(PovTrack.CAM, 0));
    raster.header.clear().putInt(1).put((byte) 5).put((byte) 2).putShort((short) 1000).putInt(0);
    replay.frame(raster.header.array(), raster);
    revealControls();
    now.set(90);
    render();
    Field buffer = ReplayWindow.class.getDeclaredField("openingImage");
    buffer.setAccessible(true);
    BufferedImage image = (BufferedImage) buffer.get(replay);
    assertNotNull(image);
    Field noise = ReplayWindow.class.getDeclaredField("crtNoise");
    noise.setAccessible(true);
    assertNotNull(noise.get(replay));
    assertTrue((long) image.getWidth() * image.getHeight() <= ReplayScale.MAX_PIXELS);
    now.set(420);
    render();
    assertNull(buffer.get(replay));
    assertNull(noise.get(replay));
    replay.end();
    assertEquals(0, replay.replayWidth());
  }
}
