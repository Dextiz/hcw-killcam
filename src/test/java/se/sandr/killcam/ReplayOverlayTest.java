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
  private final List<Integer> viewChoices = new ArrayList<>();
  private final List<Integer> viewTimes = new ArrayList<>();
  private final List<Integer> seeks = new ArrayList<>();
  private final List<Point> locations = new ArrayList<>();
  private final List<Point> cameraSteps = new ArrayList<>();
  private final List<Integer> sizes = new ArrayList<>();
  private final ReplayWindow replay = new ReplayWindow(() -> size, null, locations::add, sizes::add,
      (id, command, a, b) -> {
        commands.add(command);
        if (command == 'o' || command == 'm') cameraSteps.add(new Point(a, b));
        if(command=='v'){viewChoices.add(a);viewTimes.add(b);}
        if(command=='t')seeks.add(a);
      }, ReplayWindowFadeTest.settledClock());

  @Test public void paintsIntoTheGameFrameAndFollowsTheCanvas() {
    replay.setFixed(true);
    open();
    PackedFrames.display(replay, frame());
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
    for (int pass = 0; pass < 4; pass++) {
      for (int i = 12; i < data.length; i++) data[i] = (byte) (i * 13 + pass * 51);
      PackedFrames.display(replay, data);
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
    PackedFrames.display(replay, data);
    assertEquals(Color.BLACK.getRGB(), render().getRGB(size.width / 2, 20));
    replay.open(2, ReplayFixture.clip(243));
    PackedFrames.display(replay, data);
    BufferedImage game = render();
    Rectangle r = replay.getBounds();
    assertEquals(Color.BLACK.getRGB(), game.getRGB(r.x + r.width / 2, r.y + r.height / 2));
  }

  @Test public void slowRotationStillMovesAtTheLargeDextizReplaySize() {
    size.setSize(1517, 1050);
    open();
    replay.setReplayArea(100);
    render();
    Rectangle r = replay.getBounds();
    assertEquals(1501, r.width);
    assertEquals(864, r.height);
    Point center = new Point(r.x + r.width / 2, r.y + r.height / 2);
    Point normal = cameraDrag(center, 1, 120, 0);
    assertEquals(new Point(57, -57), normal);
    assertEquals(normal, cameraDrag(center, 120, 1, 0));
    assertEquals(new Point(-57, 57), cameraDrag(center, 120, -1, 0));
    assertTrue(commands.stream().allMatch(op -> op == 'o'));
  }

  @Test public void cameraMovementIsIndependentOfEventRateAndDragDirectionAtFractionalSizes() {
    size.setSize(1517, 1050);
    open();
    for (int area : new int[]{9, 41, 90}) {
      replay.setReplayArea(area);
      render();
      Rectangle r = replay.getBounds();
      Point center = new Point(r.x + r.width / 2, r.y + r.height / 2);
      for (int modifier : new int[]{0, InputEvent.SHIFT_DOWN_MASK}) {
        commands.clear();
        for (int sign : new int[]{1, -1}) {
          Point single = cameraDrag(center, 1, sign * 72, modifier);
          assertNotEquals(new Point(), single);
          assertEquals(single, cameraDrag(center, 72, sign, modifier));
          assertEquals(single, cameraDrag(center, 9, sign * 8, modifier));
        }
        assertTrue(commands.stream().allMatch(op -> op == (modifier == 0 ? 'o' : 'm')));
      }
    }
  }

  private Point cameraDrag(Point from, int count, int step, int modifiers) {
    cameraSteps.clear();
    Point p = new Point(from);
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED, p, 1, modifiers)).isConsumed());
    for (int i = 0; i < count; i++) {
      p.translate(step, -step);
      assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, p, 0, modifiers)).isConsumed());
    }
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED, p, 1, modifiers)).isConsumed());
    Point sum = new Point();
    for (Point delta : cameraSteps) sum.translate(delta.x, delta.y);
    return sum;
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

  @Test public void docksHelpBesideASmallReplayWithoutCoveringItAndHidesItFromTheSetting() {
    open();
    PackedFrames.display(replay, frame());
    render();
    Rectangle bounds = replay.getBounds();
    Point help = new Point(bounds.x + bounds.width - 55, bounds.y + 15);
    int x = bounds.x - 60, y = bounds.y + 73;
    int centre = bounds.x + bounds.width / 2;
    var before = render();
    click(help, 1, 0);
    var after = render();
    assertNotEquals(before.getRGB(x, y), after.getRGB(x, y));
    assertEquals(before.getRGB(centre, y), after.getRGB(centre, y));
    click(new Point(x, y), 1, 0);
    assertTrue(replay.pointerOverReplay());
    replay.setHelpHidden(true);
    assertEquals(before.getRGB(x, y), render().getRGB(x, y));
    assertFalse(replay.pointerOverReplay());
    assertTrue(commands.isEmpty());
  }

  @Test public void helpScrollDoesNotZoomOrHideThePlaybackControls() {
    size.setSize(433, 256);
    replay.setReplayArea(100);
    open();
    PackedFrames.display(replay, frame());
    render();
    Rectangle box = new Rectangle(replay.getBounds());
    Point help = new Point(box.x + box.width - 53, box.y + 16);
    Point play = new Point(box.x + 25, box.y + box.height - 23);
    Point row = new Point(help.x, box.y + 83);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED, help, 0, 0));
    var before = render();
    click(help, 1, 0);
    var initial = render();
    assertNotEquals(before.getRGB(row.x, row.y), initial.getRGB(row.x, row.y));
    assertEquals(before.getRGB(play.x, play.y), initial.getRGB(play.x, play.y));
    var wheel = new java.awt.event.MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, 0,
        row.x, row.y, 0, false, java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1);
    assertTrue(replay.mouseWheelMoved(wheel).isConsumed());
    var scrolled = render();
    int changed = 0;
    for (int y = row.y; y < row.y + 45; y++)
      for (int x = row.x - 225; x < row.x; x++)
        if (initial.getRGB(x,y) != scrolled.getRGB(x,y)) changed++;
    assertTrue(changed > 50);
    drag(row, play, 0);
    click(row, 3, 0);
    assertTrue(commands.isEmpty());
    click(play, 1, 0);
    assertEquals(List.of('p'), commands);
    click(help, 1, 0);
    render();
    var zoom = new java.awt.event.MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, 0,
        row.x, row.y, 0, false, java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1);
    assertTrue(replay.mouseWheelMoved(zoom).isConsumed());
    assertEquals(List.of('p', 'z'), commands);
  }

  @Test public void guideStaysOnScreenAndClearOfControlsAfterMovingAndResizing() {
    Rectangle hit = new Rectangle();
    var guide = new ReplayHelp(true, true, true, true);
    for (int[] shape : new int[][]{
        {765,503,403,8,354,204}, {765,503,8,18,354,204}, {765,503,192,226,354,204},
        {765,503,192,293,354,204}, {765,503,0,0,765,503}, {800,462,0,0,800,462},
        {360,215,3,3,354,204}, {245,150,0,0,245,150}, {1440,900,120,0,1200,690}}) {
      var board = new Rectangle(0,0,shape[0],shape[1]);
      var box = new Rectangle(shape[2],shape[3],shape[4],shape[5]);
      var key = new Rectangle(box.width-70,2,34,30);
      var bar = new Rectangle(8,box.height-44,box.width-16,36);
      var g = new BufferedImage(board.width,board.height,BufferedImage.TYPE_INT_RGB).createGraphics();
      try {
        for (int n : new int[]{0, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
          guide.scroll(n);
          guide.paint(g,board,box,key,bar,hit);
          assertTrue(board.toString(), board.contains(hit) && !hit.isEmpty());
          assertFalse(hit.intersects(box.x, box.y, box.width, key.height + 2));
          assertFalse(hit.intersects(box.x + bar.x, box.y + bar.y, bar.width, bar.height));
          if (box.width + hit.width + 12 < board.width && box.x < 10)
            assertTrue(hit.x >= box.x + box.width);
        }
      } finally { g.dispose(); }
    }
  }

  @Test public void realViewStaysCleanUntilHoverAndWhileReadingTheHelp() {
    var clip = ReplayFixture.clip(243);
    clip.pov = PovFixedTest.tape();
    replay.open(1, clip);
    var raster = new ReplayRaster(clip.pov);
    raster.sizeFor(PovFixedTest.eye());
    raster.header.put(frame(), 0, 12);
    raster.header.put(4, (byte)5);
    replay.frame(raster.header.array(), raster);
    var original = render();
    var box = replay.getBounds();
    var help = new Point(box.x + box.width - 53, box.y + 16);
    click(help, 1, 0);
    var visible = render();
    replay.mouseExited(event(MouseEvent.MOUSE_EXITED, help, 0, 0));
    var stable = render();
    int[] strip = stable.getRGB(help.x - 150, box.y + 48, 150, 42, null, 0, 150);
    assertFalse(java.util.Arrays.equals(strip,
        original.getRGB(help.x - 150, box.y + 48, 150, 42, null, 0, 150)));
    assertArrayEquals(strip, visible.getRGB(help.x - 150, box.y + 48, 150, 42, null, 0, 150));
    click(help, 1, 0);
    replay.mouseExited(event(MouseEvent.MOUSE_EXITED, help, 0, 0));
    assertArrayEquals(original.getRGB(0,0,size.width,size.height,null,0,size.width),
        render().getRGB(0,0,size.width,size.height,null,0,size.width));
    assertTrue(commands.isEmpty());
  }

  @Test public void closeKeyOnlyClosesOnReleaseOverTheKeyAndClearsHelpForNextReplay() {
    open();
    PackedFrames.display(replay, frame());
    render();
    Rectangle box = new Rectangle(replay.getBounds());
    Point help = new Point(box.x + box.width - 55, box.y + 17);
    Point cross = new Point(box.x + box.width - 19, help.y);
    int cold = render().getRGB(cross.x, cross.y);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED, cross, 0, 0));
    int hot = render().getRGB(cross.x, cross.y);
    assertNotEquals(cold, hot);
    drag(cross, help, 0);
    assertTrue(commands.isEmpty());
    int x = box.x - 40, y = box.y + 75;
    int hidden = render().getRGB(x, y);
    click(help, 1, 0);
    assertNotEquals(hidden, render().getRGB(x, y));
    click(cross, 1, 0);
    assertEquals(List.of('x'), commands);
    open();
    PackedFrames.display(replay, frame());
    assertEquals(hidden, render().getRGB(x, y));
  }

  @Test public void profileToggleHidesTabsAndResetsForTheNextReplay() {
    for (boolean fixed : new boolean[]{true, false}) {
      replay.setFixed(fixed);
      size.setSize(fixed ? 765 : 1500, fixed ? 503 : 950);
      open();
      PackedFrames.display(replay, frame());
      BufferedImage full = render();
      Rectangle r = replay.getBounds();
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
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED, toggle, 0, 0));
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
      PackedFrames.display(replay, frame());
      assertEquals(expanded, render().getRGB(body.x, body.y));
      assertTrue(commands.isEmpty());
    }
  }

  @Test public void minimizingHidesAndRestoresTheSelectedPanel() {
    size.setSize(1500, 950);
    var clip = ReplayItemsTest.recorded();
    clip.levels.observe(0, Replay12Test.stats(0, 115, 1920));
    replay.open(1, clip);
    PackedFrames.display(replay, frame());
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
      PackedFrames.display(replay, frame());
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
      PackedFrames.display(replay, frame());
      assertEquals(closed, render().getRGB(content.x, content.y));
      assertTrue(commands.isEmpty());
    }
  }

  private void open() {
    replay.open(1, ReplayFixture.clip(243));
  }

  @Test public void fixedPovShowsWholeClientWithControlsAtTheWindowEdges(){
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5);
    raster.targets.npcs=java.util.Map.of(14707,new ReplayMenu.Npc("Doom of Mokhaiotl",558));
    raster.targets.actor(14707,null,10,10);
    raster.dot(new float[]{260,171,1},8,0xff00);
    replay.frame(raster.header.array(),raster);
    BufferedImage game=render();
    assertEquals(new Rectangle(0,0,765,503),replay.getBounds());
    assertEquals(Color.GREEN.getRGB(),game.getRGB(260,171));
    click(new Point(260,171),3,0);
    assertEquals(0xff5d5447,render().getRGB(260,171));
    click(new Point(675,256),1,0);
    drag(new Point(630,232),new Point(640,245),0);
    assertTrue(commands.isEmpty());
    render();
    click(new Point(24,477),1,0);
    assertEquals(List.of('p'),commands);
    click(new Point(520,477),1,0);
    assertTrue(commands.contains('t'));
    click(new Point(147,16),1,0);
    assertEquals(List.of(ReplayPlayback.REPLAY_3D),viewChoices);
    raster.header.put(4,(byte)3);
    replay.frame(raster.header.array(),raster);
    render();
    assertTrue(replay.getBounds().height<503);
    Rectangle freeBox=new Rectangle(replay.getBounds());
    click(new Point(freeBox.x+46,freeBox.y+15),1,0);
    assertEquals(List.of(ReplayPlayback.REPLAY_3D,ReplayPlayback.REAL_VIEW),viewChoices);
    raster.header.put(4,(byte)5);
    replay.frame(raster.header.array(),raster);
    render();
    assertEquals(new Rectangle(0,0,765,503),replay.getBounds());
    click(new Point(495,360),1,0);
    assertFalse(commands.contains('x'));
    click(new Point(743,23),1,0);
    assertTrue(commands.contains('x'));
  }

  @Test public void resizablePovFollowsRecordedSizeAcrossFrameSwapsFreeCameraAndSeek(){
    var clip=ReplayFixture.clip(243);
    var buffer=new PovTrack.Buffer();
    int[] original=PovResizableTest.eye(1274,964);
    buffer.put(PovTrack.CAM,0,original);
    buffer.put(PovTrack.PANEL,0,net.runelite.api.gameval.InterfaceID.INVENTORY,1077,660,190,261,1);
    buffer.put(PovTrack.CAM,2000,PovFixedTest.eye());
    buffer.put(PovTrack.CAM,3000,PovResizableTest.eye(3840,2160));
    clip.pov=buffer.take(0,0);
    size.setSize(1274,964);
    replay.setFixed(true);
    replay.open(1,clip);
    var raster=new ReplayRaster(clip.pov);
    for(int t:new int[]{0,100,200,300,2000,3000,4000,500,500,0}){
      boolean free=t==4000;
      raster.sizeFor(free?PovTrack.NONE:clip.pov.at(PovTrack.CAM,t));
      raster.reset(0,0,0,0,0,1000);
      raster.header.clear().putInt(1).put((byte)(free?3:5)).put((byte)0).putShort((short)t).putInt(0);
      raster.targets.actor(-1,"Pilot",10,10);
      raster.dot(new float[]{637,482,1},8,0xff00);
      replay.frame(raster.header.array(),raster);
      BufferedImage game=render();
      assertTrue(raster.targets.pixels.length>=raster.rgb.length);
      if(t<2000){
        assertEquals(new Rectangle(0,0,1274,964),replay.getBounds());
        assertEquals(Color.GREEN.getRGB(),game.getRGB(637,482));
        assertEquals(game.getRGB(1110,884),render().getRGB(1110,884));
      }else if(t==3000)assertEquals(16./9.,replay.getBounds().width/(double)replay.getBounds().height,.005);
      else if(t==2000)assertEquals(765./503,replay.getBounds().width/(double)replay.getBounds().height,.005);
      else assertEquals(708./408,replay.getBounds().width/(double)replay.getBounds().height,.005);
    }
    click(new Point(637,482),3,0);
    assertEquals(0xff5d5447,render().getRGB(637,482));
    click(new Point(1140,742),1,0);
    drag(new Point(1120,700),new Point(1139,722),0);
    assertTrue(commands.isEmpty());
    render();
    click(new Point(24,938),1,0);
    assertEquals(List.of('p'),commands);
    click(new Point(1000,938),1,0);
    assertTrue(commands.contains('t'));
    click(new Point(146,16),1,0);
    assertEquals(List.of(ReplayPlayback.REPLAY_3D),viewChoices);
    size.setSize(765,503);
    render();
    Rectangle box=replay.getBounds();
    assertEquals(503,box.height);
    assertEquals(1274.*503/964,box.width,1.);
    click(new Point(765-box.width/2,251),3,0);
    assertEquals(0xff5d5447,render().getRGB(765-box.width/2,251));
  }

  @Test public void helpAndCloseStayAtTopRightAcrossLayoutsAndViews(){
    size.setSize(960,640);
    var clip=ReplayFixture.clip(243);
    var b=new PovTrack.Buffer();
    b.put(PovTrack.CAM,0,PovResizableTest.eye(960,640));
    int[] state=PovResizableTest.geometry(PovLayout.MODERN,960,640,0);
    var layout=new PovLayout(state);
    layout.box(PovLayout.CHAT,441,0,519,142);
    b.put(PovTrack.LAYOUT,0,state);
    layout.box(PovLayout.CHAT,0,0,0,0);
    layout.box(PovLayout.CHANNELS,0,617,519,23);
    b.put(PovTrack.LAYOUT,1000,state);
    b.put(PovTrack.CAM,2000,PovFixedTest.eye());
    clip.pov=b.take(0,0);
    var raster=new ReplayRaster(clip.pov);
    for(int t:new int[]{0,1000,2000,3000}){
      replay.open(1,clip);
      raster.sizeFor(t==3000?PovTrack.NONE:clip.pov.at(PovTrack.CAM,t));
      raster.header.clear().putInt(1).put((byte)(t==3000?3:5)).put((byte)0).putShort((short)t).putInt(0);
      replay.frame(raster.header.array(),raster);
      render();
      Rectangle r=new Rectangle(replay.getBounds());
      Point help=new Point(r.x+r.width-57,r.y+23),close=new Point(r.x+r.width-23,r.y+23);
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,help,0,0));
      BufferedImage before=render();
      assertEquals(0xff6d6552,before.getRGB(r.x+r.width-70,r.y+2));
      assertEquals(0xff6d6552,before.getRGB(r.x+r.width-3,r.y+2));
      click(help,1,0);
      assertNotEquals(before.getRGB(help.x,r.y+73),render().getRGB(help.x,r.y+73));
      click(help,1,0);
      assertEquals(before.getRGB(help.x,r.y+73),render().getRGB(help.x,r.y+73));
      click(close,1,0);
      assertEquals(List.of('x'),commands);
      commands.clear();
    }
  }

  @Test public void hoveringOverRealViewKeepsTheNameAndTitleVisible(){
    var clip=ReplayFixture.clip(243);
    clip.name="Player";
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    replay.setReplayArea(100);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5);
    replay.frame(raster.header.array(),raster);
    for(int width:new int[]{765,640,580,519,480,410,370,300,225,180,144}){
      size.setSize(width,(int)Math.ceil(width*503./765));
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(-1,-1),0,0));
      BufferedImage idle=render();
      var r=replay.getBounds();
      int x=r.x+(int)Math.round(r.width*8./765),w=r.width*60/765;
      int y=r.y+(int)Math.round(r.height*458./503),h=r.y+(int)Math.round(r.height*476./503)-y;
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(r.x+width/2,r.y+10),0,0));
      BufferedImage hover=render();
      int[] original=idle.getRGB(x,y,w,h,null,0,w);
      boolean found=false;
      for(int top=y;top>=r.y+r.height*415/503;top--){
        if(java.util.Arrays.equals(original,hover.getRGB(x,top,w,h,null,0,w))){
          found=true;
          break;
        }
      }
      assertTrue("name stays above the playback bar at "+width,found);
      int left=r.x+r.width*145/765,top=r.y+r.height*381/503,tw=r.width*210/765,th=r.height*34/503;
      assertArrayEquals("title "+width,idle.getRGB(left,top,tw,th,null,0,tw),hover.getRGB(left,top,tw,th,null,0,tw));
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(-1,-1),0,0));
      assertArrayEquals("restore "+width,original,render().getRGB(x,y,w,h,null,0,w));
    }
  }

  @Test public void aCameraGapDoesNotExposeInertProfileControlsInRealView() throws Exception {
    var clip = ReplayFixture.clip(243);
    var tape = new PovTrack.Buffer();
    tape.put(PovTrack.CAM, 0, PovFixedTest.eye());
    tape.put(PovTrack.CAM, 1000, PovTrack.NONE);
    tape.put(PovTrack.CAM, 2000, PovFixedTest.eye());
    byte[] base = {9, 5, 0};
    clip.pov = PovTrack.decode(tape.take(0, 0).encode(base), base);
    var track = replay.open(1, clip);
    var card = track.profile;
    replay.setReplayArea(100);
    render();
    var raster = new ReplayRaster(clip.pov);
    var scene = new ReplayScene(clip);
    var playback = new ReplayPlayback(clip, 0);
    for (boolean collapsed : new boolean[]{true, false}) {
      card.minimized = collapsed;
      for (int time : new int[]{900, 1100, 2000, 2200}) {
        boolean free = time == 900 || time == 2200;
        playback.control('v', free ? ReplayPlayback.REPLAY_3D : ReplayPlayback.REAL_VIEW, time, scene, time);
        scene.renderPixels(raster, 1, time, playback);
        assertEquals(free ? 3 : time == 1100 ? 1 : 5, raster.header.get(4));
        replay.frame(raster.header.array(), raster);
        render();
        assertEquals(free, !card.area.isEmpty());
        assertEquals(free, !card.toggle.isEmpty());
        assertEquals(free && !collapsed, !track.items.bag.isEmpty());
        assertEquals(free && !collapsed, !track.items.stats.isEmpty());
        assertEquals(collapsed, card.minimized);
        if (!free || collapsed) assertNull(card.hintAt(40, 100));
      }
    }
  }

  @Test public void controlsFollowWindowEdgesEvenWhenChatMovesOrCloses(){
    size.setSize(960,640);
    var clip=ReplayFixture.clip(243);
    var b=new PovTrack.Buffer();
    b.put(PovTrack.CAM,0,PovResizableTest.eye(960,640));
    int[] state=PovResizableTest.geometry(PovLayout.MODERN,960,640,0);
    var layout=new PovLayout(state);
    layout.box(PovLayout.CHANNELS,0,617,519,23);
    layout.box(PovLayout.CHAT,0,475,519,142);
    b.put(PovTrack.LAYOUT,0,state);
    layout.box(PovLayout.CHAT,410,70,519,142);
    b.put(PovTrack.LAYOUT,1000,state);
    layout.box(PovLayout.CHAT,0,0,0,0);
    b.put(PovTrack.LAYOUT,2000,state);
    b.put(PovTrack.CAM,3000,PovFixedTest.eye());
    clip.pov=b.take(0,0);
    var raster=new ReplayRaster(clip.pov);
    replay.open(1,clip);
    replay.setReplayArea(100);
    for(int t:new int[]{0,1000,2000,3000,4000,0}){
      boolean free=t==4000;
      raster.sizeFor(free?PovTrack.NONE:clip.pov.at(PovTrack.CAM,t));
      raster.header.clear().putInt(1).put((byte)(free?3:5)).put((byte)0).putShort((short)t).putInt(0);
      replay.frame(raster.header.array(),raster);
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(450,285),0,0));
      var game=render();
      var r=new Rectangle(replay.getBounds());
      int y=r.y+r.height-26;
      assertEquals(0xffdaa84b,game.getRGB(r.x+(free?107:3),r.y+3));
      assertEquals(0xff6d6552,game.getRGB(r.x+8,y));
      assertEquals(0xff6d6552,game.getRGB(r.x+r.width-9,y));
      seeks.clear();
      var bar = ReplayVolumeTest.wideBar(r.width, r.height);
      drag(new Point(r.x + bar.trackStart + bar.trackWidth, y), new Point(r.x + bar.trackStart, y), 0);
      assertEquals("seek the full timeline at "+t,List.of(clip.duration,clip.availableFrom),seeks);
      assertTrue(sizes.isEmpty());
      viewChoices.clear();
      click(new Point(r.x+(free?50:150),r.y+16),1,0);
      assertEquals(List.of(free?ReplayPlayback.REAL_VIEW:ReplayPlayback.REPLAY_3D),viewChoices);
    }
  }

  @Test public void onlyModesRemoveBothTabsAndLeaveHelpCloseAndPlaybackWorking(){
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.setReplayStyle(KillCamConfig.ReplayStyle.REAL_VIEW_ONLY);
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5);
    replay.frame(raster.header.array(),raster);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(45,16),0,0));
    var game=render();
    assertNotEquals(0xffdaa84b,game.getRGB(3,3));
    click(new Point(148,16),1,0);
    drag(new Point(195,122),new Point(240,128),0);
    var wheel=new java.awt.event.MouseWheelEvent(canvas,MouseEvent.MOUSE_WHEEL,0,0,
        196,121,0,false,java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL,1,1);
    assertTrue(replay.mouseWheelMoved(wheel).isConsumed());
    assertTrue(commands.isEmpty());
    click(new Point(25,477),1,0);
    assertEquals(List.of('p'),commands);
    click(new Point(708,23),1,0);
    assertNotEquals(game.getRGB(708,73),render().getRGB(708,73));
    click(new Point(708,23),1,0);
    replay.setReplayStyle(KillCamConfig.ReplayStyle.BOTH);
    assertEquals(0xffdaa84b,render().getRGB(3,3));
    replay.setReplayStyle(KillCamConfig.ReplayStyle.REPLAY_3D_ONLY);
    raster.header.put(4,(byte)3);
    replay.frame(raster.header.array(),raster);
    game=render();
    Rectangle box=new Rectangle(replay.getBounds());
    assertNotEquals(0xffdaa84b,game.getRGB(box.x+107,box.y+3));
    click(new Point(box.x+32,box.y+16),1,0);
    drag(new Point(box.x+250,box.y+140),new Point(box.x+265,box.y+135),0);
    assertEquals(List.of('p','o'),commands);
    assertTrue(viewChoices.isEmpty());
    click(new Point(box.x+box.width-22,box.y+21),1,0);
    assertEquals(List.of('p','o','x'),commands);
    replay.setReplayStyle(KillCamConfig.ReplayStyle.REAL_VIEW_ONLY);
    open();
    PackedFrames.display(replay, frame());
    render();
    box=new Rectangle(replay.getBounds());
    drag(new Point(box.x+250,box.y+110),new Point(box.x+260,box.y+120),0);
    assertEquals(List.of('p','o','x','o'),commands);
  }

  @Test public void bothViewButtonsHandleRepeatedClicksAndNeverRotateOrClickThrough(){
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5);
    replay.frame(raster.header.array(),raster);
    Point left=new Point(51,16),right=new Point(154,16);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,left,0,0));
    var game=render();
    assertEquals(0xffdaa84b,game.getRGB(3,3));
    assertNotEquals(0xffdaa84b,game.getRGB(107,3));
    click(left,3,0);
    drag(left,right,0);
    assertTrue(commands.isEmpty());
    click(right,1,0);
    click(right,1,0);
    click(left,1,0);
    assertEquals(List.of(ReplayPlayback.REPLAY_3D,ReplayPlayback.REPLAY_3D,ReplayPlayback.REAL_VIEW),viewChoices);
    assertEquals(List.of('v','v','v'),commands);
    raster.header.put(4,(byte)3);
    replay.frame(raster.header.array(),raster);
    game=render();
    Rectangle r=new Rectangle(replay.getBounds());
    assertEquals(0xffdaa84b,game.getRGB(r.x+107,r.y+3));
    assertNotEquals(0xffdaa84b,game.getRGB(r.x+3,r.y+3));
    open();
    PackedFrames.display(replay, frame());
    render();
    r=new Rectangle(replay.getBounds());
    click(new Point(r.x+45,r.y+14),1,0);
    assertEquals(3,viewChoices.size());
  }

  @Test public void viewClickUsesLastPaintedTimeEvenWithANewerFrameQueued(){
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5).putShort(6,(short)2020);
    replay.frame(raster.header.array(),raster);
    Point right=new Point(154,16);
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,right,0,0));
    render();
    raster.header.putShort(6,(short)2040);
    replay.frame(raster.header.array(),raster);
    click(right,1,0);
    assertEquals(List.of(ReplayPlayback.REPLAY_3D),viewChoices);
    assertEquals(List.of(2020),viewTimes);
  }

  @Test public void directAndPackedFramesHaveSameColoursAfterResize() {
    open();
    ReplayRaster raster = new ReplayRaster();
    raster.header.put(frame(),0,12);
    for(int i=0;i<raster.rgb.length;i++)raster.rgb[i]=(i*91883)&0xffffff;
    render();
    for(int width:new int[]{765,1180}) {
      size.setSize(width,600);
      render();
      PackedFrames.display(replay, PackedFrames.encode(raster));
      BufferedImage expected=render();
      replay.frame(raster.header.array(),raster);
      BufferedImage actual=render();
      assertArrayEquals(expected.getRGB(0,0,width,600,null,0,width),actual.getRGB(0,0,width,600,null,0,width));
    }
  }

  @Test public void realViewIsInspectOnlyDuringPlaybackWithBothStylesAndLayouts() {
    for(boolean fixed:new boolean[]{true,false})for(var style:new KillCamConfig.ReplayStyle[]{
        KillCamConfig.ReplayStyle.BOTH,KillCamConfig.ReplayStyle.REAL_VIEW_ONLY}){
      var clip=ReplayFixture.clip(243);
      var tape=new PovTrack.Buffer();
      int[] eye=fixed?PovFixedTest.eye():PovResizableTest.eye(960,640);
      tape.put(PovTrack.CAM,0,eye);
      clip.pov=tape.take(0,0);
      replay.setReplayStyle(style);
      replay.setReplayArea(100);
      size.setSize(eye[10],eye[11]);
      replay.open(1,clip);
      var raster=new ReplayRaster(clip.pov);
      raster.sizeFor(eye);
      raster.header.clear().putInt(1).put((byte)5).put((byte)2).putShort((short)1000).putInt(0);
      raster.targets.actor(-1,"Pilot",10,10);
      Point p=fixed?new Point(260,171):new Point(480,320);
      raster.dot(new float[]{p.x,p.y,1},8,0xff00);
      replay.frame(raster.header.array(),raster);
      render();
      cameraGestures(p);
      assertTrue("camera input leaked into "+style+" fixed="+fixed+" "+commands,commands.isEmpty());
      click(p,3,0);
      assertEquals(0xff5d5447,render().getRGB(p.x,p.y));
      raster.header.putShort(6,(short)1550);
      java.util.Arrays.fill(raster.rgb,0x446688);
      replay.frame(raster.header.array(),raster);
      var moving=render();
      assertEquals(0xff5d5447,moving.getRGB(p.x,p.y));
      assertEquals(0xff446688,moving.getRGB(p.x,p.y-2));
      replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(p.x,p.y-30),0,0));
      assertEquals(0xff446688,render().getRGB(p.x,p.y));
      assertTrue(commands.isEmpty());
    }
  }

  @Test public void pending3dInputCannotBreakRealViewDuringACameraGap() {
    var clip=ReplayFixture.clip(243);
    var tape=new PovTrack.Buffer();
    tape.put(PovTrack.CAM,0,PovFixedTest.eye());
    tape.put(PovTrack.CAM,1000,PovTrack.NONE);
    tape.put(PovTrack.CAM,2000,PovFixedTest.eye());
    clip.pov=tape.take(0,0);
    var raster=new ReplayRaster(clip.pov);
    var scene=new ReplayScene(clip);
    var playback=new ReplayPlayback(clip,0);
    replay.open(1,clip);
    playback.control('v',ReplayPlayback.REPLAY_3D,0,scene,0);
    scene.renderPixels(raster,1,900,playback);
    assertEquals(3,raster.header.get(4));
    replay.frame(raster.header.array(),raster);
    render();
    var r=replay.getBounds();
    var p=new Point(r.x+r.width/2,r.y+r.height/2);
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,p,1,0)).isConsumed());
    playback.control('v',ReplayPlayback.REAL_VIEW,0,scene,1100);
    scene.renderPixels(raster,1,1100,playback);
    assertEquals(1,raster.header.get(4));
    replay.frame(raster.header.array(),raster);
    assertEquals(0xffdaa84b,render().getRGB(r.x+3,r.y+3));
    assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,new Point(p.x+30,p.y),0,0)).isConsumed());
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,p,1,0)).isConsumed());
    cameraGestures(p);
    scene.renderPixels(raster,1,2000,playback);
    assertEquals(5,raster.header.get(4));
    replay.frame(raster.header.array(),raster);
    render();
    assertTrue(commands.isEmpty());
  }

  @Test public void explicit3dKeepsOrbitPanZoomAndReset() {
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.clear().putInt(1).put((byte)3).put((byte)2).putShort((short)1000).putInt(0);
    replay.frame(raster.header.array(),raster);
    render();
    var r=replay.getBounds();
    cameraGestures(new Point(r.x+r.width/2,r.y+r.height/2));
    assertEquals(List.of('o','m','z','r'),commands);
  }

  private void cameraGestures(Point p) {
    Point to=new Point(p.x+30,p.y+18);
    drag(p,to,0);
    drag(p,to,InputEvent.SHIFT_DOWN_MASK);
    var wheel=new java.awt.event.MouseWheelEvent(canvas,MouseEvent.MOUSE_WHEEL,0,0,
        p.x,p.y,0,false,java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL,1,1);
    assertTrue(replay.mouseWheelMoved(wheel).isConsumed());
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,p,2,0)).isConsumed());
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,p,2,0)).isConsumed());
    var reset=new MouseEvent(canvas,MouseEvent.MOUSE_CLICKED,0,0,p.x,p.y,2,false,2);
    assertTrue(replay.mouseClicked(reset).isConsumed());
  }

  @Test public void inspectUsesDisplayedFrameWithoutStoppingSeekingOrLeakingClicks() {
    open();
    ReplayRaster raster = new ReplayRaster();
    raster.targets.actor(-1, "Pilot", 10, 10);
    raster.header.put(frame(),0,12);
    raster.dot(new float[]{354,204,1},8,0xff00);
    replay.frame(raster.header.array(),raster);
    raster.reset(0,0,0,0,0,1000);
    render();
    Rectangle r = replay.getBounds();
    Point center = new Point(r.x + r.width / 2,r.y + r.height / 2);
    replay.frame(raster.header.array(),raster);
    replay.frame(raster.header.array(),raster);
    click(center,3,0);
    assertTrue(commands.isEmpty());
    BufferedImage withMenu = render();
    int menuX = center.x, menuY = center.y;
    int background = withMenu.getRGB(menuX,menuY);
    assertEquals(0xff5d5447, background);
    assertEquals(Color.BLACK.getRGB(), withMenu.getRGB(menuX,menuY + 1));
    assertEquals(0xff5d5447, withMenu.getRGB(menuX,menuY + 36));
    raster.header.putShort(6,(short) 1900);
    java.util.Arrays.fill(raster.rgb,0x446688);
    replay.frame(raster.header.array(),raster);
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
    replay.frame(raster.header.array(), raster);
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
    replay.frame(raster.header.array(),raster);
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

  @Test public void draggingOnePixelAtATimeDoesNotJumpOrSaveUntilRelease() {
    size.setSize(1920,1080);
    open();
    render();
    Rectangle r=new Rectangle(replay.getBounds());
    Point grip=new Point(r.x+r.width-4,r.y+r.height-4);
    assertTrue(replay.mousePressed(event(MouseEvent.MOUSE_PRESSED,grip,1,0)).isConsumed());
    Point p=new Point(grip);
    for(int dx=4;dx<=13;dx++){
      p.x=grip.x-dx;
      assertTrue(replay.mouseDragged(event(MouseEvent.MOUSE_DRAGGED,p,0,0)).isConsumed());
      render();
      assertEquals(r.width-dx,replay.getBounds().width);
      assertEquals(r.width-dx-4,replay.replayWidth());
      assertTrue(sizes.isEmpty());
    }
    assertTrue(replay.mouseReleased(event(MouseEvent.MOUSE_RELEASED,p,1,0)).isConsumed());
    assertEquals(1,sizes.size());
    replay.setReplayArea(sizes.get(0));
    render();
    assertEquals(r.width-13,replay.getBounds().width);
    replay.end();
    assertEquals(0,replay.replayWidth());
  }

  @Test public void enlargedFixedStillExaminesTheActorUnderTheCursor() {
    size.setSize(1530,1006);
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    replay.open(1,clip);
    replay.setReplayArea(100);
    var r=new ReplayRaster(clip.pov,true);
    r.resolution.update(1530,false,1000);
    r.sizeFor(PovFixedTest.eye());
    r.targets.actor(-1,"Pilot",10,10);
    r.dot(new float[]{820,440,1},6,0xff00);
    r.header.put(frame(),0,12);
    r.header.put(4,(byte)5);
    replay.frame(r.header.array(),r);
    assertEquals(0x00ff00,render().getRGB(820,440)&0xffffff);
    click(new Point(820,440),3,0);
    assertTrue(commands.isEmpty());
    assertEquals(0xff5d5447,render().getRGB(820,440));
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

  @Test public void recordedMouseoverStaysReadableWhenTheViewerRevealsTheControls(){
    var clip=ReplayFixture.clip(243);
    clip.pov=PovFixedTest.tape();
    clip.pov.rows(PovTrack.HOVER).add(new PovTrack.Row(0,new int[]{
        PovCapture.verb("Cast"),0,110,5,net.runelite.api.gameval.InterfaceID.MagicSpellbook.ICE_BARRAGE&65535,0}));
    replay.open(1,clip);
    var raster=new ReplayRaster();
    raster.header.put(frame(),0,12);
    raster.header.put(4,(byte)5);
    replay.frame(raster.header.array(),raster);
    var still=render();
    assertTrue(PovDetailsTest.has(still,Color.GREEN.getRGB(),40,4,110,23));
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(265,170),0,0));
    assertTrue(PovDetailsTest.has(render(),Color.GREEN.getRGB(),40,30,110,36));
    replay.mouseMoved(event(MouseEvent.MOUSE_MOVED,new Point(-5,-5),0,0));
    var back=render();
    assertTrue(PovDetailsTest.has(back,Color.GREEN.getRGB(),40,4,110,23));
    assertFalse(PovDetailsTest.has(back,Color.GREEN.getRGB(),40,30,110,36));
  }
}
