package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import net.runelite.client.ui.overlay.OverlayLayer;
import org.junit.Test;

public class ReplayOverlayTest {
  private final JPanel canvas = new JPanel();
  private final Dimension size = new Dimension(765, 503);
  private final List<Character> commands = new ArrayList<>();
  private final List<Point> locations = new ArrayList<>();
  private final List<Integer> sizes = new ArrayList<>();
  private final ReplayWindow replay = new ReplayWindow(() -> size, null, locations::add, sizes::add,
      (id, command, a, b) -> commands.add(command));

  @Test public void paintsIntoTheGameFrameAndFollowsTheCanvas() {
    replay.setFixed(true);
    open();
    replay.frame(FrameFixture.raster(frame()));
    assertEquals(OverlayLayer.ALWAYS_ON_TOP, replay.getLayer());
    BufferedImage game = render();
    Rectangle fixed = new Rectangle(replay.getBounds());
    assertTrue(fixed.width <= ReplayWindow.WIDTH / 2);
    assertTrue(fixed.width * fixed.height <= size.width * size.height / 5);
    assertEquals(Color.GREEN.getRGB(), game.getRGB(fixed.x + fixed.width / 2, fixed.y + fixed.height / 2));

    replay.setFixed(false);
    size.setSize(950, 650);
    game = render();
    Rectangle resized = replay.getBounds();
    assertTrue(resized.width > fixed.width);
    assertTrue(new Rectangle(size).contains(resized));
    assertEquals(Color.GREEN.getRGB(), game.getRGB(resized.x + resized.width / 2, resized.y + resized.height / 2));
    assertEquals(Color.BLACK.getRGB(), game.getRGB(0, 0));
  }

  @Test public void successiveFramesResizePauseAndCloseWithoutStalePixels() {
    open();
    render();
    byte[] data = frame();
    // A repeating, non-uniform pattern catches swapped channels and interpolation changes.
    for (int pass = 0; pass < 4; pass++) {
      for (int i = 12; i < data.length; i++) data[i] = (byte) (i * 13 + pass * 51);
      replay.frame(FrameFixture.raster(data));
      if (pass == 2) size.setSize(928, 655);
      BufferedImage actual = render();
      Rectangle r = replay.getBounds();
      BufferedImage raw = new BufferedImage(ReplayWindow.WIDTH, ReplayWindow.HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
      byte[] src = ((java.awt.image.DataBufferByte) raw.getRaster().getDataBuffer()).getData();
      System.arraycopy(data, 12, src, 0, src.length);
      BufferedImage expected = new BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_RGB);
      var g = expected.createGraphics();
      g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
          java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.drawImage(raw, 2, 2, r.width - 4, r.height - 4, null);
      g.dispose();
      for (int y = 44; y < r.height - 16; y += 3)
        for (int x = r.width / 2; x < r.width - 10; x += 3)
          assertEquals(expected.getRGB(x, y), actual.getRGB(r.x + x, r.y + y));
    }
    replay.end();
    replay.frame(FrameFixture.raster(data));
    assertEquals(Color.BLACK.getRGB(), render().getRGB(size.width / 2, 20));
    replay.open(2, ReplayFixture.clip(243));
    replay.frame(FrameFixture.raster(data));
    BufferedImage game = render();
    Rectangle r = replay.getBounds();
    assertEquals(Color.BLACK.getRGB(), game.getRGB(r.x + r.width / 2, r.y + r.height / 2));
  }

  @Test public void capturesOnlyGesturesThatStartInsideTheReplay() {
    open();
    render();
    Rectangle bounds = replay.getBounds();
    Point center = new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
    Point outside = new Point(2, 2);

    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, outside, 1, 0)).isConsumed());
    assertFalse(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, center, 0, 0)).isConsumed());
    assertFalse(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, center, 1, 0)).isConsumed());

    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, center, 1, 0)).isConsumed());
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, outside, 0, InputEvent.SHIFT_DOWN_MASK)).isConsumed());
    assertEquals(List.of('m'), commands);
    replay.end();
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, outside, 1, 0)).isConsumed());
    assertTrue(replay.mouseClicked(event(MouseEvent.MOUSE_CLICKED, outside, 1, 0)).isConsumed());
    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, outside, 1, 0)).isConsumed());
  }

  @Test public void reusesPlaybackCommandsAndSavesOverlayPlacement() {
    open();
    render();
    Rectangle initial = new Rectangle(replay.getBounds());
    Point play = new Point(initial.x + 22, initial.y + initial.height - 23);
    click(play, 1, 0);
    click(new Point(initial.x + initial.width / 2, play.y), 1, 0);

    Point center = new Point(initial.x + initial.width / 2, initial.y + initial.height / 2);
    Point moved = new Point(center.x - 100, center.y + 20);
    drag(center, moved, InputEvent.ALT_DOWN_MASK);
    assertEquals(List.of(new Point(initial.x - 100, initial.y + 20)), locations);
    render();
    Rectangle placed = new Rectangle(replay.getBounds());
    Point grip = new Point(placed.x + placed.width - 4, placed.y + placed.height - 4);
    drag(grip, new Point(grip.x + 50, grip.y + 30), 0);
    assertEquals(1, sizes.size());
    render();
    Rectangle enlarged = replay.getBounds();
    assertTrue(enlarged.width > placed.width);
    click(new Point(enlarged.x + enlarged.width - 15, enlarged.y + 15), 1, 0);
    assertEquals(List.of('p', 't', 'x'), commands);
  }

  @Test public void restoresProfilePlacementAndCancelsOldDragBeforeRelease() {
    open();
    replay.restoreReplayLocation(new Point(34, 41));
    render();
    assertEquals(new Point(34, 41), replay.getBounds().getLocation());

    // Do not write a position/size from the previous profile if a drag was active.
    for (boolean resize : new boolean[]{false, true}) {
      Rectangle r = new Rectangle(replay.getBounds());
      Point from = resize ? new Point(r.x + r.width - 4, r.y + r.height - 4)
          : new Point(r.x + r.width / 2, r.y + r.height / 2);
      Point to = new Point(from.x + 45, from.y + 35);
      int modifiers = resize ? 0 : InputEvent.ALT_DOWN_MASK;
      assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, from, 1, modifiers)).isConsumed());
      assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, to, 0, modifiers)).isConsumed());
      replay.setReplayArea(20);
      replay.restoreReplayLocation(new Point(90, 75));
      assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, to, 1, 0)).isConsumed());
      assertTrue(replay.mouseClicked(event(MouseEvent.MOUSE_CLICKED, to, 1, 0)).isConsumed());
      render();
      assertEquals(new Point(90, 75), replay.getBounds().getLocation());
      assertTrue(locations.isEmpty());
      assertTrue(sizes.isEmpty());
      assertTrue(commands.isEmpty());
    }
    Rectangle r = replay.getBounds();
    Point center = new Point(r.x + r.width / 2, r.y + r.height / 2);
    drag(center, new Point(center.x + 15, center.y + 10), InputEvent.ALT_DOWN_MASK);
    assertEquals(List.of(new Point(105, 85)), locations);
  }

  @Test public void drawsTheHelpPanelIntoTheSameFrameAndClosesItWithTheHelpButton() {
    open();
    replay.frame(FrameFixture.raster(frame()));
    render();
    Rectangle bounds = replay.getBounds();
    Point help = new Point(bounds.x + bounds.width - 55, bounds.y + 15);
    int x = bounds.x + bounds.width / 2, y = bounds.y + 73;
    int before = render().getRGB(x, y);
    click(help, 1, 0);
    assertNotEquals(before, render().getRGB(x, y));
    click(help, 1, 0);
    assertEquals(before, render().getRGB(x, y));
    assertTrue(commands.isEmpty());
  }

  @Test public void profileToggleHidesTabsAndResetsForTheNextReplay() {
    for (boolean fixed : new boolean[]{true, false}) {
      replay.setFixed(fixed);
      size.setSize(fixed ? 765 : 1500, fixed ? 503 : 950);
      open();
      replay.frame(FrameFixture.raster(frame()));
      BufferedImage full = render();
      Rectangle r = replay.getBounds();
      // Locate the painted card below the title without depending on platform font metrics.
      int left = r.x + 8, top = r.y + 5, green = Color.GREEN.getRGB();
      while (top < r.y + 60 && full.getRGB(left, top) != green) top++;
      while (top < r.y + 60 && full.getRGB(left, top) == green) top++;
      int right = left;
      while (right < r.x + r.width && full.getRGB(right, top + 2) != green) right++;
      assertTrue(right - left > 100 && right - left < 140);
      int inset = (int) Math.round(11.0 * (right - left) / ReplayProfileCard.WIDTH);
      Point toggle = new Point(right - inset, top + inset);
      Point body = new Point(left + 30, top + 48);
      Point bag = new Point(right + 12, top + 12);
      int expanded = full.getRGB(body.x, body.y);
      assertNotEquals(green, expanded);
      drag(toggle, body, 0);
      assertEquals(expanded, render().getRGB(body.x, body.y));
      click(toggle, 1, 0);
      BufferedImage collapsed = render();
      assertEquals(green, collapsed.getRGB(body.x, body.y));
      for (int i = 0; i < 3; i++) {
        Point tab = new Point(bag.x, bag.y + i * (ReplayItemPanel.TAB_SIZE + 2));
        assertNotEquals(green, full.getRGB(tab.x, tab.y));
        assertEquals(green, collapsed.getRGB(tab.x, tab.y));
        drag(tab, body, 0);
        assertEquals(List.of('o'), commands);
        commands.clear();
      }
      click(toggle, 1, 0);
      BufferedImage restored = render();
      assertEquals(expanded, restored.getRGB(body.x, body.y));
      assertEquals(full.getRGB(bag.x, bag.y), restored.getRGB(bag.x, bag.y));
      click(toggle, 1, 0);
      replay.end();
      open();
      replay.frame(FrameFixture.raster(frame()));
      assertEquals(expanded, render().getRGB(body.x, body.y));
      assertTrue(commands.isEmpty());
    }
  }

  @Test public void minimizingHidesAndRestoresTheSelectedPanel() {
    size.setSize(1500, 950);
    var clip = ReplayItemsTest.recorded();
    clip.levels.observe(0, Replay12Test.stats(0, 115, 1920));
    replay.open(1, clip);
    replay.frame(FrameFixture.raster(frame()));
    render();
    Rectangle r = replay.getBounds();
    Point toggle = new Point(r.x + 132, r.y + 44);
    Point content = new Point(r.x + 212, r.y + 80);
    for (int i = 0; i < 3; i++) {
      click(new Point(r.x + 162, r.y + 49 + i * (ReplayItemPanel.TAB_SIZE + 2)), 1, 0);
      int panel = render().getRGB(content.x, content.y);
      assertNotEquals(Color.GREEN.getRGB(), panel);
      click(toggle, 1, 0);
      assertEquals(Color.GREEN.getRGB(), render().getRGB(content.x, content.y));
      drag(content, toggle, 0);
      assertEquals(List.of('o'), commands);
      commands.clear();
      click(toggle, 1, 0);
      assertEquals(panel, render().getRGB(content.x, content.y));
    }
  }

  @Test public void switchesBetweenItemsClosesOnSecondClickAndResetsBetweenReplays() {
    for (boolean fixed : new boolean[]{true, false}) {
      replay.setFixed(fixed);
      size.setSize(fixed ? 765 : 1500, fixed ? 503 : 950);
      replay.open(1, ReplayItemsTest.recorded());
      replay.frame(FrameFixture.raster(frame()));
      render();
      Rectangle r = replay.getBounds();
      int tabX = r.x + (fixed ? 152 : 162);
      Point bag = new Point(tabX, r.y + 49), worn = new Point(tabX, r.y + 85);
      Point content = new Point(r.x + 212, r.y + 80);
      int closed = render().getRGB(content.x, content.y);
      click(bag, 1, 0);
      var first = render();
      assertNotEquals(closed, first.getRGB(content.x, content.y));
      drag(content, new Point(content.x + 6, content.y + 2), 0);
      click(worn, 1, 0);
      var second = render();
      assertNotEquals(first.getRGB(tabX + 8, worn.y), second.getRGB(tabX + 8, worn.y));
      click(worn, 1, 0);
      assertEquals(closed, render().getRGB(content.x, content.y));
      click(bag, 1, 0);
      replay.end();
      open();
      replay.frame(FrameFixture.raster(frame()));
      assertEquals(closed, render().getRGB(content.x, content.y));
      assertTrue(commands.isEmpty());
    }
  }

  private void open() {
    replay.open(1, ReplayFixture.clip(243));
  }

  @Test public void directRasterMatchesIndependentBgrFixtureAfterResize() {
    open();
    ReplayRaster raster = new ReplayRaster();
    raster.header.put(frame(),0,12);
    for(int i=0;i<raster.rgb.length;i++)raster.rgb[i]=(i*91883)&0xffffff;
    render();
    for(int width:new int[]{765,1180}) {
      size.setSize(width,600);
      render();
      replay.frame(FrameFixture.raster(FrameFixture.pack(raster)));
      BufferedImage expected=render();
      replay.frame(raster);
      BufferedImage actual=render();
      assertArrayEquals(expected.getRGB(0,0,width,600,null,0,width),actual.getRGB(0,0,width,600,null,0,width));
    }
  }

  @Test public void inspectUsesDisplayedFrameWithoutStoppingSeekingOrLeakingClicks() {
    open();
    ReplayRaster raster = new ReplayRaster();
    raster.targets.actor(-1, "Pilot", 10, 10);
    raster.header.put(frame(),0,12);
    raster.dot(new float[]{354,204,1},8,0xff00);
    replay.frame(raster);
    raster.reset(0,0,0,0,0,1000);
    render();
    Rectangle r = replay.getBounds();
    Point center = new Point(r.x + r.width / 2,r.y + r.height / 2);
    // The next two frames are empty but neither has been painted.
    replay.frame(raster);
    replay.frame(raster);
    click(center,3,0);
    assertTrue(commands.isEmpty());
    BufferedImage withMenu = render();
    // The game menu is centred at the cursor with its top border at the click.
    int menuX = center.x, menuY = center.y;
    int background = withMenu.getRGB(menuX,menuY);
    assertEquals(0xff5d5447, background);
    assertEquals(Color.BLACK.getRGB(), withMenu.getRGB(menuX,menuY + 1));
    assertEquals(0xff5d5447, withMenu.getRGB(menuX,menuY + 36));
    raster.header.putShort(6,(short) 1900);
    java.util.Arrays.fill(raster.rgb,0x446688);
    replay.frame(raster);
    BufferedImage later = render();
    assertEquals(background,later.getRGB(menuX,menuY));
    assertEquals(0xff446688,later.getRGB(center.x,center.y - 1));
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(center.x,center.y - 20),0,0));
    assertEquals(0xff446688,render().getRGB(menuX,menuY));
    click(center,3,0);
    assertTrue(commands.isEmpty());
    assertEquals(0xff446688,render().getRGB(menuX,menuY));
  }

  @Test public void examineOnlyConsumesTheMenuClickAndDoesNotControlReplayOrGame() {
    open();
    ReplayRaster raster = new ReplayRaster();
    raster.header.put(frame(), 0, 12);
    raster.targets.npcs = java.util.Map.of(14707, new ReplayMenu.Npc("Doom of Mokhaiotl", 558));
    raster.targets.actor(14707, null, 10, 10);
    raster.dot(new float[] {354, 204, 1}, 8, 0xff00);
    replay.frame(raster);
    render();
    Rectangle r = replay.getBounds();
    Point center = new Point(r.x + r.width / 2, r.y + r.height / 2);
    click(center,3,0);
    BufferedImage game = render();
    assertEquals(0xff5d5447,game.getRGB(center.x,center.y));
    assertEquals(0xff5d5447,game.getRGB(center.x,center.y+36));
    assertNotEquals(0xff5d5447,game.getRGB(center.x,center.y+37));
    Point examine = new Point(center.x, center.y+25);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,examine,0,0));
    render();
    click(examine,1,0);
    assertTrue(commands.isEmpty());
    assertNotEquals(0xff5d5447,render().getRGB(center.x,center.y));
  }

  @Test public void rightClickWhilePausedNeverResumes() {
    open();
    ReplayRaster raster=new ReplayRaster();
    raster.header.put(frame(),0,12).put(4,(byte)0);
    raster.targets.actor(2042,"Zulrah",10,10);
    raster.dot(new float[]{354,204,1},8,0xff00);
    replay.frame(raster);
    render();
    Rectangle r=replay.getBounds();
    click(new Point(r.x+r.width/2,r.y+r.height/2),3,0);
    render();
    assertTrue(commands.isEmpty());
  }

  @Test public void cameraWorksWhileReplayClosedAndStopsInterceptingAfterDismissal() {
    var inbox = new ReplayInbox();
    var played = new java.util.ArrayList<java.util.UUID>();
    var camera = new ReplayCamera(inbox,played::add,null,p -> {});
    replay.camera(camera,true);
    Point icon = new Point(size.width-260,28);
    render();
    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,icon,1,0)).isConsumed());
    var first = Replay12Test.entry(1,1);
    inbox.offer(first);
    inbox.offer(Replay12Test.entry(1,2));
    assertNotEquals(Color.BLACK.getRGB(),render().getRGB(icon.x,icon.y));
    click(icon,1,0);
    assertEquals(List.of(first.id),played);
    assertEquals(2,inbox.count());
    inbox.played(first.id,new ReplayClip());
    click(icon,3,0);
    assertEquals(0,inbox.count());
    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,icon,3,0)).isConsumed());
    assertTrue(commands.isEmpty());
  }

  private void alt(boolean down) {
    var event = new KeyEvent(canvas,down ? KeyEvent.KEY_PRESSED : KeyEvent.KEY_RELEASED,0,
        down ? InputEvent.ALT_DOWN_MASK : 0, KeyEvent.VK_ALT, KeyEvent.CHAR_UNDEFINED);
    if (down) replay.keyPressed(event);
    else replay.keyReleased(event);
    assertFalse("RuneLite still needs Alt",event.isConsumed());
  }

  @Test public void altAloneShowsEmptyCameraAndReleasingItRemovesTheHitbox() {
    var inbox = new ReplayInbox();
    var camera = new ReplayCamera(inbox,id -> fail("No replay"),new Point(30,60),p -> fail("No move"));
    replay.camera(camera,true);
    Point icon = new Point(46,76);
    assertEquals(Color.BLACK.getRGB(),render().getRGB(icon.x,icon.y));
    alt(true);
    var preview = render();
    assertNotEquals(Color.BLACK.getRGB(),preview.getRGB(icon.x,icon.y));
    assertTrue(camera.contains(icon));
    assertEquals(0,inbox.count());
    assertNull(inbox.first());
    assertEquals(new Color(0x563325).getRGB(),preview.getRGB(39,75));
    alt(false);
    assertFalse(camera.contains(icon));
    assertEquals(Color.BLACK.getRGB(),render().getRGB(icon.x,icon.y));
    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,icon,1,0)).isConsumed());
    replay.camera(camera,false);
    alt(true);
    render();
    assertFalse(camera.visible());
    alt(false);
  }

  @Test public void emptyCameraCanMoveAndResetWithoutAnOpenReplay() {
    var inbox = new ReplayInbox();
    var saved = new ArrayList<Point>();
    var camera = new ReplayCamera(inbox,id -> fail("Unexpected playback"),null,saved::add);
    replay.camera(camera,true);
    Point from = new Point(size.width-276+7,12+19), to = new Point(87,219);
    alt(true);
    render();
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,from,1,InputEvent.ALT_DOWN_MASK)).isConsumed());
    alt(false);
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,to,0,0)).isConsumed());
    render();
    assertTrue(camera.contains(to));
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,to,1,0)).isConsumed());
    assertFalse(camera.visible());
    assertEquals(List.of(new Point(80,200)),saved);
    alt(true);
    render();
    assertTrue(camera.contains(to));
    click(to,3,InputEvent.ALT_DOWN_MASK);
    assertEquals(2,saved.size());
    assertNull(saved.get(1));
    render();
    assertTrue(camera.contains(from));
    alt(false);
    assertFalse(camera.visible());
    assertTrue(locations.isEmpty());
    assertTrue(commands.isEmpty());
    assertEquals(0,inbox.count());
  }

  @Test public void emptyCameraCancelsOnFocusLossAndPreservesArrivalsDuringPlacement() {
    var inbox = new ReplayInbox();
    var saved = new ArrayList<Point>();
    var camera = new ReplayCamera(inbox,id -> fail("Unexpected playback"),new Point(45,50),saved::add);
    replay.camera(camera,true);
    open();
    Point from = new Point(55,60), to = new Point(90,110);
    alt(true);
    render();
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,from,1,InputEvent.ALT_DOWN_MASK)).isConsumed());
    replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,to,0,InputEvent.ALT_DOWN_MASK));
    replay.focusLost();
    assertFalse(camera.visible());
    replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,to,1,0));
    assertTrue(saved.isEmpty());
    alt(true);
    render();
    assertTrue(camera.contains(from));
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,from,1,InputEvent.ALT_DOWN_MASK)).isConsumed());
    var first = Replay12Test.entry(1,1);
    inbox.offer(first);
    replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,to,0,InputEvent.ALT_DOWN_MASK));
    replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,to,1,InputEvent.ALT_DOWN_MASK));
    alt(false);
    render();
    assertTrue(camera.contains(to));
    assertEquals(List.of(new Point(80,100)),saved);
    assertEquals(first.id,inbox.first());
    assertEquals(1,inbox.count());
    assertTrue(commands.isEmpty());
  }

  @Test public void altDragCameraWhenClosedSavesOnlyOnReleaseAndResetKeepsQueue() {
    var inbox = new ReplayInbox();
    var saved = new ArrayList<Point>();
    var played = new ArrayList<java.util.UUID>();
    var camera = new ReplayCamera(inbox,played::add,null,saved::add);
    replay.camera(camera,true);
    var first = Replay12Test.entry(1,1);
    inbox.offer(first);
    inbox.offer(Replay12Test.entry(1,2));
    render();
    int alt = InputEvent.ALT_DOWN_MASK;
    Point from = new Point(size.width-276+7,12+19), to = new Point(87,219);
    click(from,1,alt);
    assertTrue(saved.isEmpty());
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,from,1,alt)).isConsumed());
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,to,0,alt)).isConsumed());
    render();
    assertTrue(saved.isEmpty());
    assertTrue(camera.contains(new Point(80,200)));
    assertFalse(camera.contains(new Point(79,200)));
    assertFalse(camera.contains(from));
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,to,1,0)).isConsumed());
    assertTrue(replay.mouseClicked(event(MouseEvent.MOUSE_CLICKED,to,1,0)).isConsumed());
    assertEquals(List.of(new Point(80,200)),saved);
    // Reconstruct from the stored profile value, as on plugin restart.
    var restored = new ReplayCamera(inbox,played::add,saved.get(0),saved::add);
    replay.camera(restored,true);
    render();
    assertTrue(restored.contains(to));
    assertFalse(restored.contains(from));
    click(to,3,alt);
    assertEquals(2,saved.size());
    assertNull(saved.get(1));
    render();
    assertTrue(restored.contains(from));
    assertFalse(restored.contains(to));
    assertEquals(2,inbox.count());
    assertTrue(played.isEmpty());
    assertTrue(locations.isEmpty());
    assertTrue(commands.isEmpty());
    click(from,1,0);
    assertEquals(List.of(first.id),played);
  }

  @Test public void iconAndWindowMoveIndependentlyAndIconFollowsCanvasLimits() {
    var inbox = new ReplayInbox();
    var saved = new ArrayList<Point>();
    var camera = new ReplayCamera(inbox,id -> fail("Unexpected playback"),new Point(500,100),saved::add);
    replay.camera(camera,true);
    inbox.offer(Replay12Test.entry(1,1));
    open();
    render();
    var window = new Rectangle(replay.getBounds());
    Point inside = new Point(508,112);
    assertTrue(window.contains(inside));
    assertTrue(camera.contains(inside));
    drag(inside,new Point(999,999),InputEvent.ALT_DOWN_MASK);
    int side = ReplayItemPanel.TAB_SIZE;
    assertEquals(List.of(new Point(size.width-side,size.height-side)),saved);
    render();
    assertEquals(window,replay.getBounds());
    assertTrue(locations.isEmpty());
    assertTrue(camera.contains(new Point(764,502)));
    size.setSize(400,300);
    render();
    assertTrue(camera.contains(new Point(399,299)));
    size.setSize(765,503);
    render();
    assertTrue(camera.contains(new Point(764,502)));
    assertEquals(1,saved.size());
    drag(new Point(window.x+50,window.y+90),new Point(140,180),InputEvent.ALT_DOWN_MASK);
    render();
    assertEquals(1,locations.size());
    assertTrue(camera.contains(new Point(764,502)));
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,new Point(760,500),1,InputEvent.ALT_DOWN_MASK)).isConsumed());
    replay.end();
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,new Point(-2,-3),0,0)).isConsumed());
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,new Point(-2,-3),1,0)).isConsumed());
    assertEquals(new Point(0,0),saved.get(1));
    render();
    assertTrue(camera.contains(new Point(0,0)));
    assertTrue(commands.isEmpty());
    assertEquals(1,inbox.count());
  }

  @Test public void cameraDragDoesNotCarryOverToAnotherProfileOrHiddenIcon() {
    var inbox = new ReplayInbox();
    var saved = new ArrayList<Point>();
    var camera = new ReplayCamera(inbox,id -> fail("Unexpected playback"),new Point(50,50),saved::add);
    inbox.offer(Replay12Test.entry(1,1));
    replay.camera(camera,true);
    render();
    Point from = new Point(60,60), to = new Point(200,190);
    replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,from,1,InputEvent.ALT_DOWN_MASK));
    replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,to,0,0));
    replay.restoreCameraLocation(new Point(190,180));
    render();
    replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,to,1,0));
    assertTrue(camera.contains(to));
    replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,to,1,InputEvent.ALT_DOWN_MASK));
    replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,from,0,0));
    replay.camera(camera,false);
    replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,from,1,0));
    assertFalse(camera.contains(from));
    assertTrue(saved.isEmpty());
    replay.camera(camera,true);
    render();
    assertTrue(camera.contains(to));
    inbox.clear();
    render();
    assertFalse(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,to,1,InputEvent.ALT_DOWN_MASK)).isConsumed());
  }

  @Test public void skillsAndInventoryAreExclusiveEvenOnFixedCanvas() {
    var clip=ReplayFixture.clip(243);
    clip.levels.observe(0,Replay12Test.stats(0,115,1920));
    var panel=new ReplayItemPanel(clip);
    var screen=new BufferedImage(708,408,BufferedImage.TYPE_INT_RGB);
    var g=screen.createGraphics();
    panel.select(3);
    panel.paint(g,148,34,708,359,639,0,0);
    assertEquals(266,panel.panel.height);
    assertFalse(panel.stats.intersects(panel.panel));
    panel.select(3);
    assertTrue(panel.panel.isEmpty());
    panel.toggle(false);
    panel.paint(g,148,34,708,359,639,0,0);
    assertEquals(44,panel.panel.height);
    panel.select(3);
    assertTrue(panel.showInsteadOfCard(354));
    panel.paint(g,6,36,354,160,287,0,0);
    assertFalse(panel.panel.isEmpty());
    assertFalse(panel.stats.intersects(panel.panel));
    assertTrue(new Rectangle(354,160).contains(panel.panel));
    var old = new ReplayItemPanel(ReplayFixture.clip(243));
    old.select(3);
    old.paint(g,148,34,708,359,639,0,0);
    assertTrue(old.panel.isEmpty());
    g.dispose();
  }

  private byte[] frame() {
    ByteBuffer frame = ByteBuffer.allocate(12 + ReplayWindow.WIDTH * ReplayWindow.HEIGHT * 3);
    frame.putInt(1).put((byte) 1).put((byte) 0).putShort((short) 1000).putInt(0);
    while (frame.hasRemaining()) frame.put((byte) 0).put((byte) 255).put((byte) 0);
    return frame.array();
  }

  private BufferedImage render() {
    BufferedImage game = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = game.createGraphics();
    // OverlayRenderer calls render with the graphics translated to the previous bounds.
    graphics.translate(replay.getBounds().x, replay.getBounds().y);
    Dimension drawn = replay.render(graphics);
    if (drawn != null) replay.getBounds().setSize(drawn);
    graphics.dispose();
    return game;
  }

  private MouseEvent event(int id, Point point, int button, int modifiers) {
    return new MouseEvent(canvas, id, 0, modifiers, point.x, point.y, 1, false, button);
  }

  private void click(Point point, int button, int modifiers) {
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, point, button, modifiers)).isConsumed());
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, point, button, modifiers)).isConsumed());
    assertTrue(replay.mouseClicked(event(MouseEvent.MOUSE_CLICKED, point, button, modifiers)).isConsumed());
  }

  private void drag(Point from, Point to, int modifiers) {
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, from, 1, modifiers)).isConsumed());
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, to, 0, modifiers)).isConsumed());
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, to, 1, modifiers)).isConsumed());
  }
}
