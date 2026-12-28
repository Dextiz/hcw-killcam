package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovDetailsTest.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Rectangle;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

public class PovGameTickTest {
  private final Map<Integer, Widget> panels = new HashMap<>();
  private Player player =
      api(
          Player.class,
          Map.of(
              "getWorldView",
              api(WorldView.class, Map.of("isTopLevel", false)),
              "getName",
              "Rune Tester",
              "getCombatLevel",
              114,
              "getTeam",
              0,
              "getWorldLocation",
              new WorldPoint(3200, 3200, 0),
              "getLocalLocation",
              new LocalPoint(6400, 6400)));
  private Point mouse = new Point(300, 192);
  private int viewportHeight = 334;
  private boolean badXp, open, drag;
  private Menu menu;
  private int time, world = 301, mapState, mapToggle;
  private final ItemContainer bag =
      api(ItemContainer.class, Map.of("size", 1, "getItem", new Item(995, 725)));
  private final Client client =
      (Client)
          Proxy.newProxyInstance(
              Client.class.getClassLoader(),
              new Class<?>[] {Client.class},
              (p, m, args) -> {
                switch (m.getName()) {
                  case "getGameState":
                    return GameState.LOGGED_IN;
                  case "getLocalPlayer":
                    return player;
                  case "getWorld":
                    return world;
                  case "getGameCycle":
                    return time / 20;
                  case "getViewportWidth":
                  case "getScale":
                    return 512;
                  case "getViewportHeight":
                    return viewportHeight;
                  case "getViewportXOffset":
                  case "getViewportYOffset":
                    return 4;
                  case "getCanvasWidth":
                    return 765;
                  case "getCanvasHeight":
                    return 503;
                  case "getCameraX":
                    return 6400;
                  case "getCameraY":
                    return 5900;
                  case "getCameraZ":
                    return -500;
                  case "getCameraPitch":
                    return 2048;
                  case "getTopLevelInterfaceId":
                    return 548;
                  case "getVarbitValue":
                    if ((int) args[0] == net.runelite.api.gameval.VarbitID.MINIMAP_STATE)
                      return mapState;
                    if ((int) args[0] == net.runelite.api.gameval.VarbitID.MINIMAP_TOGGLE)
                      return mapToggle;
                    return 0;
                  case "getCameraYawTarget":
                  case "getCameraYaw":
                  case "getVarpValue":
                  case "getMouseCurrentButton":
                  case "getMenuScroll":
                    return 0;
                  case "getBoostedSkillLevel":
                  case "getRealSkillLevel":
                    return 99;
                  case "getEnergy":
                    return 9300;
                  case "getMinimapZoom":
                    return 4.;
                  case "getLocalDestinationLocation":
                  case "getWorldView":
                  case "addChatMessage":
                  case "getFocusedInputFieldWidget":
                  case "getComponentTable":
                    return null;
                  case "isStretchedEnabled":
                  case "isGpu":
                  case "isResized":
                  case "isWidgetSelected":
                  case "isPrayerActive":
                    return false;
                  case "isDraggingWidget":
                    return drag;
                  case "getDraggedWidget":
                    return api(
                        Widget.class,
                        Map.of(
                            "getId", InterfaceID.INVENTORY << 16, "getIndex", 0, "getItemId", 995));
                  case "getWidget":
                    int id =
                        args.length == 1 ? (int) args[0] : ((int) args[0] << 16) | (int) args[1];
                    if (badXp && id == InterfaceID.XpDrops.DROPS_1)
                      throw new IllegalStateException("expired child");
                    return panels.get(id);
                  case "getItemContainer":
                    return bag;
                  case "getMouseCanvasPosition":
                    return mouse;
                  case "isMouseoverTextEnabled":
                    return true;
                  case "isMenuOpen":
                    return open;
                  case "getMenu":
                    return menu;
                  default:
                    throw new AssertionError(m.getName());
                }
              });

  Client loggedInClient() {
    return client;
  }

  private void tick(PovCapture capture, int at) {
    time = at;
    capture.tick(client, time, false);
  }

  private Widget layer(int id) {
    return api(
        Widget.class,
        Map.of("getId", id, "isHidden", false, "getBounds", new Rectangle(547, 205, 190, 261)));
  }

  @Test
  public void expandedFixedViewportCapturesLowerWorldOnlyWhenChatIsHidden() throws Exception {
    var capture = new PovCapture();
    int id = InterfaceID.Chatbox.CHATAREA;
    mouse = new Point(305, 415);
    tick(capture, 0);
    viewportHeight = 476;
    panels.put(id, layer(id));
    tick(capture, 120);
    panels.put(id, api(Widget.class, Map.of("isHidden", true)));
    tick(capture, 240);
    mouse = new Point(299, 487);
    tick(capture, 360);
    mouse = new Point(305, 415);
    viewportHeight = 334;
    tick(capture, 480);
    var tape = saved(capture.recording());
    for (int time : new int[]{0,120,360,480}) assertEquals(0, tape.at(POINTER, time).length);
    assertEquals(476, tape.at(CAM, 240)[9]);
    assertEquals(415, tape.at(POINTER, 240)[1]);
    assertEquals(334, tape.at(CAM, 480)[9]);
  }

  @Test
  public void mapVisibilitySurvivesInterruptionsWithoutKeepingTheLastMap() throws Exception {
    var capture = new PovCapture();
    tick(capture, 0);
    int id = InterfaceID.Toplevel.MINIMAP;
    panels.put(id, layer(id));
    tick(capture, 40);
    mapToggle = 1;
    tick(capture, 80);
    mapToggle = 0;
    mapState = 2;
    tick(capture, 120);
    mapState = 0;
    tick(capture, 160);
    panels.put(InterfaceID.BANKPIN_KEYPAD << 16, layer(InterfaceID.BANKPIN_KEYPAD << 16));
    tick(capture, 200);
    panels.remove(InterfaceID.BANKPIN_KEYPAD << 16);
    tick(capture, 240);
    var tape = saved(capture.recording());
    for (int t : new int[] {0, 80, 120, 200})
      assertEquals("hidden at " + t, 0, tape.at(MINIMAP, t)[1]);
    for (int t : new int[] {40, 160, 240})
      assertEquals("visible at " + t, 1024, tape.at(MINIMAP, t)[1]);
  }

  @Test
  public void brokenXpWidgetCannotDisableInventoryOrMenuAndPrivateScreensClearState()
      throws Exception {
    panels.put(InterfaceID.INVENTORY << 16, layer(InterfaceID.INVENTORY << 16));
    var target = api(Player.class, Map.of("getCombatLevel", 99));
    menu =
        menuClient(
                playerOption(target, "Follow", MenuAction.PLAYER_SECOND_OPTION),
                playerOption(target, "Attack", MenuAction.PLAYER_FIRST_OPTION))
            .getMenu();
    var capture = new PovCapture();
    tick(capture, 0);
    badXp = true;
    open = true;
    tick(capture, 200);
    open = false;
    drag = true;
    tick(capture, 240);
    panels.put(InterfaceID.BANKPIN_KEYPAD << 16, layer(InterfaceID.BANKPIN_KEYPAD << 16));
    tick(capture, 280);
    badXp = false;
    drag = false;
    panels.clear();
    tick(capture, 420);
    var tape = saved(capture.recording());
    assertEquals(6, tape.at(HOVER, 0).length);
    assertTrue(tape.at(MENU, 200).length > 5);
    assertEquals(InterfaceID.INVENTORY, tape.at(PANEL, 240)[0]);
    assertEquals(4, tape.at(DRAG, 240).length);
    for (int channel :
        new int[] {
          DRAG, PANEL, ICONS, HOVER, POINTER, MENU, OPTIONS, BUFFS, STATUS, DOTS, DROPS, TOOLTIP
        }) assertEquals("sensitive channel " + channel, 0, tape.at(channel, 280).length);
    assertEquals(6, tape.at(HOVER, 420).length);
  }

  @Test
  public void aNewPlayerOrWorldCannotInheritAnEarlierCursor() throws Exception {
    var capture = new PovCapture();
    tick(capture, 0);
    var first = capture.recording();
    assertTrue(capture.matches(player, 301));
    world = 302;
    tick(capture, 40);
    assertNull(first.take(0, 0));
    assertFalse(capture.matches(player, 301));
    var second = capture.recording();
    player =
        api(
            Player.class,
            Map.of(
                "getWorldView",
                api(WorldView.class, Map.of("isTopLevel", false)),
                "getName",
                "New Tester",
                "getCombatLevel",
                100,
                "getTeam",
                0,
                "getWorldLocation",
                new WorldPoint(3200, 3200, 0),
                "getLocalLocation",
                new LocalPoint(6400, 6400)));
    mouse = new Point(222, 144);
    tick(capture, 90);
    assertNull(second.take(0, 0));
    assertTrue(capture.matches(player, 302));
    var tape = saved(capture.recording());
    assertEquals(0, tape.at(POINTER, 50).length);
    assertEquals(222, tape.at(POINTER, 90)[0]);
    capture.reset();
    assertFalse(capture.ready());
    assertNull(capture.recording().take(0, 0));
  }
}
