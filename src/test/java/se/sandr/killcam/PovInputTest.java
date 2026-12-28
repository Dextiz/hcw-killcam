package se.sandr.killcam;

import static org.junit.Assert.*;
import static se.sandr.killcam.PovDetailsTest.*;
import static se.sandr.killcam.PovTrack.*;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.List;
import java.util.Map;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.Player;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.InterfaceID;
import org.junit.Test;

public class PovInputTest {
  private static List<PovTrack> versions(Buffer b) throws Exception {
    var local = saved(b);
    byte[] base = {2,5,6,9};
    var packet = RealViewPacket.read(RealViewPacket.encode(base, local, ReplayCodec.LIMIT));
    assertNotNull(packet.companion);
    return List.of(local, PovTrack.playable(packet.companion, base));
  }

  private static Buffer menu(boolean privateRow) {
    var b = recording();
    var player = api(Player.class, Map.of("getCombatLevel", 100));
    var attack = playerOption(player, "Attack", MenuAction.PLAYER_FIRST_OPTION);
    var hidden = playerOption(player, "Private entry", MenuAction.PLAYER_FIRST_OPTION);
    var follow = playerOption(player, "Follow", MenuAction.PLAYER_SECOND_OPTION);
    var client = privateRow ? menuClient(follow, hidden, attack) : menuClient(follow, attack);
    var gate = new PovCapture.Gate(new Rectangle(0,0,500,330), new Rectangle(), new Rectangle(), new Rectangle(), 0);
    new PovOptions.Capture(actor -> 12).menu(client, b, 10, gate);
    return b;
  }

  @Test public void menuHighlightFollowsTheVisibleCursorEvenBetweenSamples() throws Exception {
    var b = menu(false);
    b.put(POINTER, 20, 190, 117, 0);
    b.put(POINTER, 80, 190, 143, 0);
    for (var p : versions(b)) {
      for (int t : new int[]{20,58,20}) {
        var image = fixed(p,t);
        assertEquals(t == 20, has(image, Color.YELLOW.getRGB(), 82,110,65,13));
        assertEquals(t == 58, has(image, Color.YELLOW.getRGB(), 82,125,65,13));
      }
    }
  }

  @Test public void filteredMenuDoesNotHighlightTheActionMovedIntoAPrivateRow() throws Exception {
    var b = menu(true);
    b.put(POINTER, 20, 190, 135, 0);
    for (var p : versions(b)) {
      int[] m = p.at(MENU,20);
      assertEquals(11, m.length);
      assertEquals(PovCapture.verb("Follow"), m[8]);
      assertFalse(has(fixed(p,20), Color.YELLOW.getRGB(), 82,125,65,13));
    }
  }

  @Test public void extraMouseButtonsCannotDiscardRealViewOrMasqueradeAsWheelInput() throws Exception {
    var client = new PovGameTickTest().loggedInClient();
    var capture = new PovCapture();
    var canvas = new Canvas();
    capture.tick(client, KillCamRuntime.now(), false);
    long t = KillCamRuntime.now();
    capture.tick(client, t, false);
    for (int button : new int[]{4,5,6,3}) {
      capture.mousePressed(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, 0, 0, 180,120,1,false,1) {
        @Override public int getButton() { return button; }
      });
    }
    capture.mouseWheelMoved(new MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, 0, 190,120,0,false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, -1));
    capture.tick(client, KillCamRuntime.now(), false);
    var local = capture.recording().take(t,0);
    assertEquals(2, local.total(CLICKS));
    assertEquals(3, local.rows(CLICKS).get(0).v[2]);
    assertEquals(4, local.rows(CLICKS).get(1).v[2]);
    var wire = RealViewPacket.encode(new byte[]{2,5,6,9}, local, ReplayCodec.LIMIT);
    assertNotNull(RealViewPacket.read(wire).companion);
  }

  @Test public void attackCannotColourANewerUnrelatedClickRed() throws Exception {
    var b = recording();
    b.put(CLICKS,20,180,180,1);
    b.put(ACTION,24,PovCapture.verb("Attack"),0,0,-1,180,180);
    b.put(CLICKS,120,370,230,1);
    for (var p : versions(b)) {
      assertTrue(has(fixed(p,28), Color.RED.getRGB(), 167,167,27,27));
      var second = fixed(p,124);
      assertFalse(has(second, Color.RED.getRGB(), 357,217,27,27));
      assertTrue(has(second, Color.YELLOW.getRGB(), 357,217,27,27));
    }
  }

  @SuppressWarnings("deprecation")
  @Test public void examineInInventoryUsesItsItemAndScrubsTheSlotAndCoordinates() throws Exception {
    var client = new PovGameTickTest().loggedInClient();
    var capture = new PovCapture();
    capture.tick(client,0,false);
    var examine = api(MenuEntry.class, Map.of("getOption","Examine","getType", MenuAction.EXAMINE_ITEM,
        "getParam1",InterfaceID.INVENTORY<<16,"getParam0",8,"getItemId",995));
    capture.action(client, new MenuOptionClicked(examine),30);
    var tracks = versions(capture.recording());
    int verb = PovCapture.verb("Examine");
    assertArrayEquals(new int[]{verb,InterfaceID.INVENTORY,995,8,300,192}, tracks.get(0).at(ACTION,31));
    assertArrayEquals(new int[]{verb,1,995,0,0,0}, tracks.get(1).at(ACTION,31));
  }
}
