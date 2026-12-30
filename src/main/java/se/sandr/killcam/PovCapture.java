package se.sandr.killcam;

import static java.lang.Math.*;
import static net.runelite.api.gameval.InterfaceID.*;
import static se.sandr.killcam.PovTrack.*;
import java.awt.Rectangle;
import java.awt.event.*;
import java.nio.IntBuffer;
import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.input.MouseWheelListener;
import static se.sandr.killcam.PovLayout.*;

@lombok.extern.slf4j.Slf4j
final class PovCapture extends MouseAdapter implements MouseWheelListener {
  static final int[] HIDE = {
    BANKPIN_KEYPAD,
    BANKPIN_SETTINGS,
    BANKMAIN,
    BANKSIDE,
    BANK_DEPOSITBOX,
    TRADEMAIN,
    TRADECONFIRM,
    TRADESIDE,
    GE_OFFERS,
    GE_OFFERS_SIDE,
    SHOPMAIN,
    SHOPSIDE,
    WORLDMAP
  };
  private static final Set<Integer> PRIVATE_TABS = Set.of(ACCOUNT, ACCOUNT_SUMMARY_SIDEPANEL,
      FRIENDS, IGNORE, SETTINGS_SIDE, SETTINGS, SIDE_CHANNELS, SIDE_CHANNELS_LARGE,
      CHATCHANNEL_CURRENT, CLANS_SIDEPANEL, CLANS_GUEST_SIDEPANEL, CLANS_CREATION_SIDEPANEL, GIM_SIDEPANEL);
  static final String[] VERBS = PovLabels.load("verbs", PovLabels.VERB_COUNT);
  private static final Prayer[] PRAYERS = Prayer.values();
  private static final java.util.regex.Pattern TINTED_VERB =
      java.util.regex.Pattern.compile("<col=[0-9a-fA-F]{1,6}>([^<>]+)(?:</col>)?");
  private static final Rectangle EMPTY = new Rectangle();
  private final IntBuffer sample = IntBuffer.allocate(WIDTHS[VITAL]);
  private final int[] icons = new int[WIDTHS[ICONS]],
      inventory = new int[56],
      equipment = new int[22];
  private final int[] geometry = new int[SIZE];
  private final PovLayout gameFrame = new PovLayout(geometry);
  private long nextLayout;
  private int lastHp = -1;
  private int panelX, panelY;
  private final ArrayDeque<Press> presses = new ArrayDeque<>();
  private volatile Gate gate;
  private Buffer buffer = new Buffer();
  final ReplayEffects.Capture effects = new ReplayEffects.Capture();
  private final ProjectileCapture projectiles;
  private final PovDrag drag = new PovDrag();
  private final PovOptions.Capture options;
  private final ReplayCrowdCapture crowd;
  private final PovDots dots = new PovDots();
  private long nextDots;
  private final long[] retry = new long[COUNT];

  PovCapture(ReplayCrowdCapture crowd, ProjectileCapture projectiles) {
    this.crowd = crowd;
    this.projectiles = projectiles;
    options = new PovOptions.Capture(crowd::key);
  }

  private final PovStatus status = new PovStatus();
  private final PovNumbers numbers = new PovNumbers();
  private final PovBooks.Capture books = new PovBooks.Capture();
  private int world = -1, lastGroup = -1, lastPrayer, lastBook = -1;
  private boolean fresh = true, failed, ready;
  private String owner;
  private long nextIcons, nextItems, nextMenu, nextHover;
  private int iconCount;

  boolean matches(Player player, int currentWorld) {
    return player != null
        && owner != null
        && world == currentWorld
        && owner.equals(player.getName());
  }

  Buffer recording() { return buffer; }

  void itemsChanged() { fresh = true; }

  boolean ready() { return ready; }

  private void pause() {
    ready = false;
    fresh = true;
    lastGroup = -1;
    nextDots = nextLayout = nextMenu = nextHover = 0;
    projectiles.suspend();
    effects.suspend();
    block();
  }

  void reset() {
    pause();
    drag.press(-1, -1);
    buffer.close();
    buffer = new Buffer();
    world = -1;
    owner = null;
    nextItems = nextIcons = 0;
    Arrays.fill(retry, 0);
    lastHp = -1;
  }

  void suspend(long t) {
    pause();
    drag.clear(buffer, t);
    buffer.clear(t, POINTER, PovTrack.MENU, OPTIONS, TOOLTIP, HOVER,
        STATUS, DROPS, BUFFS, DOTS, DEST, PANEL, ICONS);
    buffer.put(MINIMAP, t, 0, 0);
  }

  private void clearHover(long t) {
    buffer.clear(t, TOOLTIP, HOVER);
    nextHover = 0;
  }

  private void save(int channel, long t) {
    buffer.putPrefix(channel, t, sample.array(), sample.position());
  }

  private boolean optional(int channel, long t, Runnable capture) {
    if (t < retry[channel]) return false;
    try {
      capture.run();
      return true;
    } catch (RuntimeException | LinkageError unavailable) {
      if (channel == DROPS) buffer.clear(t, DROPS, BUFFS);
      else if (channel == PovTrack.MENU) PovOptions.Capture.close(buffer, t);
      else buffer.put(channel, t, NONE);
      if (channel == DROPS || channel == STATUS || channel == TOOLTIP) retry[channel] = t + 600;
      return false;
    }
  }

  private void block() {
    gate = null;
    synchronized (presses) {
      presses.clear();
    }
  }

  @RequiredArgsConstructor
  private static final class Press {
    final int x, y, button;
    final long time;
  }

  @RequiredArgsConstructor
  static final class Gate {
    final Rectangle scene, chat, channels, panel, orbs;
    final long at;
    final boolean fixed;

    boolean active(long t) {
      long age = t - at;
      return age >= 0 && age <= 120;
    }

    boolean contains(int x, int y) {
      if (fixed && (x >= 765 || y >= 503 || x < 519 && y >= scene.y + scene.height)) return false;
      return x >= 0
          && y >= 0
          && !chat.contains(x, y)
          && (channels == null || !channels.contains(x, y))
          && (scene.contains(x, y)
              || panel.contains(x, y)
              || orbs.contains(x, y)
              || fixed
                  && (x >= 516 && y >= 4 && y < 167
                      || x >= 522 && x < 763 && (y >= 168 && y < 204 || y >= 466 && y < 502)));
    }
  }

  private void press(MouseEvent e, int button) {
    Gate g = gate;
    long now = KillCamRuntime.now();
    if (g == null || e.isConsumed() || button == 0 || !g.active(now)
        || !g.contains(e.getX(), e.getY())) return;
    synchronized (presses) {
      if (gate == g && presses.size() < 32) presses.add(new Press(e.getX(), e.getY(), button, now));
    }
  }

  @Override public MouseEvent mousePressed(MouseEvent e) {
    int button = e.getButton();
    if (button >= MouseEvent.BUTTON1 && button <= MouseEvent.BUTTON3) press(e, button);
    return e;
  }

  @Override public MouseWheelEvent mouseWheelMoved(MouseWheelEvent e) {
    int n = e.getWheelRotation();
    if (n != 0) press(e, n < 0 ? 4 : 5);
    return e;
  }

  private static Widget visible(Client c, int group) {
    Widget w = c.getWidget(group, 0);
    return w == null || w.isHidden() ? null : w;
  }

  static boolean privateGroup(int id) {
    if (PRIVATE_TABS.contains(id)) return true;
    for (int group : HIDE) if (group == id) return true;
    return false;
  }

  static boolean sensitive(Client c) {
    return c.getGameState() != GameState.LOGGED_IN || privateWidget(c);
  }

  private static boolean privateWidget(Client c) {
    Widget field = c.getFocusedInputFieldWidget();
    if (field != null && !field.isHidden()) return true;
    var table = c.getComponentTable();
    if (table != null)
      for (WidgetNode n : table)
        if (n != null && privateGroup(n.getId())) {
          int id = n.getId();
          if (!PRIVATE_TABS.contains(id) || visible(c, id) != null) return true;
        }
    return visible(c, BANKPIN_KEYPAD) != null;
  }

  static int verb(String option) {
    if (option == null || option.isEmpty() || option.length() > 64) return 0;
    if (option.charAt(0) == '<') {
      var colour = TINTED_VERB.matcher(option);
      if (!colour.matches()) return 0;
      option = colour.group(1);
    }
    for (int i = 1; i < VERBS.length; i++) if (VERBS[i].equalsIgnoreCase(option)) return i;
    return 0;
  }

  static boolean worldAction(MenuAction action) {
    if (action == null) return false;
    String n = action.name();
    return action == MenuAction.WALK
        || n.startsWith("NPC_")
        || n.startsWith("PLAYER_")
        || n.startsWith("GROUND_ITEM_")
        || n.startsWith("GAME_OBJECT_")
        || n.startsWith("EXAMINE_") && !n.equals("EXAMINE_ITEM")
        || n.startsWith("WIDGET_TARGET_ON_") && !n.endsWith("WIDGET")
        || n.startsWith("ITEM_USE_ON_") && !n.endsWith("ITEM");
  }

  static int group(MenuEntry e) {
    var type = e == null ? null : e.getType();
    if (type == null) return -1;
    if (worldAction(type) || type == MenuAction.CANCEL) return 0;
    int id = e.getParam1() >>> 16;
    return id == ORBS || PovSchema.tab(id) ? id : -1;
  }

  static int item(MenuEntry e, int group) {
    if (group != INVENTORY && group != WORNITEMS) return 0;
    int id = e.getItemId();
    return id > 0 && id <= ReplayItems.MAX_ID ? id : 0;
  }

  void action(Client c, MenuOptionClicked e, long t) {
    try {
      Gate g = gate;
      if (g == null
          || !g.active(t)
          || e.isConsumed()
          || !matches(c.getLocalPlayer(), c.getWorld())
          || sensitive(c)) return;
      var p = c.getMouseCanvasPosition();
      if (p == null || !g.contains(p.getX(), p.getY())) return;
      MenuEntry m = e.getMenuEntry();
      int source = group(m);
      if (source < 0 || m.getType() == MenuAction.CANCEL) return;
      int v = verb(m.getOption());
      if (v == 0 && source == 0 && !worldAction(m.getType())) return;
      int slot =
          source == INVENTORY
              ? m.getParam0()
              : source == 0 ? -1 : m.getParam1() & 65535;
      buffer.put(ACTION, t, v, source, item(m, source), slot, p.getX(), p.getY());
      if (source != 0) nextIcons = 0;
    } catch (RuntimeException ignored) {
      block();
    }
  }

  private static boolean showsMap(Client c, int mode, boolean fixed) {
    try {
      Widget map = fixed ? c.getWidget(Toplevel.MINIMAP) : c.getWidget(mode, 30);
      return map != null
          && !map.isHidden()
          && c.getVarbitValue(VarbitID.MINIMAP_STATE) == 0
          && c.getVarbitValue(VarbitID.MINIMAP_TOGGLE) == 0;
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  void tick(Client c, long t, boolean overReplay) {
    try {
      Player player = c.getLocalPlayer();
      if (c.getGameState() != GameState.LOGGED_IN
          || player == null
          || player.getName() == null
          || player.getName().isBlank()) {
        if (world != -1) reset();
        else block();
        return;
      }
      if (!matches(player, c.getWorld())) {
        reset();
        world = c.getWorld();
        owner = player.getName();
      }
      if (privateWidget(c)) {
        suspend(t);
        return;
      }
      var pos = player.getLocalLocation();
      int w = c.getViewportWidth(),
          h = c.getViewportHeight(),
          vx = c.getViewportXOffset(),
          vy = c.getViewportYOffset();
      int zoomScale = c.getScale(), cw = c.getCanvasWidth(), ch = c.getCanvasHeight();
      if (c.isStretchedEnabled()) {
        java.awt.Dimension size = c.getRealDimensions();
        if (size != null) {
          cw = size.width;
          ch = size.height;
        }
      }
      if (pos == null || !PovSchema.viewport(zoomScale, vx, vy, w, h, cw, ch)) {
        suspend(t);
        return;
      }
      int floor = Perspective.getTileHeight(c, pos, player.getWorldLocation().getPlane());
      boolean gpu = c.isGpu();
      float dx = (gpu ? c.getCameraFpX() : c.getCameraX()) - pos.getX();
      float dy = (gpu ? c.getCameraFpY() : c.getCameraY()) - pos.getY();
      float dz = floor - (gpu ? c.getCameraFpZ() : c.getCameraZ());
      int yaw = gpu ? angle(c.getCameraFpYaw()) : c.getCameraYaw() & 16383;
      int pitch = gpu ? angle(c.getCameraFpPitch()) : c.getCameraPitch() & 16383;
      if (!Float.isFinite(dx + dy + dz) || pitch > 5000
          || abs(dx) > 30000 || abs(dy) > 30000 || abs(dz) > 30000) {
        suspend(t);
        return;
      }
      sample.clear().put(round(dx * 4)).put(round(dy * 4)).put(round(dz * 4))
          .put(yaw).put(pitch).put(zoomScale).put(vx).put(vy).put(w).put(h).put(cw).put(ch);
      save(CAM, t);
      boolean fixed = PovProjection.fixed(vx, vy, w, h, cw, ch);
      int mode = c.getTopLevelInterfaceId();
      boolean resizable = !fixed && c.isResized() && supported(mode);
      boolean showMap = (fixed || resizable) && showsMap(c, mode, fixed);
      if (fixed || resizable) {
        double zoom = showMap ? c.getMinimapZoom() : 0;
        int scale = zoom >= .25 && zoom <= 32 ? (int) round(zoom * 256) : 1024;
        buffer.put(MINIMAP, t, c.getCameraYawTarget() & 16383, showMap ? scale : 0);
      }
      ready = true;
      effects.tick(buffer, t, c.getGameCycle(), pos.getSceneX(), pos.getSceneY());
      int[] orbSprites = fixed || resizable ? details(c, player, t, showMap) : null;
      projectiles.tick(c, buffer, t, player, pos, floor);
      int prayers = 0;
      for (int i = 0; i < min(32, PRAYERS.length); i++)
        if (c.isPrayerActive(PRAYERS[i])) prayers |= 1 << i;
      int book = c.getVarbitValue(VarbitID.SPELLBOOK);
      Widget selected = c.isWidgetSelected() ? c.getSelectedWidget() : null;
      int id = selected == null ? -1 : selected.getId();
      int hp = c.getBoostedSkillLevel(Skill.HITPOINTS);
      sample.clear().put(hp).put(c.getRealSkillLevel(Skill.HITPOINTS))
          .put(c.getBoostedSkillLevel(Skill.PRAYER)).put(c.getRealSkillLevel(Skill.PRAYER))
          .put(c.getEnergy()).put(c.getVarpValue(VarPlayerID.SA_ENERGY))
          .put(c.getVarpValue(VarPlayerID.OPTION_RUN)).put(c.getVarpValue(VarPlayerID.SA_ATTACK))
          .put(prayers).put(c.getVarbitValue(VarbitID.QUICKPRAYER_ACTIVE)).put(book)
          .put(id >>> 16 == MAGIC_SPELLBOOK ? id & 65535 : -1)
          .put(id >>> 16 == INVENTORY ? selected.getIndex() : -1)
          .put(c.getVarpValue(VarPlayerID.COM_MODE)).put(c.getVarpValue(VarPlayerID.OPTION_NODEF))
          .put(c.getVarpValue(VarPlayerID.LASTCASTSPELL));
      save(VITAL, t);
      LocalPoint destination = showMap ? c.getLocalDestinationLocation() : null;
      if (destination == null) buffer.put(DEST, t, NONE);
      else buffer.put(DEST, t, destination.getX() - pos.getX(), destination.getY() - pos.getY());
      int tab = 0;
      Widget root = null;
      for (int group : PovSchema.TABS) if ((root = visible(c, group)) != null) {
        tab = group;
        break;
      }
      if (root == null && (root = visible(c, QUESTLIST)) != null) tab = QUESTLIST;
      boolean switched = tab != lastGroup;
      if (fresh || t >= nextItems || tab == COMBAT_INTERFACE && switched) {
        var all = KillCamRuntime.captureItems(c);
        if (all != null) {
          if (all.inventory != null) buffer.put(BAG, t, slots(inventory, all.inventory));
          if (all.equipment != null) buffer.put(GEAR, t, slots(equipment, all.equipment));
        }
        nextItems = t + 400;
        fresh = false;
      }
      if (root == null) root = visible(c, LOGOUT);
      Rectangle panel = root != null ? root.getBounds() : EMPTY;
      sample.clear().put(tab == QUESTLIST ? 0 : tab).put(panel.x).put(panel.y).put(panel.width).put(panel.height)
          .put(c.isResized() ? 1 : 0);
      save(PANEL, t);
      if (resizable
          && (nextLayout <= t
              || switched
              || hp != lastHp
              || mode != geometry[0]
              || c.getMouseCurrentButton() != 0
              || cw != gameFrame.width()
              || ch != gameFrame.height())) {
        gameFrame.read(c, mode, cw, ch, orbSprites);
        if (gameFrame.available() && valid(geometry)) buffer.put(LAYOUT, t, geometry);
        nextLayout = t + 80;
        lastHp = hp;
      } else if (!resizable) nextLayout = 0;
      if (switched
          || prayers != lastPrayer
          || book != lastBook
          || t >= nextIcons
          || panelX != panel.x
          || panelY != panel.y) {
        panelX = panel.x;
        panelY = panel.y;
        iconCount = 0;
        if (tab == QUESTLIST) iconCount = PovQuests.read(c, panel, icons);
        else if (tab == PRAYERBOOK
            || tab == MAGIC_SPELLBOOK
            || tab == COMBAT_INTERFACE) {
          collect(root, tab, panel, 0);
        }
        buffer.putPrefix(ICONS, t, icons, iconCount);
        lastGroup = tab;
        lastPrayer = prayers;
        lastBook = book;
        nextIcons = t + 150;
      }
      if (overReplay) {
        block();
        drag.clear(buffer, t);
        buffer.put(POINTER, t, NONE);
        PovOptions.Capture.close(buffer, t);
        clearHover(t);
        return;
      }
      Widget chat = visible(c, CHATBOX), orbs = visible(c, ORBS);
      Rectangle mask = chat == null ? null : chat.getBounds();
      if (chat == null || mask.width > cw * .85 && mask.height > ch * .6)
        mask = new Rectangle(0, max(0, ch - 165), min(cw, 520), 165);
      Rectangle channels = null;
      if (fixed && h == PovProjection.EXPANDED_HEIGHT) {
        Widget text = c.getWidget(Chatbox.CHATAREA);
        int top = text != null && text.isHidden() ? vy + h : ReplayResolution.FIXED_H;
        mask = new Rectangle(0, top, 519, ch - top);
      }
      if (resizable && (gameFrame.shows(CHAT) || gameFrame.shows(CHANNELS))) {
        mask = gameFrame.bounds(CHAT);
        channels = gameFrame.bounds(CHANNELS);
      }
      readInput(c, t, tab, new Gate(new Rectangle(vx, vy, w, h), mask, channels,
          panel, orbs == null ? EMPTY : orbs.getBounds(), t, fixed));
    } catch (RuntimeException | LinkageError error) {
      suspend(t);
      if (!failed) {
        failed = true;
        log.debug("Skipped an unavailable Real View layer", error);
      }
    }
  }

  private void readInput(Client c, long t, int tab, Gate g) {
    gate = g;
    synchronized (presses) {
      while (!presses.isEmpty()) {
        Press press = presses.removeFirst();
        if (t - press.time <= 150 && g.contains(press.x, press.y)) {
          buffer.put(CLICKS, press.time, press.x, press.y, press.button);
          if (press.button == 1) drag.press(press.x, press.y);
        }
      }
    }
    var point = c.getMouseCanvasPosition();
    boolean allowed = point != null && g.contains(point.getX(), point.getY()), menu = c.isMenuOpen();
    if (allowed) buffer.put(POINTER, t, point.getX(), point.getY(), c.getMouseCurrentButton());
    else buffer.put(POINTER, t, NONE);
    if (allowed && tab == INVENTORY && !menu) {
      try {
        drag.read(c, buffer, t, g.panel, inventory);
      } catch (RuntimeException | LinkageError unavailable) {
        drag.clear(buffer, t);
      }
    } else drag.clear(buffer, t);
    if (!allowed || menu || c.isDraggingWidget()) clearHover(t);
    else if (t >= nextHover) {
      optional(TOOLTIP, t, () -> books.read(c, buffer, t, tab, icons, iconCount,
          point.getX(), point.getY()));
      optional(HOVER, t, () -> options.hover(c, buffer, t));
      nextHover = t + 40;
    }
    if (!menu) {
      PovOptions.Capture.close(buffer, t);
      nextMenu = 0;
    } else if (t >= nextMenu) {
      optional(PovTrack.MENU, t, () -> options.menu(c, buffer, t, g));
      nextMenu = t + 60;
    }
  }

  private int[] details(Client c, Player player, long t, boolean showMap) {
    boolean sampled = optional(STATUS, t, () -> status.read(c, buffer, t));
    optional(DROPS, t, () -> numbers.read(c, buffer, t));
    if (!showMap) {
      buffer.put(DOTS, t, NONE);
      nextDots = 0;
    } else if (t >= nextDots) {
      boolean recorded = optional(DOTS, t, () -> crowd.recordDots(dots, player.getTeam(), buffer, t));
      nextDots = t + (recorded ? 200 : 1000);
    }
    return sampled ? status.raw : null;
  }

  static final String[] STYLES = PovLabels.load("styles", 44);

  // The wire reserves -1 for the special attack bar and -2 down for known captions.
  private static int style(Widget w) {
    int id = w.getId();
    if (id == CombatInterface._0_TEXT || id == CombatInterface._1_TEXT
        || id == CombatInterface._2_TEXT || id == CombatInterface._3_TEXT) {
      String caption = w.getText();
      for (int i = 0; i < STYLES.length; i++)
        if (STYLES[i].equalsIgnoreCase(caption)) return -2 - i;
    }
    return 0;
  }

  private void collect(Widget w, int group, Rectangle limit, int depth) {
    if (w == null
        || w.isSelfHidden()
        || depth > 5
        || iconCount >= icons.length
        || w.getId() >>> 16 != group) return;
    if (PovBooks.tooltip(w.getId())) return;
    boolean combat = group == COMBAT_INTERFACE;
    int id = w.getType() == 5 ? max(0, w.getSpriteId()) : 0;
    if (combat && w.getType() == 4) id = style(w);
    if (combat && w.getType() == 3 && w.getId() == CombatInterface.SP_EMPTY) id = -1;
    if (id != 0 && id < 65536) {
      Rectangle b = w.getBounds();
      if (b.width > 0
          && b.height > 0
          && b.width <= (combat ? 190 : 60)
          && b.height <= 60
          && limit.intersects(b)) {
        icons[iconCount++] = id;
        icons[iconCount++] = b.x;
        icons[iconCount++] = b.y;
        icons[iconCount++] = b.width;
        icons[iconCount++] = b.height;
        icons[iconCount++] = w.getId() & 65535;
      }
    }
    if (w.getType() != 0) return;
    children(w.getStaticChildren(), group, limit, depth);
    children(w.getChildren(), group, limit, depth);
  }

  private void children(Widget[] widgets, int group, Rectangle limit, int depth) {
    if (widgets != null) for (Widget child : widgets) collect(child, group, limit, depth + 1);
  }

  static int angle(float radians) { return round(radians * (float) (8192 / PI)) & 16383; }

  static int[] slots(int[] dest, ReplayItems.Stack[] items) {
    for (int i = 0; i < items.length; i++) {
      ReplayItems.Stack item = items[i];
      dest[i * 2] = item == null ? 0 : item.id;
      dest[i * 2 + 1] = item == null ? 0 : item.quantity;
    }
    return dest;
  }
}
