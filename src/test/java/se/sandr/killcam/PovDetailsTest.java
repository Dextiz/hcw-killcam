package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.Menu;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Player;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

public class PovDetailsTest {
  static <T> T api(Class<T> type, Map<String, ?> fields) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, m, args) -> {
              if (fields.containsKey(m.getName())) return fields.get(m.getName());
              throw new AssertionError("Unexpected client read " + m.getName());
            }));
  }

  static Buffer recording() {
    var b = new Buffer();
    b.put(CAM, 0, PovFixedTest.eye());
    b.put(PANEL, 0, InterfaceID.INVENTORY, 547, 205, 190, 261, 0);
    return b;
  }

  static PovTrack saved(Buffer b) throws IOException {
    var t = b.take(0, 0);
    byte[] base = {4, 2};
    return decode(t.encode(base), base);
  }

  static BufferedImage fixed(PovTrack tape, int t) {
    var im = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    new PovHud(tape, null, "Pilot", new PovCursor(0))
        .composeFixed(im, new BufferedImage(512, 334, 1), null, t);
    return im;
  }

  static boolean has(BufferedImage i, int color, int x, int y, int w, int h) {
    return Arrays.stream(i.getRGB(x, y, w, h, null, 0, w)).anyMatch(p -> p == color);
  }

  @Test
  public void draggedStackFollowsMouseOnlyWhileDraggingAndSeeksBack() throws Exception {
    var b = recording();
    int[] inventory = new int[56];
    inventory[0] = 995;
    inventory[1] = 750;
    b.put(BAG, 0, inventory);
    var widget =
        api(
            Widget.class,
            Map.of("getId", InterfaceID.INVENTORY << 16, "getIndex", 0, "getItemId", 995));
    var fields = new HashMap<String, Object>();
    fields.put("isDraggingWidget", true);
    fields.put("getDraggedWidget", widget);
    var c = api(Client.class, fields);
    var drag = new PovDrag();
    drag.press(578, 230);
    b.put(POINTER, 200, 437, 237, 1);
    drag.read(c, b, 200, new Rectangle(547, 205, 190, 261), inventory);
    fields.put("isDraggingWidget", false);
    b.put(POINTER, 400, 437, 237, 0);
    drag.read(c, b, 400, new Rectangle(547, 205, 190, 261), inventory);
    PovTrack tape = saved(b);
    for (int t : new int[] {50, 240, 500, 240}) {
      var image = fixed(tape, t);
      assertEquals(t != 240, has(image, Color.YELLOW.getRGB(), 563, 212, 20, 13));
      assertEquals(t == 240, has(image, Color.YELLOW.getRGB(), 422, 219, 16, 13));
    }
  }

  private static BufferedImage square(int rgb) {
    var icon = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) icon.setRGB(x, y, rgb);
    return icon;
  }

  @Test
  public void actualPoisonVenomAndStaminaArtSurvivesSeekAndLayout() throws Exception {
    var b = recording();
    int[] vital = {99, 99, 92, 99, 9800, 700, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0};
    b.put(VITAL, 0, vital);
    var orbs = new PovStatus();
    var widgets = new HashMap<Integer, Widget>();
    var c =
        (Client)
            Proxy.newProxyInstance(
                Client.class.getClassLoader(),
                new Class<?>[] {Client.class},
                (o, m, a) -> {
                  if (m.getName().equals("getWidget"))
                    return widgets.get((int) a[a.length - 1] & 65535);
                  if (m.getName().equals("getVarpValue") || m.getName().equals("getVarbitValue"))
                    return 0;
                  throw new AssertionError(m.getName());
                });
    for (int i = 0; i < 3; i++) {
      widgets.put(
          11,
          api(
              Widget.class,
              Map.of("getSpriteId", new int[] {1061, 1102, 1060}[i], "isHidden", false)));
      widgets.put(
          33, api(Widget.class, Map.of("getSpriteId", i == 1 ? 1092 : 1070, "isHidden", false)));
      orbs.read(c, b, i * 300);
    }
    var tape = saved(b);
    var art = new HashMap<Integer, BufferedImage>();
    var skin = new PovFixed(tape, art, "Pilot", false);
    assertTrue(art.containsKey(1102) && art.containsKey(1092));
    art.put(1061, square(Color.GREEN.getRGB()));
    art.put(1102, square(Color.CYAN.getRGB()));
    art.put(1060, square(Color.RED.getRGB()));
    art.put(1092, square(Color.MAGENTA.getRGB()));
    art.put(1070, square(Color.WHITE.getRGB()));
    for (var layout : new PovLayout[] {null, PovLayout.legacy(900, 620, NONE, true)}) {
      for (int time : new int[] {50, 330, 680, 330}) {
        var im = new BufferedImage(900, 620, BufferedImage.TYPE_INT_RGB);
        var g = im.createGraphics();
        try {
          skin.orbs(g, vital, layout, time);
        } finally {
          g.dispose();
        }
        int hx = layout == null ? 516 : layout.x(PovLayout.HP),
            hy = layout == null ? 41 : layout.y(PovLayout.HP);
        int rx = layout == null ? 526 : layout.x(PovLayout.RUN),
            ry = layout == null ? 107 : layout.y(PovLayout.RUN);
        assertEquals(
            (time == 50 ? Color.GREEN : time == 330 ? Color.CYAN : Color.RED).getRGB(),
            im.getRGB(hx + 40, hy + 17));
        assertEquals(
            (time == 330 ? Color.MAGENTA : Color.WHITE).getRGB(), im.getRGB(rx + 40, ry + 17));
      }
    }
  }

  private static Widget component(
      int group, int child, int kind, Rectangle box, int id, String digits) {
    return api(
        Widget.class,
        Map.ofEntries(
            Map.entry("getId", group << 16 | child),
            Map.entry("getType", kind),
            Map.entry("getBounds", box),
            Map.entry("isHidden", false),
            Map.entry("getSpriteId", id),
            Map.entry("getItemId", -1),
            Map.entry("getText", digits),
            Map.entry("getTextColor", 0x51afff),
            Map.entry("getOpacity", 0),
            Map.entry("getTextShadowed", true),
            Map.entry("getFontId", 496),
            Map.entry("getXTextAlignment", 0),
            Map.entry("getYTextAlignment", 1),
            Map.entry("getChildren", new Widget[0])));
  }

  static Client widgets(Map<Integer, Widget> source) {
    return (Client)
        Proxy.newProxyInstance(
            Client.class.getClassLoader(),
            new Class<?>[] {Client.class},
            (o, m, a) -> {
              if (m.getName().equals("getWidget"))
                return source.get(a.length == 1 ? (int) a[0] : ((int) a[0] << 16) | (int) a[1]);
              throw new AssertionError(m.getName());
            });
  }

  @Test
  public void visibleXpDigitsAndIconsMoveTogetherAndDisappearWhenHidden() throws Exception {
    var b = recording();
    var xp = new PovNumbers();
    var seen = new HashMap<Integer, Widget>();
    var c = widgets(seen);
    for (int t : new int[] {0, 120, 240, 480}) {
      int y = t == 120 ? 116 : 84;
      if (t == 120 || t == 240) {
        var box = new Rectangle(345, y, 66, 21);
        Widget[] children = {
          component(InterfaceID.XP_DROPS, 18, 4, box, 0, "1,240"),
          component(InterfaceID.XP_DROPS, 18, 5, new Rectangle(320, y, 20, 20), 197, ""),
          component(InterfaceID.XP_DROPS, 18, 4, new Rectangle(160, y, 70, 20), 0, "sensitive 82")
        };
        seen.put(
            InterfaceID.XpDrops.DROPS_0,
            api(
                Widget.class,
                Map.of(
                    "getId",
                    InterfaceID.XpDrops.DROPS_0,
                    "isHidden",
                    false,
                    "getChildren",
                    children,
                    "getOpacity",
                    0)));
      } else seen.clear();
      xp.read(c, b, t);
    }
    var tape = saved(b);
    var art = new HashMap<Integer, BufferedImage>();
    PovNumbers.reserve(tape, art, new HashMap<>());
    assertTrue(art.containsKey(197));
    art.put(197, square(Color.MAGENTA.getRGB()));
    for (int time : new int[] {80, 140, 270, 500, 140}) {
      var im = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      try {
        PovNumbers.paint(tape.sample(time), g, art, Map.of());
      } finally {
        g.dispose();
      }
      int y = time == 140 ? 116 : 84;
      boolean visible = time == 140 || time == 270;
      assertEquals(visible, has(im, Color.MAGENTA.getRGB(), 320, y, 20, 20));
      assertEquals(visible, has(im, 0xff51afff, 345, y, 66, 21));
      assertFalse(has(im, 0xff51afff, 160, y, 70, 21));
      assertEquals(visible, has(fixed(tape, time), 0xff51afff, 345, y, 66, 21));
    }
  }

  @Test
  public void visibleBuffBarReplaysTimerAndIconAndClearsOnSensitiveScreen() throws Exception {
    var capture = new PovCapture();
    var b = capture.recording();
    b.put(CAM, 0, PovFixedTest.eye());
    Widget[] children = {
      component(InterfaceID.BUFF_BAR, 6, 5, new Rectangle(24, 56, 24, 24), 1092, ""),
      component(InterfaceID.BUFF_BAR, 6, 4, new Rectangle(22, 80, 40, 16), 0, "1:32"),
      component(InterfaceID.CHATBOX, 6, 4, new Rectangle(81, 80, 40, 16), 0, "926")
    };
    var seen =
        Map.of(
            InterfaceID.BuffBar.BUFFS,
            api(
                Widget.class,
                Map.of(
                    "getId",
                    InterfaceID.BuffBar.BUFFS,
                    "isHidden",
                    false,
                    "getChildren",
                    children,
                    "getOpacity",
                    0)));
    new PovNumbers().read(widgets(seen), b, 80);
    capture.suspend(320);
    var tape = saved(b);
    var art = new HashMap<Integer, BufferedImage>();
    var items = new HashMap<Long, BufferedImage>();
    PovNumbers.reserve(tape, art, items);
    assertTrue(items.containsKey(PovHud.key(12625, 1)));
    var image = fixed(tape, 180);
    assertTrue(has(image, 0xff51afff, 22, 80, 40, 16));
    assertFalse(has(image, 0xff51afff, 81, 80, 40, 16));
    assertFalse(has(fixed(tape, 400), 0xff51afff, 22, 80, 40, 16));
  }

  static MenuEntry playerOption(Player target, String verb, MenuAction action) {
    return api(MenuEntry.class, Map.of("getOption", verb, "getType", action, "getPlayer", target));
  }

  static Client menuClient(MenuEntry... entries) {
    var menu =
        api(
            Menu.class,
            Map.of(
                "getMenuX",
                80,
                "getMenuY",
                90,
                "getMenuWidth",
                255,
                "getMenuHeight",
                22 + 15 * entries.length,
                "getMenuEntries",
                entries));
    return api(
        Client.class,
        Map.of(
            "getMenu",
            menu,
            "getMenuScroll",
            0,
            "isMouseoverTextEnabled",
            true,
            "getLocalPlayer",
            api(Player.class, Map.of("getCombatLevel", 80))));
  }

  @Test
  public void menuNamesComeOnlyFromTheRecordedRosterAndLevelsFollowTheTarget() throws Exception {
    var b = recording();
    Player p = api(Player.class, Map.of("getCombatLevel", 109));
    var c =
        menuClient(
            playerOption(p, "Follow", MenuAction.PLAYER_SECOND_OPTION),
            playerOption(p, "Attack", MenuAction.PLAYER_FIRST_OPTION));
    var gate =
        new PovCapture.Gate(
            new Rectangle(0, 0, 500, 330), new Rectangle(), new Rectangle(), new Rectangle(), 0);
    var capture = new PovOptions.Capture(a -> a == p ? 31 : -1);
    capture.menu(c, b, 120, gate);
    var tape = saved(b);
    var clip = ReplayFixture.clip(243);
    clip.names.remember(31, "Opponent", 109);
    var hud = new PovHud(tape, null, "Pilot", new PovCursor(0));
    hud.roster(clip);
    var frame = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    hud.composeFixed(frame, new BufferedImage(512, 334, 1), null, 170);
    assertTrue(has(frame, Color.WHITE.getRGB(), 133, 106, 65, 16));
    assertTrue(has(frame, Color.RED.getRGB(), 182, 106, 115, 16));
    assertTrue(has(frame, Color.RED.getRGB(), 182, 123, 115, 16));
    assertFalse(has(fixed(tape, 170), Color.RED.getRGB(), 182, 106, 115, 16));
    assertFalse(has(frame, Color.GREEN.getRGB(), 182, 106, 115, 16));
  }

  @Test
  public void visibleMouseoverKeepsNpcAndOptionCountAndClearsOnHide() throws Exception {
    NPCComposition comp = api(NPCComposition.class, Map.of("getId", 2042, "getName", "Zulrah"));
    NPC n = api(NPC.class, Map.of("getTransformedComposition", comp, "getCombatLevel", 725));
    var option =
        api(
            MenuEntry.class,
            Map.of("getOption", "Attack", "getType", MenuAction.NPC_SECOND_OPTION, "getNpc", n));
    var cancel = api(MenuEntry.class, Map.of("getOption", "Cancel", "getType", MenuAction.CANCEL));
    var walk = api(MenuEntry.class, Map.of("getOption", "Walk here", "getType", MenuAction.WALK));
    var c = menuClient(cancel, walk, option);
    var b = recording();
    var cap = new PovOptions.Capture(a -> -1);
    cap.hover(c, b, 40);
    cap.hover(api(Client.class, Map.of("isMouseoverTextEnabled", false)), b, 190);
    var tape = saved(b);
    var labels = new PovOptions(tape, Map.of());
    labels.load(api(Client.class, Map.of("getNpcDefinition", comp)), 0);
    for (int t : new int[] {50, 250, 50}) {
      var im = new BufferedImage(600, 150, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      try {
        labels.paintHover(g, tape.sample(t));
      } finally {
        g.dispose();
      }
      assertEquals(t == 50, has(im, Color.YELLOW.getRGB(), 40, 4, 94, 25));
      assertEquals(t == 50, has(im, Color.RED.getRGB(), 75, 4, 115, 25));
      assertEquals(t == 50, has(im, Color.WHITE.getRGB(), 188, 4, 125, 25));
    }
  }

  @Test
  public void mapUsesRecordedDotStyleWithoutCapturingNamesOrConsultingTheViewer() throws Exception {
    var b = recording();
    var friend = api(Player.class, Map.of("isFriend", true));
    var clan =
        api(
            Player.class,
            Map.of(
                "isFriend",
                false,
                "getTeam",
                0,
                "isFriendsChatMember",
                false,
                "isClanMember",
                true));
    var team = api(Player.class, Map.of("isFriend", false, "getTeam", 4));
    var chat =
        api(Player.class, Map.of("isFriend", false, "getTeam", 0, "isFriendsChatMember", true));
    var dots = new PovDots();
    var party = new java.util.IdentityHashMap<Player, Integer>();
    party.put(friend, 6);
    party.put(clan, 7);
    party.put(team, 8);
    party.put(chat, 9);
    b.put(MINIMAP, 0, 0, 1024);
    dots.read(party, 4, b, 100);
    dots.read(Map.of(), 4, b, 500);
    var tape = saved(b);
    var map = new PovMinimap();
    var image = new BufferedImage(765, 503, BufferedImage.TYPE_INT_RGB);
    var art = new HashMap<Integer, BufferedImage>();
    for (int i = 2; i <= 6; i++) art.put(PovFixed.sprite(300, i), square(0xff001100 + i));
    for (int t : new int[] {50, 150, 600, 150}) {
      map.begin(new BufferedImage(164, 164, 1), 20, 20, null, null);
      for (int i = 0; i < 4; i++) map.actor(22 + i * 3, 20, true, 6 + i);
      var g = image.createGraphics();
      try {
        PovMinimap.paint(g, art, tape.sample(t), map, null);
      } finally {
        g.dispose();
      }
      for (int i = 0; i < 4; i++)
        assertEquals(
            0xff001100 + (t == 150 ? new int[] {3, 6, 4, 5}[i] : 2),
            image.getRGB(650 + 12 * i, 84));
    }
  }

  @Test
  public void cacheTreesTurnWithTheMapWhileLandmarkIconsRemainUpright() throws Exception {
    var definition =
        new se.sandr.killcam.cache.definitions.loaders.ObjectLoader()
            .load(22, new byte[] {68, 0, 1, 82, 0, 13, 14, 2, 15, 2, 0});
    var tree =
        api(
            net.runelite.api.IndexedSprite.class,
            Map.of(
                "getPixels",
                new byte[] {1, 0, 0, 2},
                "getPalette",
                new int[] {0, 0x451729, 0x097822},
                "getWidth",
                2,
                "getHeight",
                2,
                "getOriginalWidth",
                2,
                "getOriginalHeight",
                2,
                "getOffsetX",
                0,
                "getOffsetY",
                0));
    var marker = new BufferedImage(3, 3, 2);
    marker.setRGB(1, 0, 0xff3333e1);
    marker.setRGB(1, 2, 0xffbb2144);
    var icon =
        api(
            net.runelite.api.SpritePixels.class,
            Map.of("getWidth", 3, "getHeight", 3, "toBufferedImage", marker));
    var client =
        api(
            Client.class,
            Map.of(
                "getMapScene",
                new net.runelite.api.IndexedSprite[] {null, tree},
                "getMapElementConfig",
                api(net.runelite.api.worldmap.MapElementConfig.class, Map.of("getMapIcon", icon))));
    var details = new PovMapArt();
    details.add(client, definition, 25, 20, 22, 20);
    var atlas = new BufferedImage(164, 164, 1);
    var pen = atlas.createGraphics();
    try {
      details.terrain(pen, 4);
    } finally {
      pen.dispose();
    }
    var map = new PovMinimap();
    map.begin(atlas, 20, 20, null, details);
    var b = recording();
    b.put(MINIMAP, 0, 0, 1024);
    b.put(MINIMAP, 100, 4096, 1024);
    var tape = saved(b);
    for (int t : new int[] {50, 150, 50}) {
      var img = new BufferedImage(765, 503, 1);
      var g = img.createGraphics();
      try {
        PovMinimap.paint(g, Map.of(), tape.sample(t), map, null);
      } finally {
        g.dispose();
      }
      int mx = t == 50 ? 650 : 642, my = t == 50 ? 84 : 92;
      assertEquals(0xff3333e1, img.getRGB(mx, my - 1));
      assertEquals(0xffbb2144, img.getRGB(mx, my + 1));
      assertTrue(has(img, 0xff451729, t == 50 ? 660 : 640, t == 50 ? 82 : 102, 4, 4));
      assertTrue(has(img, 0xff097822, t == 50 ? 660 : 640, t == 50 ? 82 : 102, 4, 4));
    }
  }

  @Test
  public void activePrayerFollowsTheRecordedIconEvenInAReorderedPrayerBook() throws Exception {
    var b = recording();
    int[] vital = {99, 99, 63, 99, 9800, 700, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0};
    b.put(PANEL, 1, InterfaceID.PRAYERBOOK, 547, 205, 190, 261, 0);
    b.put(ICONS, 1, 129, 620, 242, 30, 30, 9, 127, 550, 216, 30, 30, 27);
    b.put(VITAL, 1, vital.clone());
    vital[8] = 1 << net.runelite.api.Prayer.PROTECT_FROM_MELEE.ordinal();
    b.put(VITAL, 200, vital.clone());
    vital[8] = 0;
    b.put(VITAL, 400, vital);
    var tape = saved(b);
    var off = fixed(tape, 100);
    var on = fixed(tape, 210);
    assertFalse(
        Arrays.equals(
            off.getRGB(620, 242, 30, 30, null, 0, 30), on.getRGB(620, 242, 30, 30, null, 0, 30)));
    assertArrayEquals(
        off.getRGB(550, 216, 30, 30, null, 0, 30), on.getRGB(550, 216, 30, 30, null, 0, 30));
    assertArrayEquals(
        off.getRGB(620, 242, 30, 30, null, 0, 30),
        fixed(tape, 450).getRGB(620, 242, 30, 30, null, 0, 30));
    assertArrayEquals(
        on.getRGB(620, 242, 30, 30, null, 0, 30),
        fixed(tape, 210).getRGB(620, 242, 30, 30, null, 0, 30));
  }

  @Test
  public void visibleTooltipsUseOnlyKnownSpellsLevelsAndRuneCounters() throws Exception {
    var b = recording();
    int spell = InterfaceID.MagicSpellbook.ICE_BARRAGE & 65535;
    int[] icons = {378, 566, 401, 24, 24, spell};
    b.put(PANEL, 1, InterfaceID.MAGIC_SPELLBOOK, 547, 205, 190, 261, 0);
    b.put(ICONS, 1, icons);
    var seen = new HashMap<Integer, Widget>();
    var book = new PovBooks.Capture();
    var c = widgets(seen);
    int id = InterfaceID.MagicSpellbook.TOOLTIP;
    Widget[] children = {
      component(
          InterfaceID.MAGIC_SPELLBOOK,
          id & 65535,
          4,
          new Rectangle(550, 210, 166, 16),
          0,
          "Level 94: text must not be copied"),
      component(
          InterfaceID.MAGIC_SPELLBOOK,
          id & 65535,
          4,
          new Rectangle(575, 270, 34, 16),
          0,
          "<col=ff0000>2/6</col>"),
      component(
          InterfaceID.MAGIC_SPELLBOOK,
          id & 65535,
          4,
          new Rectangle(620, 270, 34, 16),
          0,
          "1,000/4"),
      component(
          InterfaceID.MAGIC_SPELLBOOK,
          id & 65535,
          4,
          new Rectangle(660, 270, 34, 16),
          0,
          "not a value")
    };
    seen.put(
        id,
        api(
            Widget.class,
            Map.of(
                "getId",
                id,
                "getType",
                0,
                "isHidden",
                false,
                "getChildren",
                children,
                "getStaticChildren",
                new Widget[0],
                "getBounds",
                new Rectangle(548, 208, 187, 86))));
    book.read(c, b, 145, InterfaceID.MAGIC_SPELLBOOK, icons, icons.length, 568, 408);
    seen.clear();
    book.read(c, b, 490, InterfaceID.MAGIC_SPELLBOOK, icons, icons.length, 568, 408);
    var tape = saved(b);
    var img = fixed(tape, 220);
    assertTrue(has(img, 0xffff981f, 549, 210, 183, 25));
    assertTrue(has(img, Color.RED.getRGB(), 550, 248, 184, 45));
    assertTrue(has(img, Color.GREEN.getRGB(), 550, 248, 184, 45));
    assertFalse(has(fixed(tape, 520), 0xffff981f, 549, 210, 183, 25));
    assertFalse(has(fixed(tape, 40), 0xffff981f, 549, 210, 183, 25));
    assertEquals("Ice Barrage", PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, spell, 378));
    assertEquals("Protect from Melee", PovLabels.name(InterfaceID.PRAYERBOOK, 26, 129));
    assertNull(PovLabels.name(InterfaceID.BANKMAIN, spell, 378));
    assertNull(PovLabels.name(InterfaceID.MAGIC_SPELLBOOK, 9999, 378));
  }

  private static ReplayClip oldPlayerMenu(boolean overlap, int clickX) throws Exception {
    var clip = new ReplayClip();
    clip.origin = new ReplayClip.Location(0, 0, 100, 100, null);
    var state = new KillCamRuntime.State();
    state.actor = new KillCamRuntime.ActorData();
    state.actor.x = state.actor.y = 100;
    clip.frames.add(new ReplayClip.Frame(0, 0, state));
    var other = new KillCamRuntime.ActorData();
    other.x = 101;
    other.y = 100;
    var m = new ReplayCrowd.Member(4, -2, other);
    clip.crowd.addVisibleFrame(
        0,
        overlap
            ? java.util.List.of(m, new ReplayCrowd.Member(5, -3, other))
            : java.util.List.of(m));
    clip.names.remember(4, "Pilot", 110);
    var b = recording();
    b.put(CLICKS, 40, clickX, 130, 3);
    b.put(MENU, 80, clickX - 100, 130, 200, 97, 0, 2, 0, 0, 1, 0, 0, 36, 0, 0, 37, 0, 0, 18, 0, 0);
    b.put(POINTER, 150, 15, 12, 0);
    b.put(MENU, 600, NONE);
    clip.pov = saved(b);
    return clip;
  }

  private static PovLegacyMenu legacy(ReplayClip clip, int t) {
    return PovLegacyMenu.resolve(
        clip,
        t,
        new ReplayMotion(clip, false),
        new ReplayMotion(clip, true),
        new ReplayCrowdMotion(clip),
        null,
        Map.of());
  }

  @Test
  public void oldMenusUseOneUnambiguousActorAtTheOriginalClickOrOnlyTheVerb() throws Exception {
    var clip = oldPlayerMenu(false, 360);
    var hit = legacy(clip, 380);
    assertNotNull(hit);
    assertEquals("Pilot", hit.name);
    assertEquals(110, hit.level);
    assertTrue(hit.accepts(PovCapture.verb("Attack")));
    assertTrue(hit.accepts(PovCapture.verb("Follow")));
    assertFalse(hit.accepts(PovCapture.verb("Walk here")));
    assertFalse(hit.accepts(PovCapture.verb("Cancel")));
    assertNull(legacy(clip, 730));
    assertNull(legacy(oldPlayerMenu(true, 360), 100));
    assertNull(legacy(oldPlayerMenu(false, 140), 180));
    clip.fromRelay = true;
    assertNull(legacy(clip, 280));
  }

  @Test
  public void namedSpellAndPrayerButtonsUseInterfaceIdsNotFreeText() throws Exception {
    var b = recording();
    var cap = new PovOptions.Capture(a -> -1);
    var cancel = api(MenuEntry.class, Map.of("getOption", "Cancel", "getType", MenuAction.CANCEL));
    var cast =
        api(
            MenuEntry.class,
            Map.of(
                "getOption",
                "Cast",
                "getType",
                MenuAction.WIDGET_TARGET,
                "getParam1",
                InterfaceID.MagicSpellbook.ICE_BARRAGE));
    var prayer =
        api(
            MenuEntry.class,
            Map.of(
                "getOption",
                "Activate",
                "getType",
                MenuAction.CC_OP,
                "getParam1",
                InterfaceID.Prayerbook.PRAYER4));
    b.put(PANEL, 0, InterfaceID.MAGIC_SPELLBOOK, 547, 205, 190, 261, 0);
    cap.hover(menuClient(cancel, cast), b, 20);
    b.put(PANEL, 100, InterfaceID.PRAYERBOOK, 547, 205, 190, 261, 0);
    b.put(ICONS, 100, 129, 620, 242, 30, 30, InterfaceID.Prayerbook.PRAYER4 & 65535);
    cap.hover(menuClient(cancel, prayer), b, 120);
    var tape = saved(b);
    var hud = new PovOptions(tape, Map.of());
    for (int t : new int[] {50, 160, 50}) {
      var img = new BufferedImage(330, 48, 1);
      var g = img.createGraphics();
      try {
        hud.paintHover(g, tape.sample(t));
      } finally {
        g.dispose();
      }
      assertTrue(has(img, 0xff00ff00, 65, 4, 126, 25));
    }
  }

  @Test
  public void extremeXpLayerCantEvictTheMenuCameraOrOtherSmallDetails() throws Exception {
    var b = recording();
    b.put(STATUS, 10, 1061, 1067, 1063, 1068, 1065, 1092, 1607, 1610);
    b.put(MENU, 20, 20, 20, 168, 52, 0, 2, 0, 0, 18, 0, 0);
    b.put(OPTIONS, 20, 94, 2, 14707, 558, 0, 0, 0);
    int[] dense = new int[PovNumbers.MAX];
    for (int i = 0; i < dense.length; i += PovNumbers.STEP) {
      dense[i] = -142;
      dense[i + 1] = 15 << 16 | 120;
      dense[i + 2] = 36 << 16 | 16;
      dense[i + 3] = -1;
    }
    for (int i = 0; i < 700; i++) {
      dense[1] = 15 << 16 | (700 - i);
      b.put(DROPS, i * 20, dense);
    }
    var tape = saved(b);
    assertTrue(tape.hasCamera());
    assertEquals(7, tape.at(OPTIONS, 120).length);
    assertEquals(8, tape.at(STATUS, 120).length);
    assertTrue(tape.bytes < MAX_FILE);
    assertTrue(tape.total(DROPS) > 0 && tape.total(DROPS) < 700);
    assertEquals(1, (short) tape.at(DROPS, 14000)[1]);
  }

  @Test
  public void prayerTotalTracksTheRecordedOrbBesideTheNativeStar() throws Exception {
    var b = recording();
    b.put(PANEL, 1, InterfaceID.PRAYERBOOK, 547, 205, 190, 261, 0);
    b.put(ICONS, 1, 651, 608, 443, 17, 18, InterfaceID.Prayerbook.LEVEL & 65535);
    b.put(VITAL, 1, 99, 99, 88, 99, 9700, 750, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0);
    b.put(VITAL, 200, 99, 99, 0, 99, 9700, 750, 1, 0, 0, 0, 0, -1, -1, 0, 1, 0);
    b.put(ICONS, 300, NONE);
    var tape = saved(b);
    var full = fixed(tape, 100);
    assertTrue(has(full, Color.YELLOW.getRGB(), 626, 441, 58, 22));
    assertFalse(
        Arrays.equals(
            full.getRGB(626, 441, 58, 22, null, 0, 58),
            fixed(tape, 250).getRGB(626, 441, 58, 22, null, 0, 58)));
    assertFalse(has(fixed(tape, 310), Color.YELLOW.getRGB(), 626, 441, 58, 22));
  }

  @Test
  public void menuAcceptsColouredKnownActionsWithoutCopyingPluginText() throws Exception {
    var b = recording();
    var p = api(Player.class, Map.of("getCombatLevel", 102));
    var c =
        menuClient(
            playerOption(p, "<col=eeaa66>Follow</col>", MenuAction.PLAYER_SECOND_OPTION),
            playerOption(p, "<col=ff0000>Private entry</col>", MenuAction.PLAYER_FIRST_OPTION),
            playerOption(p, "<col=ffff00>Attack</col>", MenuAction.PLAYER_FIRST_OPTION));
    var gate =
        new PovCapture.Gate(
            new Rectangle(0, 0, 500, 330), new Rectangle(), new Rectangle(), new Rectangle(), 0);
    var cap = new PovOptions.Capture(a -> 151);
    cap.hover(c, b, 40);
    cap.menu(c, b, 100, gate);
    var tape = saved(b);
    assertArrayEquals(new int[] {2, 1, 80, 1, 151, 102}, tape.at(HOVER, 60));
    var menu = tape.at(MENU, 120);
    assertEquals(11, menu.length);
    assertEquals(PovCapture.verb("Attack"), menu[5]);
    assertEquals(PovCapture.verb("Follow"), menu[8]);
  }

  @Test
  public void oldMenuDoesNotGuessAtTheActorLimitOrWhenAnActionIsRepeated() throws Exception {
    var clip = oldPlayerMenu(false, 360);
    var members = new java.util.ArrayList<ReplayCrowd.Member>();
    members.add(clip.crowd.frames.get(0).members[0]);
    for (int i = 1; i < ReplayCrowd.PLAYER_LIMIT; i++) {
      var a = new KillCamRuntime.ActorData();
      a.x = 112;
      a.y = 91;
      members.add(new ReplayCrowd.Member(i + 5, -1, a));
    }
    clip.crowd.frames.clear();
    clip.crowd.addVisibleFrame(0, members);
    assertNull(legacy(clip, 120));
    var other = oldPlayerMenu(false, 360);
    other.pov.at(MENU, 120)[8] = PovCapture.verb("Attack");
    assertNull(legacy(other, 120));
  }

  @Test
  public void colouredXpTextRetainsItsNumericValueAndExplicitColourOnly() throws Exception {
    var b = recording();
    int slot = InterfaceID.XpDrops.DROPS_1;
    Widget[] children = {
      component(
          InterfaceID.XP_DROPS,
          slot & 65535,
          4,
          new Rectangle(320, 130, 80, 20),
          0,
          "<col=fec064>+1,235</col>"),
      component(
          InterfaceID.XP_DROPS,
          slot & 65535,
          4,
          new Rectangle(20, 130, 80, 20),
          0,
          "<col=ee9801>Player 82</col>"),
      component(
          InterfaceID.XP_DROPS,
          slot & 65535,
          4,
          new Rectangle(20, 140, 80, 20),
          0,
          "<col=foobar>22</col>")
    };
    var client =
        widgets(
            Map.of(
                slot,
                api(
                    Widget.class,
                    Map.of(
                        "getId",
                        slot,
                        "isHidden",
                        false,
                        "getChildren",
                        children,
                        "getOpacity",
                        0))));
    new PovNumbers().read(client, b, 65);
    var tape = saved(b);
    var row = tape.at(DROPS, 90);
    assertEquals(5, row.length);
    assertEquals(-1236, row[0]);
    assertTrue(has(fixed(tape, 100), 0xfffec064, 320, 130, 80, 20));
  }

  @Test
  public void visiblePrayerButtonsWinOverATickOfStalePrayerState() throws Exception {
    var b = recording();
    b.put(PANEL, 1, InterfaceID.PRAYERBOOK, 547, 205, 190, 261, 0);
    int glow = net.runelite.api.gameval.SpriteID.Prayerglow.ACTIVATED;
    b.put(ICONS, 1, glow, 618, 240, 34, 34, 9, 129, 620, 242, 30, 30, 9, 127, 550, 216, 30, 30, 27);
    b.put(VITAL, 1, 99, 99, 65, 99, 9300, 800, 0, 0, 1 << 16, 0, 0, -1, -1, 0, 0, 0);
    b.put(VITAL, 100, 99, 99, 65, 99, 9300, 800, 0, 0, 0, 0, 0, -1, -1, 0, 0, 0);
    b.put(TOOLTIP, 1, InterfaceID.PRAYERBOOK, 27, 127, 548, 398, 186, 42, 37);
    b.put(
        ICONS, 200, 129, 620, 242, 30, 30, 9, glow, 548, 214, 34, 34, 27, 127, 550, 216, 30, 30,
        27);
    var tape = saved(b);
    var stale = fixed(tape, 20);
    var withoutMask = fixed(tape, 100);
    assertArrayEquals(
        withoutMask.getRGB(547, 205, 190, 261, null, 0, 190),
        stale.getRGB(547, 205, 190, 261, null, 0, 190));
    assertFalse(has(stale, Color.GREEN.getRGB(), 548, 412, 186, 28));
    assertTrue(has(fixed(tape, 210), Color.GREEN.getRGB(), 548, 412, 186, 28));
  }

  @Test
  public void scrollingKeepsLocalPlayersButExportsOnlyVisibleCommands() throws Exception {
    Player p1 = api(Player.class, Map.of("getCombatLevel", 78));
    Player p2 = api(Player.class, Map.of("getCombatLevel", 81));
    var entries =
        new MenuEntry[] {
          playerOption(p1, "Trade with", MenuAction.PLAYER_SECOND_OPTION),
          playerOption(p1, "Follow", MenuAction.PLAYER_SECOND_OPTION),
          playerOption(p2, "Attack", MenuAction.PLAYER_FIRST_OPTION),
          playerOption(p1, "Attack", MenuAction.PLAYER_FIRST_OPTION)
        };
    var menu =
        api(
            Menu.class,
            Map.of(
                "getMenuX",
                80,
                "getMenuY",
                90,
                "getMenuWidth",
                255,
                "getMenuHeight",
                52,
                "getMenuEntries",
                entries));
    var c = api(Client.class, Map.of("getMenu", menu, "getMenuScroll", 1, "getLocalPlayer", p1));
    var b = recording();
    var gate =
        new PovCapture.Gate(
            new Rectangle(0, 0, 500, 330), new Rectangle(), new Rectangle(), new Rectangle(), 0);
    new PovOptions.Capture(a -> a == p1 ? 9 : 10).menu(c, b, 40, gate);
    var tape = saved(b);
    assertArrayEquals(new int[] {78, 1, 10, 81, 1, 9, 78}, tape.at(OPTIONS, 50));
    assertEquals(11, tape.at(MENU, 50).length);
    byte[] base = ReplayCodec.encodePrivate(ReplayFixture.clip(243));
    var packet = RealViewPacket.read(RealViewPacket.encode(base, tape, ReplayCodec.LIMIT));
    var client = PovTrack.decode(packet.companion, base);
    assertArrayEquals(new int[] {78, 0, 0, 0, 0, 0, 0}, client.at(OPTIONS, 50));
    assertEquals(52, client.at(MENU, 50)[3]);
    assertEquals(0, client.at(MENU, 50)[4]);
  }

  @Test
  public void oldStaminaTimerNeverBorrowsTheRunOrbOrChangesTheXpGlyph() throws Exception {
    var b = recording();
    b.put(
        BUFFS,
        0,
        1092,
        14 << 16 | 44,
        24 << 16 | 24,
        -1,
        0,
        -133,
        41 << 16 | 44,
        42 << 16 | 24,
        -1,
        2048 | 1024 | 16);
    b.put(DROPS, 0, 1092, 110 << 16 | 44, 24 << 16 | 24, -1, 0);
    b.put(BUFFS, 320, NONE);
    var tape = saved(b);
    var art = new HashMap<Integer, BufferedImage>();
    art.put(1092, square(Color.MAGENTA.getRGB()));
    var stacks = Map.of(PovHud.key(12625, 1), square(Color.ORANGE.getRGB()));
    for (int t : new int[] {50, 400, 50}) {
      var im = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      try {
        PovNumbers.paint(tape.sample(t), g, art, stacks);
      } finally {
        g.dispose();
      }
      assertEquals(t < 320, has(im, Color.ORANGE.getRGB(), 14, 44, 24, 24));
      assertFalse("No boot on the potion timer", has(im, Color.MAGENTA.getRGB(), 14, 44, 24, 24));
      assertTrue("XP art stays untouched", has(im, Color.MAGENTA.getRGB(), 110, 44, 24, 24));
      assertEquals(t < 320, has(im, Color.WHITE.getRGB(), 41, 44, 42, 24));
    }
  }

  private static Widget buffIcon(int type, int id, int sprite, int x) {
    return api(
        Widget.class,
        Map.of(
            "getId",
            InterfaceID.BuffBar.BUFFS,
            "getType",
            type,
            "getItemId",
            id,
            "getSpriteId",
            sprite,
            "getBounds",
            new Rectangle(x, 44, 24, 24),
            "getOpacity",
            0,
            "isHidden",
            false));
  }

  @Test
  public void visiblePotionItemsWinOverGenericArtAndExpireIndependently() throws Exception {
    var b = recording();
    var recorder = new PovNumbers();
    var seen = new HashMap<Integer, Widget>();
    var player = widgets(seen);
    Widget stamina = buffIcon(5, 12627, -1, 12),
        antifire = buffIcon(6, 2452, -1, 48),
        goading = buffIcon(5, 30137, 1092, 84),
        other = buffIcon(5, -1, 1067, 120);
    for (int t : new int[] {0, 180, 360}) {
      Widget[] active =
          t == 0
              ? new Widget[] {stamina, antifire, goading, other}
              : t == 180 ? new Widget[] {antifire, other} : new Widget[0];
      seen.put(
          InterfaceID.BuffBar.BUFFS,
          api(
              Widget.class,
              Map.of(
                  "getId",
                  InterfaceID.BuffBar.BUFFS,
                  "getOpacity",
                  0,
                  "isHidden",
                  false,
                  "getChildren",
                  active)));
      recorder.read(player, b, t);
    }
    var tape = saved(b);
    var art = new HashMap<Integer, BufferedImage>();
    var items = new HashMap<Long, BufferedImage>();
    PovNumbers.reserve(tape, art, items);
    assertEquals(
        java.util.Set.of(PovHud.key(12627, 1), PovHud.key(2452, 1), PovHud.key(30137, 1)),
        items.keySet());
    assertEquals(java.util.Set.of(1067), art.keySet());
    items.put(PovHud.key(12627, 1), square(Color.YELLOW.getRGB()));
    items.put(PovHud.key(2452, 1), square(Color.PINK.getRGB()));
    items.put(PovHud.key(30137, 1), square(Color.CYAN.getRGB()));
    art.put(1067, square(Color.RED.getRGB()));
    for (int t : new int[] {20, 200, 415, 200, 20}) {
      var im = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      try {
        PovNumbers.paint(tape.sample(t), g, art, items);
      } finally {
        g.dispose();
      }
      assertEquals(t < 180, has(im, Color.YELLOW.getRGB(), 12, 44, 24, 24));
      assertEquals(t < 360, has(im, Color.PINK.getRGB(), 48, 44, 24, 24));
      assertEquals(t < 180, has(im, Color.CYAN.getRGB(), 84, 44, 24, 24));
      assertEquals(t < 360, has(im, Color.RED.getRGB(), 120, 44, 24, 24));
    }
  }

  @Test
  public void bottlesFitSmallBuffSlotsWithoutTouchingTheNextTimer() throws Exception {
    var b = recording();
    b.put(BUFFS, 0, 1092, 14 << 16 | 44, 24 << 16 | 24, -1, 0);
    var tape = saved(b);
    var bottle = new BufferedImage(36, 32, BufferedImage.TYPE_INT_ARGB);
    var g = bottle.createGraphics();
    try {
      g.setColor(Color.GREEN);
      g.fillRect(0, 0, 36, 32);
    } finally {
      g.dispose();
    }
    var im = new BufferedImage(90, 90, BufferedImage.TYPE_INT_RGB);
    g = im.createGraphics();
    try {
      PovNumbers.paint(tape.sample(50), g, Map.of(), Map.of(PovHud.key(12625, 1), bottle));
    } finally {
      g.dispose();
    }
    assertTrue(has(im, Color.GREEN.getRGB(), 14, 44, 24, 24));
    assertFalse(has(im, Color.GREEN.getRGB(), 38, 0, 50, 90));
    assertFalse(has(im, Color.GREEN.getRGB(), 0, 68, 90, 22));
    assertFalse(has(im, Color.GREEN.getRGB(), 0, 0, 90, 44));
    assertFalse(has(im, Color.GREEN.getRGB(), 0, 0, 14, 90));
  }

  @Test
  public void onlyBuffsCanRequestAnItemAndTheNumberOfNewItemsIsBounded() throws Exception {
    for (int ch : new int[] {DROPS, BUFFS}) {
      var invalid = recording();
      invalid.put(ch, 0, ch == DROPS ? 12625 : 65535, 0, 24 << 16 | 24, -1, PovNumbers.ITEM);
      try {
        saved(invalid);
        fail("Unexpected item reference");
      } catch (IOException expected) {
        assertEquals("POV numeric overlay", expected.getMessage());
      }
    }
    var b = recording();
    for (int i = 1; i <= 55; i++)
      b.put(BUFFS, 20 * i, 12000 + i, 0, 24 << 16 | 24, -1, PovNumbers.ITEM);
    var stacks = new HashMap<Long, BufferedImage>();
    PovNumbers.reserve(saved(b), new HashMap<>(), stacks);
    assertEquals(32, stacks.size());
  }
}
