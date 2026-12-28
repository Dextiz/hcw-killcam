package se.sandr.killcam;

import static se.sandr.killcam.PovTrack.*;

import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayDeque;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.input.MouseWheelListener;

final class PovCapture extends MouseAdapter implements MouseWheelListener {
  static final int[] HIDE = {
    InterfaceID.BANKPIN_KEYPAD,
    InterfaceID.BANKPIN_SETTINGS,
    InterfaceID.BANKMAIN,
    InterfaceID.BANKSIDE,
    InterfaceID.BANK_DEPOSITBOX,
    InterfaceID.TRADEMAIN,
    InterfaceID.TRADECONFIRM,
    InterfaceID.TRADESIDE,
    InterfaceID.GE_OFFERS,
    InterfaceID.GE_OFFERS_SIDE,
    InterfaceID.SHOPMAIN,
    InterfaceID.SHOPSIDE,
    InterfaceID.ACCOUNT,
    InterfaceID.LOGOUT,
    InterfaceID.WORLDMAP
  };
  static final String[] VERBS = PovLabels.VERBS;
  private static final Prayer[] PRAYERS = Prayer.values();
  private static final java.util.regex.Pattern TINTED_VERB =
      java.util.regex.Pattern.compile("<col=[0-9a-fA-F]{1,6}>([^<>]+)(?:</col>)?");
  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PovCapture.class);
  private final Snapshot snapshot = new Snapshot();
  private final int[] icons = new int[WIDTHS[ICONS]],
      inventory = new int[56],
      equipment = new int[22];
  private final int[] geometry = new int[PovLayout.SIZE];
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
  private final Layer statusLayer = new Layer(STATUS);
  private final Layer numbersLayer = new Layer(DROPS, BUFFS);
  private final Layer bookLayer = new Layer(TOOLTIP);

  PovCapture() {
    this(new ReplayCrowdCapture());
  }

  PovCapture(ReplayCrowdCapture crowd) {
    this(crowd, new ProjectileCapture());
  }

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

  Buffer recording() {
    return buffer;
  }

  void itemsChanged() {
    fresh = true;
  }

  boolean ready() {
    return ready;
  }

  void reset() {
    drag.press(-1, -1);
    projectiles.suspend();
    effects.suspend();
    block();
    buffer.close();
    buffer = new Buffer();
    world = -1;
    owner = null;
    lastGroup = -1;
    ready = false;
    nextItems = nextIcons = nextMenu = nextHover = nextDots = 0;
    statusLayer.reset();
    numbersLayer.reset();
    bookLayer.reset();
    nextLayout = 0;
    lastHp = -1;
    fresh = true;
  }

  void suspend(long t) {
    ready = false;
    clearInput(t);
    buffer.clear(t, STATUS, DROPS, BUFFS, DOTS);
    nextDots = 0;
    buffer.put(MINIMAP, t, 0, 0);
    buffer.put(DEST, t, NONE);
    projectiles.suspend();
    effects.suspend();
    buffer.clear(t, PANEL, ICONS);
    fresh = true;
    lastGroup = -1;
    nextMenu = 0;
    nextLayout = 0;
  }

  private void clearInput(long t) {
    block();
    drag.clear(buffer, t);
    buffer.put(POINTER, t, NONE);
    PovOptions.Capture.close(buffer, t);
    clearHover(t);
  }

  private void clearHover(long t) {
    buffer.clear(t, TOOLTIP, HOVER);
    nextHover = 0;
  }

  private final class Layer {
    private final int[] channels;
    private long retry;

    Layer(int... channels) { this.channels = channels; }

    void reset() { retry = 0; }

    void sample(long t, Runnable capture) {
      if (t < retry) return;
      try {
        capture.run();
      } catch (RuntimeException | LinkageError unavailable) {
        buffer.clear(t, channels);
        retry = t + 600;
      }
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

    Gate(Rectangle scene, Rectangle chat, Rectangle panel, Rectangle orbs, long at) {
      this(scene, chat, panel, orbs, at, false);
    }

    Gate(Rectangle scene, Rectangle chat, Rectangle panel, Rectangle orbs, long at, boolean fixed) {
      this(scene, chat, null, panel, orbs, at, fixed);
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
    if (g == null
        || e.isConsumed()
        || button == 0
        || now - g.at > 120
        || !g.contains(e.getX(), e.getY())) return;
    synchronized (presses) {
      if (gate == g && presses.size() < 32) presses.add(new Press(e.getX(), e.getY(), button, now));
    }
  }

  @Override
  public MouseEvent mousePressed(MouseEvent e) {
    int button = e.getButton();
    if (button >= MouseEvent.BUTTON1 && button <= MouseEvent.BUTTON3) press(e, button);
    return e;
  }

  @Override
  public MouseWheelEvent mouseWheelMoved(MouseWheelEvent e) {
    int n = e.getWheelRotation();
    if (n != 0) press(e, n < 0 ? 4 : 5);
    return e;
  }

  private static Widget visible(Client c, int group) {
    Widget w = c.getWidget(group, 0);
    return w == null || w.isHidden() ? null : w;
  }

  static boolean privateGroup(int id) {
    for (int group : HIDE) if (group == id) return true;
    return false;
  }

  static boolean sensitive(Client c) {
    if (c.getGameState() != GameState.LOGGED_IN) return true;
    Widget field = c.getFocusedInputFieldWidget();
    if (field != null && !field.isHidden()) return true;
    var table = c.getComponentTable();
    if (table != null)
      for (WidgetNode n : table)
        if (n != null && privateGroup(n.getId())) {
          int id = n.getId();
          if ((id != InterfaceID.ACCOUNT && id != InterfaceID.LOGOUT) || visible(c, id) != null)
            return true;
        }
    return visible(c, InterfaceID.BANKPIN_KEYPAD) != null;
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
    if (e == null || e.getType() == null) return -1;
    if (worldAction(e.getType()) || e.getType() == MenuAction.CANCEL) return 0;
    int id = e.getParam1() >>> 16;
    if (PovSchema.tab(id)) return id;
    return id == InterfaceID.ORBS ? id : -1;
  }

  static int item(MenuEntry e, int group) {
    if (group != InterfaceID.INVENTORY && group != InterfaceID.WORNITEMS) return 0;
    int id = e.getItemId();
    return id > 0 && id <= ReplayItems.MAX_ID ? id : 0;
  }

  void action(Client c, MenuOptionClicked e, long t) {
    try {
      Gate g = gate;
      if (g == null
          || t - g.at > 120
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
          source == InterfaceID.INVENTORY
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
      Widget map = fixed ? c.getWidget(InterfaceID.Toplevel.MINIMAP) : c.getWidget(mode, 30);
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
      if (sensitive(c)) {
        suspend(t);
        return;
      }
      LocalPoint pos = player.getLocalLocation();
      int w = c.getViewportWidth(),
          h = c.getViewportHeight(),
          vx = c.getViewportXOffset(),
          vy = c.getViewportYOffset();
      int zoomScale = c.getScale();
      if (pos == null || w < 16 || h < 16 || zoomScale < 1) {
        suspend(t);
        return;
      }
      int cw = c.getCanvasWidth(), ch = c.getCanvasHeight();
      if (c.isStretchedEnabled()) {
        java.awt.Dimension size = c.getRealDimensions();
        if (size != null) {
          cw = size.width;
          ch = size.height;
        }
      }
      if (cw < 16
          || ch < 16
          || cw > 16384
          || ch > 16384
          || vx < 0
          || vy < 0
          || w > cw - vx
          || h > ch - vy
          || zoomScale > 65536) {
        suspend(t);
        return;
      }
      int floor = Perspective.getTileHeight(c, pos, player.getWorldLocation().getPlane());
      boolean gpu = c.isGpu();
      float ex = gpu ? c.getCameraFpX() : c.getCameraX(),
          ey = gpu ? c.getCameraFpY() : c.getCameraY();
      float ez = gpu ? c.getCameraFpZ() : c.getCameraZ();
      int yaw = gpu ? angle(c.getCameraFpYaw()) : c.getCameraYaw() & 16383;
      int pitch = gpu ? angle(c.getCameraFpPitch()) : c.getCameraPitch() & 16383;
      if (!Float.isFinite(ex + ey + ez)
          || pitch > 5000
          || Math.abs(ex - pos.getX()) > 30000
          || Math.abs(ey - pos.getY()) > 30000
          || Math.abs(floor - ez) > 30000) {
        suspend(t);
        return;
      }
      snapshot.begin().field(Math.round((ex - pos.getX()) * 4))
          .field(Math.round((ey - pos.getY()) * 4)).field(Math.round((floor - ez) * 4))
          .field(yaw).field(pitch).field(zoomScale).field(vx).field(vy)
          .field(w).field(h).field(cw).field(ch).store(buffer, CAM, t);
      boolean fixed = PovProjection.fixed(vx, vy, w, h, cw, ch);
      int mode = c.getTopLevelInterfaceId();
      boolean resizable = !fixed && c.isResized() && PovLayout.supported(mode);
      boolean showMap = (fixed || resizable) && showsMap(c, mode, fixed);
      if (fixed || resizable) {
        double zoom = showMap ? c.getMinimapZoom() : 0;
        int scale = zoom >= .25 && zoom <= 32 ? (int) Math.round(zoom * 256) : 1024;
        buffer.put(MINIMAP, t, c.getCameraYawTarget() & 16383, showMap ? scale : 0);
      }
      ready = true;
      effects.tick(buffer, t, c.getGameCycle(), pos.getSceneX(), pos.getSceneY());
      if (fixed || resizable) {
        details(c, player, t, showMap);
      }
      projectiles.tick(c, buffer, t, player, pos, floor);
      int prayers = 0;
      for (int i = 0; i < Math.min(32, PRAYERS.length); i++)
        if (c.isPrayerActive(PRAYERS[i])) prayers |= 1 << i;
      int book = c.getVarbitValue(VarbitID.SPELLBOOK);
      Widget selected = c.isWidgetSelected() ? c.getSelectedWidget() : null;
      int spell =
          selected != null && selected.getId() >>> 16 == InterfaceID.MAGIC_SPELLBOOK
              ? selected.getId() & 65535
              : -1;
      int selectedItem =
          selected != null && selected.getId() >>> 16 == InterfaceID.INVENTORY
              ? selected.getIndex()
              : -1;
      int hp = c.getBoostedSkillLevel(Skill.HITPOINTS);
      snapshot.begin().field(hp).field(c.getRealSkillLevel(Skill.HITPOINTS))
          .field(c.getBoostedSkillLevel(Skill.PRAYER)).field(c.getRealSkillLevel(Skill.PRAYER))
          .field(c.getEnergy()).field(c.getVarpValue(VarPlayerID.SA_ENERGY))
          .field(c.getVarpValue(VarPlayerID.OPTION_RUN)).field(c.getVarpValue(VarPlayerID.SA_ATTACK))
          .field(prayers).field(c.getVarbitValue(VarbitID.QUICKPRAYER_ACTIVE))
          .field(book).field(spell).field(selectedItem).field(c.getVarpValue(VarPlayerID.COM_MODE))
          .field(c.getVarpValue(VarPlayerID.OPTION_NODEF)).field(c.getVarpValue(VarPlayerID.LASTCASTSPELL))
          .store(buffer, VITAL, t);
      LocalPoint destination = showMap ? c.getLocalDestinationLocation() : null;
      if (destination == null) buffer.put(DEST, t, NONE);
      else buffer.put(DEST, t, destination.getX() - pos.getX(), destination.getY() - pos.getY());
      int tab = 0;
      Widget root = null;
      for (int group : PovSchema.TABS) {
        root = visible(c, group);
        if (root != null) {
          tab = group;
          break;
        }
      }
      if (fresh || t >= nextItems || tab == InterfaceID.COMBAT_INTERFACE && tab != lastGroup) {
        ReplayItems all = KillCamRuntime.captureItems(c);
        if (all != null) {
          if (all.inventory != null) buffer.put(BAG, t, slots(inventory, all.inventory));
          if (all.equipment != null) buffer.put(GEAR, t, slots(equipment, all.equipment));
        }
        nextItems = t + 400;
        fresh = false;
      }
      Rectangle panel = root != null ? root.getBounds() : new Rectangle();
      snapshot.begin().field(tab).field(panel.x).field(panel.y).field(panel.width).field(panel.height)
          .field(c.isResized() ? 1 : 0).store(buffer, PANEL, t);
      if (resizable
          && (nextLayout <= t
              || tab != lastGroup
              || hp != lastHp
              || mode != geometry[0]
              || c.getMouseCurrentButton() != 0
              || cw != gameFrame.width()
              || ch != gameFrame.height())) {
        gameFrame.read(c, mode, cw, ch);
        if (gameFrame.available() && PovLayout.valid(geometry)) buffer.put(LAYOUT, t, geometry);
        nextLayout = t + 80;
        lastHp = hp;
      } else if (!resizable) nextLayout = 0;
      if (tab != lastGroup
          || prayers != lastPrayer
          || book != lastBook
          || t >= nextIcons
          || panelX != panel.x
          || panelY != panel.y) {
        panelX = panel.x;
        panelY = panel.y;
        iconCount = 0;
        if (tab == InterfaceID.PRAYERBOOK
            || tab == InterfaceID.MAGIC_SPELLBOOK
            || tab == InterfaceID.COMBAT_INTERFACE) {
          collect(root, tab, panel, 0);
        }
        buffer.putPrefix(ICONS, t, icons, iconCount);
        lastGroup = tab;
        lastPrayer = prayers;
        lastBook = book;
        nextIcons = t + 150;
      }
      if (overReplay) {
        clearInput(t);
        return;
      }
      Widget chat = visible(c, InterfaceID.CHATBOX), orbs = visible(c, InterfaceID.ORBS);
      Rectangle mask = chat == null ? null : chat.getBounds();
      if (chat == null || mask.width > cw * .85 && mask.height > ch * .6)
        mask = new Rectangle(0, Math.max(0, ch - 165), Math.min(cw, 520), 165);
      Rectangle channels = null;
      if (fixed && h == PovProjection.EXPANDED_HEIGHT) {
        Widget text = c.getWidget(InterfaceID.Chatbox.CHATAREA);
        int top = text != null && text.isHidden() ? vy + h : ReplayResolution.FIXED_H;
        mask = new Rectangle(0, top, 519, ch - top);
      }
      if (resizable && gameFrame.available()) {
        if (gameFrame.shows(PovLayout.CHAT) || gameFrame.shows(PovLayout.CHANNELS)) {
          mask = gameFrame.bounds(PovLayout.CHAT);
          channels = gameFrame.bounds(PovLayout.CHANNELS);
        }
      }
      Gate g =
          new Gate(
              new Rectangle(vx, vy, w, h),
              mask,
              channels,
              panel,
              orbs == null ? new Rectangle() : orbs.getBounds(),
              t,
              fixed);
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
      boolean allowed = point != null && g.contains(point.getX(), point.getY());
      if (allowed) {
        buffer.put(POINTER, t, point.getX(), point.getY(), c.getMouseCurrentButton());
        if (tab == InterfaceID.INVENTORY && !c.isMenuOpen()) {
          try {
            drag.read(c, buffer, t, panel, inventory);
          } catch (RuntimeException | LinkageError unavailable) {
            drag.clear(buffer, t);
          }
        } else drag.clear(buffer, t);
      } else {
        buffer.put(POINTER, t, NONE);
        drag.clear(buffer, t);
      }
      if (!allowed || c.isMenuOpen() || c.isDraggingWidget()) {
        clearHover(t);
      } else if (t >= nextHover) {
        int activeTab = tab;
        bookLayer.sample(t, () -> books.read(c, buffer, t, activeTab, icons, iconCount,
            point.getX(), point.getY()));
        try {
          options.hover(c, buffer, t);
        } catch (RuntimeException | LinkageError unavailable) {
          buffer.put(HOVER, t, NONE);
        }
        nextHover = t + 40;
      }
      if (!c.isMenuOpen()) {
        PovOptions.Capture.close(buffer, t);
        nextMenu = 0;
      } else if (t >= nextMenu) {
        try {
          options.menu(c, buffer, t, g);
        } catch (RuntimeException | LinkageError unavailable) {
          PovOptions.Capture.close(buffer, t);
        }
        nextMenu = t + 60;
      }
    } catch (RuntimeException | LinkageError error) {
      suspend(t);
      if (!failed) {
        failed = true;
        LOG.debug("Skipped an unavailable Real View layer", error);
      }
    }
  }

  private void details(Client c, Player player, long t, boolean showMap) {
    statusLayer.sample(t, () -> status.read(c, buffer, t));
    numbersLayer.sample(t, () -> numbers.read(c, buffer, t));
    if (!showMap) {
      buffer.put(DOTS, t, NONE);
      nextDots = 0;
    } else if (t >= nextDots) {
      nextDots = t + 200;
      try {
        crowd.recordDots(dots, player.getTeam(), buffer, t);
      } catch (RuntimeException | LinkageError unavailable) {
        buffer.put(DOTS, t, NONE);
        nextDots = t + 1000;
      }
    }
  }

  private void collect(Widget w, int group, Rectangle limit, int depth) {
    if (w == null
        || w.isSelfHidden()
        || depth > 5
        || iconCount >= icons.length
        || w.getId() >>> 16 != group) return;
    if (PovBooks.tooltip(w.getId())) return;
    boolean combat = group == InterfaceID.COMBAT_INTERFACE;
    int id = w.getType() == 5 ? Math.max(0, w.getSpriteId()) : 0;
    if (combat && w.getType() == 4 && PovAttack.styleText(w.getId()))
      id = PovAttack.captionCode(w.getText());
    if (combat && w.getType() == 3 && w.getId() == InterfaceID.CombatInterface.SP_EMPTY)
      id = PovAttack.SPECIAL_BAR;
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
    Widget[] fixed = w.getStaticChildren(), dynamic = w.getChildren();
    if (fixed != null) for (Widget child : fixed) collect(child, group, limit, depth + 1);
    if (dynamic != null) for (Widget child : dynamic) collect(child, group, limit, depth + 1);
  }

  static int angle(float radians) {
    return Math.round(radians * (float) (8192 / Math.PI)) & 16383;
  }

  static int[] slots(int[] dest, ReplayItems.Stack[] items) {
    for (int i = 0; i < items.length; i++) {
      ReplayItems.Stack item = items[i];
      dest[i * 2] = item == null ? 0 : item.id;
      dest[i * 2 + 1] = item == null ? 0 : item.quantity;
    }
    return dest;
  }
}
