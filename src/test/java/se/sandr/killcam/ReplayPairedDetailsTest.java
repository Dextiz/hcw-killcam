package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.ReplayPairTest.packet;
import static se.sandr.killcam.ReplayPairTest.recording;

import java.util.Arrays;
import net.runelite.api.gameval.SpriteID;
import org.junit.Test;

public class ReplayPairedDetailsTest {
  private static final int PRAYER = 0xfe701b, SKULL = 0x7d119d;

  private static ReplayClip shared(boolean pk, int level) throws Exception {
    var c = recording(pk);
    if (level != 0) c.names.remember(25, pk ? "Mega Hard" : "HCW Demo", level);
    byte[] stats = new byte[48];
    Arrays.fill(stats, (byte)50);
    c.levels.observe(0, new ReplayLevels.State(stats, 1200));
    byte[] higher = stats.clone();
    higher[0] = 51;
    c.levels.observe(6400, new ReplayLevels.State(higher, 1201));
    for (var f : c.frames) {
      f.state.actor.x = 3223;
      f.state.actor.y = 3218;
    }
    for (var f : c.crowd.frames) for (var m : f.members) if (m.key == 25) {
      m.actor.x = 3224;
      m.actor.y = 3218;
      m.actor.playerBar = f.time < 6100 ? 21 : -1;
    }
    c.overheads.clear();
    var icons = ReplayFixture.sample(0, 243).overheads;
    icons.player = new int[][]{{SpriteID.HEADICONS_PRAYER, 0}, {SpriteID.HEADICONS_PK, 1}};
    c.overheads.add(new ReplayClip.Overheads(5800, icons));
    c.overheads.add(new ReplayClip.Overheads(6800, ReplayFixture.sample(0, 243).overheads));
    var packet = RealViewPacket.received(packet(c));
    var clip = ReplayArchiveClient.decodePublic(packet);
    clip.pov = PovTrack.playable(packet.companion, packet.base);
    clip.fromRelay = true;
    return clip;
  }

  private static ReplayPair link(ReplayScene view, ReplayClip peer) {
    var pair = new ReplayPair(null, peer, view);
    assertNull(pair.partner(false));
    pair.ready = true;
    return pair;
  }

  private static void icon(ReplayScene s, int archive, int index, int color) {
    int[] pixels = new int[10 * 8];
    Arrays.fill(pixels, color);
    s.sprites.put(0x80000000 | archive << 8 | index, new ReplayDecoration.Sprite(10,8,0,0,0,pixels));
  }

  private static int pixels(ReplayRaster r, int color) {
    int count = 0;
    for (int i = 0; i < r.width * r.height; i++) if ((r.rgb[i] & 0xffffff) == color) count++;
    return count;
  }

  private static String examine(ReplayRaster r, ReplayClip c) {
    boolean[] seen = new boolean[256];
    for (int i = 0; i < r.width * r.height; i++) {
      int id = r.targets.pixels[i] & 255;
      if (id == 0 || seen[id]) continue;
      seen[id] = true;
      var menu = r.targets.menu(i % r.width,i / r.width,r.width,r.height,c.name,126,null);
      if (menu != null) for (var row : menu.rows)
        if ("Mega Hard".equals(row.target.strip())) return row.suffix;
    }
    throw new AssertionError("Missing opponent");
  }

  @Test public void fillsOnlyMissingLevelsAndShowsRecordedIconsWithoutAddingAnHpBar() throws Exception {
    var c = shared(true, 0);
    var view = ReplayOverlayPlacementTest.scene(c);
    var pair = link(view, shared(false, 0));
    icon(pair.scene, SpriteID.HEADICONS_PRAYER, 0, PRAYER);
    icon(pair.scene, SpriteID.HEADICONS_PK, 1, SKULL);
    var r = new ReplayRaster();
    var playback = new ReplayPlayback(c, 0);
    playback.camera = new ReplayPlayback.Camera(0, 252, 2050);
    for (int time : new int[]{5500, 5900, 6500, 7000, 5900}) {
      view.renderPixels(r, 1, time, playback);
      assertEquals("", examine(r,c));
      int green = pixels(r,0xff00), red = pixels(r,0xff0000);
      assertEquals(0, pixels(r, PRAYER) + pixels(r, SKULL));
      view.renderPixels(r, 1, time, playback, pair.partner(false));
      assertEquals(time < 6400 ? "  (level-63)" : "  (level-64)", examine(r,c));
      int shown = time >= 5800 && time < 6800 ? 80 : 0;
      assertEquals(shown, pixels(r, PRAYER));
      assertEquals(shown, pixels(r, SKULL));
      assertEquals(green, pixels(r,0xff00));
      assertEquals(red, pixels(r,0xff0000));
    }
  }

  @Test public void removingAPartnerHidesItsIconsBeforeTheNextRenderedFrame() throws Exception {
    var c = shared(true, 0);
    var other = shared(false, 0);
    var view = ReplayOverlayPlacementTest.scene(c);
    var pair = link(view, other);
    icon(pair.scene, SpriteID.HEADICONS_PRAYER, 0, PRAYER);
    var r = new ReplayRaster();
    var playback = new ReplayPlayback(c, 0);
    playback.camera = new ReplayPlayback.Camera(0, 252, 2050);
    try (var viewer = new ReplayPairPlaybackTest.Viewer()) {
      viewer.size.setSize(1000, 700);
      viewer.window.open(1, c);
      viewer.window.perspective(1, other);
      viewer.paint();
      view.renderPixels(r, 1, 6200, playback, pair.partner(false));
      viewer.window.frame(r.header.array(), r);
      assertTrue(visible(viewer.paint(), PRAYER));
      viewer.window.perspective(1, null);
      assertFalse(visible(viewer.paint(), PRAYER));
      view.renderPixels(r, 1, 6200, playback);
      viewer.window.frame(r.header.array(), r);
      assertFalse(visible(viewer.paint(), PRAYER));
    }
  }

  private static boolean visible(java.awt.image.BufferedImage image, int color) {
    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++)
      if ((image.getRGB(x,y) & 0xffffff) == color) return true;
    return false;
  }

  @Test public void aDirectlyRecordedOpponentLevelHasPriority() throws Exception {
    var c = shared(true, 113);
    var view = ReplayOverlayPlacementTest.scene(c);
    var pair = link(view, shared(false, 0));
    var r = new ReplayRaster();
    var playback = new ReplayPlayback(c, 0);
    playback.camera = new ReplayPlayback.Camera(0, 252, 2050);
    view.renderPixels(r, 1, 6500, playback, pair.partner(false));
    assertEquals("  (level-113)", examine(r,c));
  }

  @Test public void bothRolesRequireExplicitUnambiguousPublicNames() throws Exception {
    var c = shared(true, 0);
    var other = shared(false, 0);
    var view = new ReplayScene(c);
    var pair = link(view, other);
    assertNotNull(pair.partner(true));
    assertNotNull(pair.partner(false));
    assertNotNull(pair.partner(true).member(other, other.crowd.frameAt(6100), 6100));
    assertNotNull(pair.partner(false).member(c, c.crowd.frameAt(6100), 6100));
    for (int test = 0; test < 6; test++) {
      var peer = shared(false, 0);
      if (test == 0) peer.fromRelay = false;
      if (test == 1) peer.publicTrack = false;
      if (test == 2) peer.pkVictim = "Mega Hard";
      if (test == 3) peer.name = "Absent";
      if (test == 4) peer.name = null;
      if (test == 5) c.sharedNames.remember(40, "MEGA_HARD", 126);
      assertNull("invalid peer " + test, link(view, peer).partner(false));
    }
  }

  @Test public void neverReusesPeerDetailsAcrossLoadingRespawnOrStaleSamples() throws Exception {
    var c = shared(true, 0);
    var other = shared(false, 0);
    var partner = link(new ReplayScene(c), other).partner(false);
    int index = c.crowd.frameAt(6100);
    var frame = other.frames.get(other.frameAt(6100)).state;
    assertNotNull(partner.member(c, index, 6100));
    assertNull(partner.member(c, c.crowd.frameAt(5000), 6100));
    frame.visible = false;
    assertNull(partner.member(c, index, 6100));
    frame.visible = true;
    frame.actor.y += 8;
    assertNull(partner.member(c, index, 6100));
    frame.actor.y -= 8;
    other.availableFrom = 6200;
    assertNull(partner.member(c, index, 6100));
    other.availableFrom = 0;
    other.sceneChanges.add(new ReplayClip.Location(6100, 0, 3223, 3218, null));
    assertNull(partner.member(c, index, 6100));
    assertNotNull(partner.member(c, c.crowd.frameAt(6000), 6000));
    other.sceneChanges.clear();
    var row = c.crowd.frames.get(index);
    var m = partner.member(c, index, 6100);
    assertNotNull(m);
    c.crowd.frames.set(index, new ReplayCrowd.Frame(row.time, new ReplayCrowd.Member[]{m, m}));
    assertNull(partner.member(c, index, 6100));
  }
}
