package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovLayout.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

public final class PovResizableTest {
  static int[] eye(int w, int h) {
    return new int[] {0, -2000, 2000, 0, 2048, 512, 0, 0, w, h, w, h};
  }

  static int[] geometry(int mode, int w, int h, int flags) {
    int[] a = new int[SIZE];
    a[0] = mode;
    a[1] = w;
    a[2] = h;
    a[3] = flags;
    return a;
  }

  private static Widget widget(Rectangle box, boolean hide, int sprite) {
    return (Widget)
        Proxy.newProxyInstance(
            Widget.class.getClassLoader(),
            new Class<?>[] {Widget.class},
            (o, m, a) -> {
              switch (m.getName()) {
                case "getBounds":
                  return box;
                case "isHidden":
                  return hide;
                case "getSpriteId":
                  return sprite;
                default:
                  throw new AssertionError("Unexpected HUD read: " + m.getName());
              }
            });
  }

  private static Client client(Map<Integer, Widget> widgets) {
    return (Client)
        Proxy.newProxyInstance(
            Client.class.getClassLoader(),
            new Class<?>[] {Client.class},
            (o, m, a) -> {
              switch (m.getName()) {
                case "getWidget":
                  return widgets.get((int) a[0] * 65536 + (int) a[1]);
                case "getVarbitValue":
                  return (int) a[0] == VarbitID.CHATBOX_TRANSPARENCY ? 1 : 0;
                default:
                  throw new AssertionError("Unexpected client read: " + m.getName());
              }
            });
  }

  @Test
  public void capturesOnlyGeometryAndSpriteIdsEvenWhenTheChatAndMapMove() throws Exception {
    for (int mode : new int[] {CLASSIC, MODERN}) {
      Map<Integer, Widget> widgets = new HashMap<>();
      Client c = client(widgets);
      int[] fields = new int[SIZE];
      var layout = new PovLayout(fields);
      Rectangle map = new Rectangle(65, 40, 152, 152), chat = new Rectangle(320, 220, 519, 140);
      widgets.put(mode * 65536 + 30, widget(map, false, 1178));
      widgets.put(
          mode * 65536 + (mode == CLASSIC ? 69 : 62),
          widget(new Rectangle(210, 604, 33, 36), false, 900));
      widgets.put(InterfaceID.CHATBOX * 65536 + 34, widget(chat, false, -1));
      widgets.put(InterfaceID.ORBS * 65536 + 7, widget(new Rectangle(4, 47, 57, 34), false, -1));
      widgets.put(
          InterfaceID.ORBS * 65536 + 11, widget(new Rectangle(31, 51, 26, 26), false, 1060));
      widgets.put(
          InterfaceID.ORBS * 65536 + 17, widget(new Rectangle(31, 51, 26, 26), false, 1067));
      var b = new Buffer();
      b.put(CAM, 0, eye(1200, 820));
      b.put(MINIMAP, 0, 4096, 2048);
      b.put(PANEL, 0, InterfaceID.INVENTORY, 970, 430, 190, 261, 1);
      for (int i = 0; i < 4; i++) {
        layout.read(c, mode, 1200, 820);
        b.put(LAYOUT, i * 80, fields);
      }
      widgets.put(InterfaceID.CHATBOX * 65536 + 34, widget(chat, true, -1));
      map.translate(100, 50);
      layout.read(c, mode, 1200, 820);
      b.put(LAYOUT, 500, fields);
      byte[] base = {43, 11, 8};
      byte[] packet = b.take(0, 0).encode(base);
      assertEquals(0x504f5603, ByteBuffer.wrap(packet).getInt());
      PovTrack tape = decode(packet, base);
      assertEquals(2, tape.total(LAYOUT));
      var hud = new PovHud(tape, null, "Player");
      var late = hud.resizeAt(910);
      assertFalse(late.shows(CHAT));
      assertEquals(map, late.bounds(MAP));
      var early = hud.resizeAt(499);
      assertEquals(mode == CLASSIC, early.classic());
      assertTrue(early.transparent(CLEAR_CHAT));
      assertFalse(early.transparent(CLEAR_SIDE));
      assertEquals(65, early.x(MAP));
      assertEquals(chat, early.bounds(CHAT));
      assertEquals(900, early.tabIcon(3, -1));
      assertEquals(1060, early.orbIcon(0, -1));
      assertEquals(1067, early.orbIcon(1, -1));
      assertEquals(165, hud.resizeAt(500).x(MAP));
      assertArrayEquals(packet, tape.encode(base));
    }
  }

  @Test
  public void cameraAndUiFollowTheActualViewportWithoutTheSpectatorLayout() {
    int[] camera = eye(1274, 964);
    var b = new Buffer();
    b.put(CAM, 0, camera);
    b.put(PANEL, 0, InterfaceID.WORNITEMS, 1077, 660, 190, 261, 1);
    b.put(CAM, 500, PovFixedTest.eye());
    b.put(CAM, 1000, eye(765, 503));
    b.put(PANEL, 1000, InterfaceID.INVENTORY, 568, 163, 190, 261, 1);
    b.put(CAM, 2000, eye(3840, 2160));
    var clip = ReplayFixture.clip(243);
    clip.pov = b.take(0, 0);
    var hud = new PovHud(clip.pov, null, "Player");
    var raster = new ReplayRaster(clip.pov);
    assertEquals(PovProjection.MAX_PIXELS, raster.rgb.length);
    int[] backing = raster.rgb;
    for (int time : new int[] {0, 500, 1000, 2000, 500, 0}) {
      int[] cam = clip.pov.at(CAM, time);
      raster.sizeFor(cam);
      assertTrue(PovProjection.apply(clip, raster, time, 20, 20, 0));
      assertSame(backing, raster.rgb);
      assertTrue((long) raster.width * raster.height <= PovProjection.MAX_PIXELS);
      assertEquals(raster.width, raster.targets.width);
      assertEquals(raster.height, raster.targets.height);
      assertEquals(time == 500, hud.fixedAt(time));
      float[] projected = raster.project(20 * 128, 20 * 128, 0);
      assertEquals(time == 500 ? 260 : raster.width * .5, projected[0], .02);
      assertEquals(time == 500 ? 171 : raster.height * .5, projected[1], .02);
      if (time == 500) {
        assertNull(hud.resizeAt(time));
        continue;
      }
      var layout = hud.resizeAt(time);
      assertEquals(cam[10], layout.width());
      assertFalse(layout.classic());
      assertEquals(time == 1000, layout.y(UPPER) != layout.y(LOWER));
      if (time == 0) assertEquals(1274, raster.width);
      for (int size : new int[] {360, 765, 1400, 3840}) {
        Rectangle canvas = new Rectangle(0, 0, size, size * 2 / 3);
        for (int area : new int[] {0, 10, 65, 100}) {
          var box = ReplayWindow.clientBounds(canvas, area, layout);
          assertTrue(canvas.contains(box));
          assertEquals(box.width * (double) layout.height() / layout.width(), box.height, 1.05);
        }
      }
    }
    raster.sizeFor(NONE);
    assertEquals(ReplayWindow.WIDTH, raster.width);
    assertEquals(ReplayWindow.HEIGHT, raster.height);
  }

  @Test
  public void legacyClassicAndModernHaveDifferentAnchorsAndHiddenPanels() {
    var b = new Buffer();
    b.put(CAM, 0, eye(1280, 720));
    b.put(PANEL, 0, InterfaceID.INVENTORY, 1064, 422, 190, 261, 1);
    var hud = new PovHud(b.take(0, 0), null, "Player");
    var classic = hud.resizeAt(300);
    assertTrue(classic.classic());
    assertEquals(1039, classic.x(UPPER));
    assertEquals(385, classic.y(UPPER));
    assertEquals(683, classic.y(LOWER));
    var collapsed = legacy(1280, 720, NONE, false);
    assertFalse(collapsed.shows(BACKGROUND));
    assertTrue(collapsed.shows(UPPER));
    assertTrue(collapsed.shows(LOWER));
    assertFalse(collapsed.classic());
    assertTrue(legacy(985, 605, NONE, false).y(UPPER) < 569);
  }

  @Test
  public void minimapZoomPositionTransparencyClicksAndBlackMarginsSurviveSeeks() {
    var b = new Buffer();
    int[] cam = eye(960, 640);
    cam[6] = 100;
    cam[8] = 760;
    b.put(CAM, 0, cam);
    b.put(MINIMAP, 0, 0, 1024);
    b.put(MINIMAP, 150, 4096, 2048);
    int[] a = geometry(MODERN, 960, 640, CLEAR_SIDE);
    var layout = new PovLayout(a);
    layout.box(MAP, 100, 20, 152, 152);
    layout.box(BACKGROUND, 450, 235, 204, 275);
    b.put(LAYOUT, 0, a);
    layout.box(MAP, 0, 0, 0, 0);
    layout.box(BACKGROUND, 0, 0, 0, 0);
    layout.box(CHANNELS, 150, 600, 519, 23);
    b.put(LAYOUT, 300, a);
    var tape = b.take(0, 0);
    PovHud hud = new PovHud(tape, null, "Player");
    var frame = new ReplayTargets();
    var map = new PovMinimap();
    frame.minimap = map;
    map.begin(new BufferedImage(164, 164, BufferedImage.TYPE_INT_RGB), 20, 20, null, null);
    map.actor(22, 20, false, -1);
    var image = new BufferedImage(960, 640, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    try {
      for (int t : new int[] {200, 400, 0, 400, 200}) {
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 960, 640);
        hud.paintResizable(g, 960, 640, t, frame, hud.resizeAt(t));
        assertEquals(Color.BLACK.getRGB(), image.getRGB(60, 102));
        assertEquals(Color.GREEN.getRGB(), image.getRGB(350, 410));
        if (t == 400) {
          assertEquals(Color.GREEN.getRGB(), image.getRGB(176, 96));
          assertEquals(Color.GREEN.getRGB(), image.getRGB(550, 340));
        } else {
          assertEquals(Color.WHITE.getRGB(), image.getRGB(176, 96));
          assertEquals(Color.YELLOW.getRGB(), image.getRGB(t == 0 ? 184 : 176, t == 0 ? 96 : 112));
          int green = (image.getRGB(550, 340) >> 8) & 255;
          assertTrue(green > 120 && green < 200);
        }
      }
    } finally {
      g.dispose();
    }
  }

  @Test
  public void movedAndTransparentChatRetainsTitleAndNameUntilCollapsed() {
    for (int mode : new int[] {CLASSIC, MODERN}) {
      var b = new Buffer();
      b.put(CAM, 0, eye(960, 640));
      int[] fields = geometry(mode, 960, 640, CLEAR_CHAT);
      var layout = new PovLayout(fields);
      layout.box(CHAT, 180, 210, 519, 142);
      b.put(LAYOUT, 0, fields);
      b.put(ACTION, 400, 2, 0, 0, -1, 50, 50);
      layout.box(CHAT, 0, 0, 0, 0);
      b.put(LAYOUT, 900, fields);
      var hud = new PovHud(b.take(0, 0), null, "Pilot");
      var image = new BufferedImage(960, 640, BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      try {
        int[] clean = null;
        for (int t : new int[] {0, 600, 1000, 600}) {
          g.setColor(Color.GREEN);
          g.fillRect(0, 0, 960, 640);
          hud.paintResizable(g, 960, 640, t, null, hud.resizeAt(t));
          int[] chat = image.getRGB(180, 210, 519, 142, null, 0, 519);
          if (t == 0) {
            clean = chat;
            assertTrue(
                Arrays.stream(image.getRGB(330, 247, 205, 50, null, 0, 205))
                    .anyMatch(p -> p == 0xffffd777));
            for (int offset : new int[] {135, 349})
              assertTrue(
                  Arrays.stream(image.getRGB(180 + offset, 240, 17, 65, null, 0, 17))
                      .anyMatch(p -> (p >>> 16 & 255) > 150));
            assertTrue(
                Arrays.stream(image.getRGB(190, 332, 70, 17, null, 0, 70))
                    .anyMatch(p -> p == Color.WHITE.getRGB()));
          } else if (t == 1000)
            assertTrue(Arrays.stream(chat).allMatch(p -> p == Color.GREEN.getRGB()));
          else assertArrayEquals(clean, chat);
        }
      } finally {
        g.dispose();
      }
    }
  }

  @Test
  public void movedPaperChatMatchesFixedEngravingAndPlayerPromptInBothLayouts() {
    var fixed = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var world = new BufferedImage(512, 334, BufferedImage.TYPE_INT_RGB);
    new PovHud(PovFixedTest.tape(), null, "Pilot").composeFixed(fixed, world, null, 0);
    int[] expected = fixed.getRGB(0, 338, 519, 142, null, 0, 519);
    for (int mode : new int[] {CLASSIC, MODERN}) {
      var b = new Buffer();
      b.put(CAM, 0, eye(960, 640));
      int[] fields = geometry(mode, 960, 640, 0);
      new PovLayout(fields).box(CHAT, 180, 210, 519, 142);
      b.put(LAYOUT, 0, fields);
      var hud = new PovHud(b.take(0, 0), null, "Pilot");
      var frame = new BufferedImage(960, 640, BufferedImage.TYPE_INT_RGB);
      var g = frame.createGraphics();
      try {
        hud.paintResizable(g, 960, 640, 0, null, hud.resizeAt(0));
      } finally {
        g.dispose();
      }
      assertArrayEquals(expected, frame.getRGB(180, 210, 519, 142, null, 0, 519));
    }
  }

  @Test
  public void narrowerChatsKeepInscriptionCenteredAndInsideScrollAndPromptEdges() {
    var skin = new PovFixed(PovFixedTest.tape(), new HashMap<>(), "Pilot", false);
    for (var style :
        new PovFixed.ChatStyle[] {PovFixed.ChatStyle.PAPER, PovFixed.ChatStyle.TRANSPARENT}) {
      for (int[] size :
          new int[][] {
            {519, 142, 3},
            {518, 141, 3},
            {367, 108, 3},
            {210, 86, 2},
            {132, 60, 1},
            {519, 58, 2},
            {519, 50, 1}
          }) {
        int w = size[0], h = size[1], scale = size[2];
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
          skin.chat(g, 0, 0, w, h, style);
        } finally {
          g.dispose();
        }
        int minX = w, maxX = -1, minY = h, maxY = -1;
        int right = w - 27, bottom = h - PovFixed.NAME_ROW - 1;
        for (int y = 7; y < bottom; y++) {
          int background = image.getRGB(4, y);
          for (int x = 9; x < right; x++)
            if (image.getRGB(x, y) != background) {
              minX = Math.min(minX, x);
              maxX = Math.max(maxX, x);
              minY = Math.min(minY, y);
              maxY = Math.max(maxY, y);
            }
        }
        assertEquals(68 * scale, maxX - minX, 2);
        assertTrue(minX > 9 && maxX < right - 1 && minY > 7 && maxY < bottom - 1);
        assertEquals(minX - 9, right - 1 - maxX, 1);
        assertEquals(minY - 7, bottom - 1 - maxY, 1);
      }
    }
  }

  @Test
  public void onlyVisibleChatAndChannelsBlockThePointer() {
    var g =
        new PovCapture.Gate(
            new Rectangle(0, 0, 1400, 880),
            new Rectangle(530, 33, 519, 140),
            new Rectangle(0, 857, 519, 23),
            new Rectangle(),
            new Rectangle(),
            0,
            false);
    assertFalse(g.contains(604, 40));
    assertFalse(g.contains(22, 871));
    assertTrue(g.contains(550, 774));
    assertTrue(g.contains(100, 800));
    assertFalse(g.contains(-1, 210));
    assertFalse(g.contains(1401, 10));
  }

  @Test
  public void rejectsUnknownModesAndCorruptLayoutFields() throws Exception {
    int[] a = geometry(MODERN, 1280, 720, 0);
    var b = new Buffer();
    b.put(CAM, 0, eye(1280, 720));
    for (int i : new int[] {0, 1, 2, 3, 4, 5, firstArt(), SIZE - 1}) {
      int prev = a[i];
      a[i] = Integer.MAX_VALUE;
      assertFalse(valid(a));
      b.put(LAYOUT, 0, a);
      byte[] base = {2};
      assertThrows(IOException.class, () -> decode(b.take(0, 0).encode(base), base));
      a[i] = prev;
    }
  }

  @Test
  public void orbAndStackDigitsKeepAllEightRowsInBothModes() {
    var tape = PovFixedTest.tape();
    var skin = new PovFixed(tape, new HashMap<>(), "Player", false);
    for (int count : new int[] {0, 5, 46, 57, 92, 99, 100}) {
      for (int mode : new int[] {0, MODERN, CLASSIC}) {
        var image = new BufferedImage(1090, 720, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        var layout = mode == 0 ? null : legacy(1090, 720, NONE, mode == CLASSIC);
        try {
          g.setFont(net.runelite.client.ui.FontManager.getRunescapeSmallFont().deriveFont(16f));
          g.setRenderingHint(
              java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
              java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
          int[] vital = {
            count, 99, count, 99, count * 100, count * 10, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0
          };
          skin.orbs(g, vital, layout, 0);
          for (int i = 0; i < 4; i++) {
            int x = mode == 0 ? new int[] {516, 516, 526, 548}[i] : layout.x(HP + i);
            int y = mode == 0 ? new int[] {41, 75, 107, 132}[i] : layout.y(HP + i);
            Rectangle ink = foreground(image, x, y, 28, 34);
            assertEquals(8, ink.height);
            assertEquals(17, ink.y - y);
            assertTrue(new Rectangle(x + 4, y + 16, 23, 13).contains(ink));
            if (i == 2 && (count == 57 || count == 92)) {
              int expected = count == 57 ? 0xdcff00 : 0x29ff00;
              for (int row = ink.y; row < ink.y + ink.height; row++)
                for (int col = ink.x; col < ink.x + ink.width; col++) {
                  int rgb = image.getRGB(col, row) & 0xffffff;
                  if (rgb != 0) assertEquals(expected, rgb);
                }
            }
          }
          for (int n :
              new int[] {2, 37, 18154, 99999, 239000, 9999999, 10000000, Integer.MAX_VALUE}) {
            var clear = g.getComposite();
            g.setComposite(java.awt.AlphaComposite.Clear);
            g.fillRect(0, 0, 42, 36);
            g.setComposite(clear);
            PovHud.quantity(g, n, 1, 2);
            Rectangle ink = foreground(image, 0, 0, 42, 36);
            assertEquals("quantity " + n, 8, ink.height);
            assertEquals(3, ink.y);
            assertTrue(new Rectangle(1, 2, 36, 32).contains(ink));
          }
        } finally {
          g.dispose();
        }
      }
    }
  }

  private static Rectangle foreground(BufferedImage image, int x, int y, int w, int h) {
    Rectangle result = new Rectangle(0, 0, -1, -1);
    for (int row = y; row < y + h; row++)
      for (int col = x; col < x + w; col++) {
        if ((image.getRGB(col, row) & 0xffffff) != 0) result.add(new Rectangle(col, row, 1, 1));
      }
    return result;
  }
}
