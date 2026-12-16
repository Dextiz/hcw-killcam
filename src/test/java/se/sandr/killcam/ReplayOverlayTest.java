package se.sandr.killcam;

import static org.junit.Assert.*;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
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
    replay.frame(frame());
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
      replay.frame(data);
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
    replay.frame(data);
    assertEquals(Color.BLACK.getRGB(), render().getRGB(size.width / 2, 20));
    replay.open(2, ReplayFixture.clip(243));
    replay.frame(data);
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

  @Test public void drawsTheHelpPanelIntoTheSameFrameAndHidesItFromTheSetting() {
    open();
    replay.frame(frame());
    render();
    Rectangle bounds = replay.getBounds();
    Point help = new Point(bounds.x + bounds.width - 55, bounds.y + 15);
    int x = bounds.x + bounds.width / 2, y = bounds.y + 73;
    int before = render().getRGB(x, y);
    click(help, 1, 0);
    assertNotEquals(before, render().getRGB(x, y));
    replay.setHelpHidden(true);
    assertEquals(before, render().getRGB(x, y));
    assertTrue(commands.isEmpty());
  }

  @Test public void switchesBetweenItemsClosesOnSecondClickAndResetsBetweenReplays() {
    for (boolean fixed : new boolean[]{true, false}) {
      replay.setFixed(fixed);
      size.setSize(fixed ? 765 : 1500, fixed ? 503 : 950);
      replay.open(1, ReplayItemsTest.recorded());
      replay.frame(frame());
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
      replay.frame(frame());
      assertEquals(closed, render().getRGB(content.x, content.y));
      assertTrue(commands.isEmpty());
    }
  }

  private void open() {
    replay.open(1, ReplayFixture.clip(243));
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
