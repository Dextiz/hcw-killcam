package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.SpritePixels;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

public final class PovAttackTest {
  private static final int X = 547, Y = 205;
  private static final int RED = 0x9a1234, GREY = 0x557799, GOLD = 0xff981f;

  static int[] button(int x, int y, int width, int height, int component, boolean active) {
    int[] cells = new int[9 * 6];
    int n = 0;
    for (int i = 0; i < 9; i++) {
      int col = i % 3, row = i / 3;
      if (col == 1 && width - 12 > 60) continue;
      cells[n++] = (active ? 1150 : 1141) + i;
      cells[n++] = X + x + (col == 0 ? 0 : col == 1 ? 6 : width - 6);
      cells[n++] = Y + y + (row == 0 ? 0 : row == 1 ? 6 : height - 6);
      cells[n++] = col == 1 ? width - 12 : 6;
      cells[n++] = row == 1 ? height - 12 : 6;
      cells[n++] = component;
    }
    return Arrays.copyOf(cells, n);
  }

  static int[] legacy() {
    return java.util.stream.Stream.of(
            button(20, 45, 71, 47, 7, true), new int[] {266, X + 38, Y + 50, 34, 24, 8},
            button(99, 45, 71, 47, 11, false), new int[] {267, X + 117, Y + 50, 34, 24, 12},
            button(20, 99, 71, 47, 19, false), new int[] {252, X + 38, Y + 104, 34, 24, 20},
            button(20, 153, 150, 44, 34, false), new int[] {1748, X + 27, Y + 156, 26, 39, 35})
        .flatMapToInt(Arrays::stream)
        .toArray();
  }

  @SuppressWarnings("unchecked")
  private static <K, V> Map<K, V> field(PovHud hud, String name) throws Exception {
    var f = PovHud.class.getDeclaredField(name);
    f.setAccessible(true);
    return (Map<K, V>) f.get(hud);
  }

  static PovHud hud(int[] icons) throws Exception {
    var b = new Buffer();
    b.put(CAM, 0, PovFixedTest.eye());
    b.put(PANEL, 0, InterfaceID.COMBAT_INTERFACE, X, Y, 190, 261, 0);
    int[] worn = new int[22];
    worn[8] = 13144;
    worn[9] = 1;
    b.put(GEAR, 0, worn);
    b.put(ICONS, 0, icons);
    b.put(VITAL, 0, 5, 99, 99, 99, 9998, 1000, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0);
    var levels = new ReplayLevels();
    byte[] stats = new byte[48];
    Arrays.fill(stats, (byte) 99);
    levels.observe(0, new ReplayLevels.State(stats, 2376));
    return prepare(b.take(0, 0), levels);
  }

  static PovHud prepare(PovTrack tape, ReplayLevels levels) throws Exception {
    var hud = new PovHud(tape, levels, "Player");
    field(hud, "labels").put(13144, "Western banner 4");
    Map<Integer, BufferedImage> art = field(hud, "art");
    for (int i = 0; i < 18; i++) {
      var tile =
          new BufferedImage(
              i % 3 == 1 ? 12 : 6, i % 9 / 3 == 1 ? 12 : 6, BufferedImage.TYPE_INT_ARGB);
      var g = tile.createGraphics();
      g.setColor(new Color(i >= 9 ? RED : GREY));
      g.fillRect(0, 0, 12, 12);
      g.dispose();
      art.put(1141 + i, tile);
    }
    return hud;
  }

  static BufferedImage panel(PovHud hud) {
    return panel(hud, 0);
  }

  static BufferedImage panel(PovHud hud, int time) {
    var image = new BufferedImage(769, 507, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    hud.paint(g, 765, 503, time);
    g.dispose();
    return image.getSubimage(X + 2, Y + 2, 190, 261);
  }

  static int ink(BufferedImage image, int x, int y, int w, int h, int rgb) {
    int count = 0;
    for (int row = y; row < y + h; row++)
      for (int col = x; col < x + w; col++) if ((image.getRGB(col, row) & 0xffffff) == rgb) count++;
    return count;
  }

  @Test
  public void continuousEdgesAndCentreAtOriginalCoordinates() throws Exception {
    var im = panel(hud(legacy()));
    assertEquals(71 * 6, ink(im, 20, 45, 71, 6, RED));
    assertEquals(59 * 12, ink(im, 26, 53, 59, 12, RED));
    assertEquals(71 * 6, ink(im, 99, 45, 71, 6, GREY));
    assertEquals(71 * 6, ink(im, 20, 140, 71, 6, GREY));
    assertEquals(0, ink(im, 91, 45, 8, 47, RED));
    assertEquals(0, ink(im, 99, 99, 71, 47, GREY));
  }

  @Test
  public void asymmetricCroppedIconsUseTheCacheOriginNotTheCentre() {
    SpritePixels sprite =
        (SpritePixels)
            Proxy.newProxyInstance(
                SpritePixels.class.getClassLoader(),
                new Class<?>[] {SpritePixels.class},
                (o, m, a) -> {
                  switch (m.getName()) {
                    case "getOffsetX":
                    case "getOffsetY":
                      return 1;
                    case "getWidth":
                      return 32;
                    case "getHeight":
                      return 16;
                    case "getMaxWidth":
                      return 34;
                    case "getMaxHeight":
                      return 24;
                    default:
                      throw new AssertionError(m.getName());
                  }
                });
    Client c =
        (Client)
            Proxy.newProxyInstance(
                Client.class.getClassLoader(),
                new Class<?>[] {Client.class},
                (o, m, a) -> {
                  if (m.getName().equals("getIndexSprites")) return null;
                  if (m.getName().equals("getSprites")) return new SpritePixels[] {sprite};
                  throw new AssertionError(m.getName());
                });
    var im = new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB);
    im.setRGB(0, 0, Color.WHITE.getRGB());
    im.setRGB(31, 15, Color.BLUE.getRGB());
    var padded = PovAttack.pad(c, 266, im);
    assertEquals(34, padded.getWidth());
    assertEquals(24, padded.getHeight());
    assertEquals(Color.WHITE.getRGB(), padded.getRGB(1, 1));
    assertEquals(Color.BLUE.getRGB(), padded.getRGB(32, 16));
    assertEquals(0, padded.getRGB(32, 19));
    assertSame(padded, PovAttack.pad(null, 266, padded));
    assertSame(im, PovAttack.pad(null, 1141, im));
  }

  @Test
  public void recoversWideRetaliateCentreEvenOnOldCaptures() throws Exception {
    var im = panel(hud(legacy()));
    assertEquals(150 * 6, ink(im, 20, 153, 150, 6, GREY));
    assertEquals(150 * 6, ink(im, 20, 191, 150, 6, GREY));
    assertTrue(ink(im, 58, 161, 110, 28, GOLD) > 30);
  }

  @Test
  public void combatLevelReflectsTheHpOrbBeforeTheNextSkillsSample() throws Exception {
    var clip = ReplayPairTest.recording(true);
    clip.pov.rows(PANEL).add(new Row(0, new int[]{InterfaceID.COMBAT_INTERFACE, X, Y, 190, 261, 0}));
    clip.pov.rows(ICONS).add(new Row(0, legacy()));
    clip.pov.rows(VITAL).add(new Row(2920, new int[]{42,51,50,50,9900,1000,1,0,0,0,0,-1,-1,0,0,0}));
    byte[] stats = new byte[48];
    Arrays.fill(stats, (byte)50);
    clip.levels.observe(0, new ReplayLevels.State(stats, 1200));
    byte[] raised = stats.clone();
    raised[2] = 51;
    clip.levels.observe(3000, new ReplayLevels.State(raised, 1201));
    for (var f : clip.frames) if (f.time >= 3000) f.state.max_hp = 51;
    var hud = prepare(clip.pov, clip.levels);
    hud.roster(clip);
    int[] before = panel(hud, 2900).getRGB(20, 26, 150, 15, null, 0, 150);
    int[] after = panel(hud, 3000).getRGB(20, 26, 150, 15, null, 0, 150);
    assertFalse(Arrays.equals(before, after));
    assertArrayEquals(after, panel(hud, 2940).getRGB(20, 26, 150, 15, null, 0, 150));
    assertArrayEquals(before, panel(hud, 2900).getRGB(20, 26, 150, 15, null, 0, 150));
  }

  @Test
  public void drawsWeaponLevelAndThreeStyleNames() throws Exception {
    var im = panel(hud(legacy()));
    assertTrue("weapon", ink(im, 27, 0, 140, 25, GOLD) > 45);
    assertTrue("combat level", ink(im, 20, 26, 150, 15, GOLD) > 30);
    assertTrue("Bash", ink(im, 22, 74, 67, 16, GOLD) > 15);
    assertTrue("Pound", ink(im, 100, 74, 67, 16, GOLD) > 15);
    assertTrue("Focus", ink(im, 22, 128, 67, 16, GOLD) > 15);
    assertEquals(0, ink(im, 100, 128, 67, 16, GOLD));
  }

  @Test
  public void resizablePreservesAllTilesAfterMovingAndSeeking() throws Exception {
    var b = new Buffer();
    int[] at = {1064, 1083, 1064};
    for (int k = 0; k < 3; k++) {
      int left = at[k], top = k == 1 ? 416 : 422;
      int[] icons = legacy();
      for (int i = 0; i < icons.length; i += 6) {
        icons[i + 1] += left - X;
        icons[i + 2] += top - Y;
        if (k == 1 && icons[i + 5] == 7) icons[i] -= 9;
        if (k == 1 && icons[i + 5] == 11) icons[i] += 9;
      }
      b.put(CAM, 100 * k, PovResizableTest.eye(1280, 720));
      b.put(PANEL, 100 * k, InterfaceID.COMBAT_INTERFACE, left, top, 190, 261, 1);
      b.put(ICONS, 100 * k, icons);
    }
    var h = prepare(b.take(0, 0), null);
    for (int k : new int[] {0, 1, 2, 1, 0}) {
      var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      h.paintResizable(g, 1280, 720, 100 * k, null, h.resizeAt(100 * k));
      g.dispose();
      int left = at[k], top = k == 1 ? 416 : 422;
      assertEquals(71 * 6, ink(image, left + 20, top + 45, 71, 6, k == 1 ? GREY : RED));
      assertEquals(71 * 6, ink(image, left + 99, top + 45, 71, 6, k == 1 ? RED : GREY));
      assertEquals(150 * 6, ink(image, left + 20, top + 153, 150, 6, GREY));
      assertEquals(0, ink(image, left + 92, top + 45, 6, 47, RED));
    }
  }

  @Test
  public void specialBarIsNotInventedAndFollowsEnergyAndToggleOnSeek() throws Exception {
    var b = new Buffer();
    b.put(PANEL, 0, InterfaceID.COMBAT_INTERFACE, X, Y, 190, 261, 0);
    b.put(CAM, 0, PovFixedTest.eye());
    int[] vital = new int[16];
    vital[5] = 500;
    b.put(VITAL, 0, vital);
    b.put(ICONS, 100, PovAttack.SPECIAL_BAR, X + 22, Y + 208, 146, 12, 42);
    vital[5] = 1000;
    vital[7] = 1;
    b.put(VITAL, 200, vital);
    var h = prepare(b.take(0, 0), null);
    for (int t : new int[] {0, 100, 200, 100, 0}) {
      var image = new BufferedImage(769, 507, BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      h.paint(g, 765, 503, t);
      g.dispose();
      assertEquals(t == 0 ? 0 : t == 100 ? 73 : 146, ink(image, X + 24, Y + 221, 146, 1, 0x397d3b));
      assertEquals(t == 100 ? 73 : 0, ink(image, X + 24, Y + 221, 146, 1, 0x730606));
      assertEquals(t == 200, ink(image, X + 24, Y + 210, 146, 12, 0xffff00) > 12);
    }
  }

  private static Widget widget(int id, int type, int sprite, int width, String label) {
    return (Widget)
        Proxy.newProxyInstance(
            Widget.class.getClassLoader(),
            new Class<?>[] {Widget.class},
            (o, m, a) -> {
              switch (m.getName()) {
                case "getId":
                  return id;
                case "isSelfHidden":
                  return false;
                case "getType":
                  return type;
                case "getBounds":
                  return new Rectangle(X + 24, Y + 52, width, 12);
                case "getSpriteId":
                  return sprite;
                case "getText":
                  if (!PovAttack.styleText(id))
                    throw new AssertionError("Unexpected widget text read");
                  return label;
                default:
                  throw new AssertionError(m.getName());
              }
            });
  }

  @Test
  public void newCapturesUseOnlyKnownStyleCodesAndAllowWideCombatStrips() throws Exception {
    var capture = new PovCapture();
    var collect =
        PovCapture.class.getDeclaredMethod(
            "collect", Widget.class, int.class, Rectangle.class, int.class);
    collect.setAccessible(true);
    Rectangle panel = new Rectangle(X, Y, 190, 261);
    for (Widget widget :
        new Widget[] {
          widget(InterfaceID.CombatInterface.TITLE, 4, -1, 140, "unrelated text"),
          widget(InterfaceID.CombatInterface._0_TEXT, 4, -1, 68, "not a style"),
          widget(InterfaceID.CombatInterface._0_ICON, 5, -1, 34, null),
          widget(InterfaceID.CombatInterface._0_TEXT, 4, -1, 68, "Lunge"),
          widget(InterfaceID.CombatInterface.RETALIATE_BACK, 5, 1145, 138, null),
          widget(InterfaceID.CombatInterface.SP_EMPTY, 3, -1, 146, null),
          widget(InterfaceID.CombatInterface.SP_EMPTY, 3, -1, 1024, null),
          widget(InterfaceID.PRAYERBOOK << 16, 5, 1145, 138, null)
        }) collect.invoke(capture, widget, widget.getId() >>> 16, panel, 1);
    var count = PovCapture.class.getDeclaredField("iconCount");
    count.setAccessible(true);
    var data = PovCapture.class.getDeclaredField("icons");
    data.setAccessible(true);
    assertEquals(18, count.getInt(capture));
    int[] actual = Arrays.copyOf((int[]) data.get(capture), 18);
    assertEquals(PovAttack.captionCode("Lunge"), actual[0]);
    assertTrue(actual[0] < -1);
    assertEquals(1145, actual[6]);
    assertEquals(PovAttack.SPECIAL_BAR, actual[12]);
    var b = new Buffer();
    b.put(CAM, 0, PovFixedTest.eye());
    b.put(ICONS, 0, actual);
    byte[] base = {1, 2, 3};
    var tape = PovTrack.decode(b.take(0, 0).encode(base), base);
    int[] decoded = tape.at(ICONS, 0);
    assertArrayEquals(actual, decoded);
    assertEquals("Lunge", PovAttack.style(decoded, 8, 240));
    assertEquals("Stab", PovAttack.style(NONE, 8, 240));
    assertEquals("", PovAttack.style(new int[] {-1000000, 1, 2, 3, 4, 9}, 8, 9999));
    assertEquals(0, PovAttack.captionCode("Bash xyz"));
    assertEquals(0, PovAttack.captionCode(null));
  }
}
