package se.sandr.killcam;

import java.awt.*;
import static java.awt.event.MouseEvent.*;
import static java.lang.Math.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.MouseListener;
import net.runelite.client.input.MouseWheelListener;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/** Draws replay frames and controls into RuneLite's game canvas. */
final class ReplayWindow extends Overlay implements KeyListener, MouseListener, MouseWheelListener {
  static final int WIDTH = 708, HEIGHT = 408;
  private static final int AUTO_AREA = 20;
  private static final int GRIP_SIZE = 16;
  private static final int MIN_DRAG_WIDTH = 144;
  private static final String TITLE = KillCamPlugin.NAME;
  private static final Color FRAME = new Color(109, 101, 82);
  private static final Color EDGE = new Color(166, 149, 113);
  private static final Color PANEL = new Color(25, 22, 17);
  private static final Color SHADE = new Color(25, 22, 17, 230);
  private static final Color LABEL = new Color(236, 218, 172);
  private static final Color TRACK = new Color(255, 255, 255, 75);
  private static final Color PROGRESS = ReplayProfileCard.YELLOW;
  private static final String[][] GUIDE = {
      {"Drag the scene", "Rotate camera"}, {"Hold Shift + drag", "Pan camera"},
      {"Scroll over the scene", "Zoom"}, {"Double-click middle button", "Reset camera"},
      {"Play button", "Play or pause"}, {"Click or drag timeline", "Seek"},
      {"Backpack or helmet", "Toggle items at death"},
      {"Hold Alt", "Show camera icon"}, {"Alt + drag", "Move window or camera icon"}, {"Alt + right-click", "Reset window or icon position"},
      {"Drag bottom-right corner", "Resize window"}, {"Right-click actor", "Examine player or NPC"},
      {"×", "Close replay"}
  };

  interface Controls {
    void send(int id, char op, int a, int b);
  }

  private ReplayCamera camera;

  // Observe only Alt. Leave the key event available for RuneLite's other movable overlays.
  @Override public synchronized void keyPressed(KeyEvent event) {
    if (camera != null && event.getKeyCode() == KeyEvent.VK_ALT && !event.isAltGraphDown()) camera.alt(true);
  }

  @Override public synchronized void keyReleased(KeyEvent event) {
    if (camera != null && event.getKeyCode() == KeyEvent.VK_ALT) camera.alt(false);
  }

  @Override public void keyTyped(KeyEvent event) {}

  @Override public synchronized void focusLost() {
    if (camera != null) camera.cancelPositioning();
    if (action == Action.NOTICE) {
      action = null;
      pressedButton = NOBUTTON;
    }
  }

  synchronized void camera(ReplayCamera value, boolean enabled) {
    camera = value;
    camera.enabled(enabled);
  }
  synchronized void restoreCameraLocation(Point location) {
    if (camera != null) camera.restore(location);
  }

  private enum Action { NOTICE, CAMERA, PLAY, SEEK, HELP, CLOSE, MOVE, RESET, RESIZE, PROFILE, INVENTORY, EQUIPMENT, STATS, INSPECT, BLOCK }

  private final Supplier<Dimension> canvasSize;
  private final Controls controls;
  private final Consumer<Point> saveLocation;
  private final IntConsumer saveArea;
  private final Rectangle canvas = new Rectangle();
  private final Rectangle bounds = new Rectangle();
  private final Rectangle guideBounds = new Rectangle();
  private Frame displayed, spare;
  private final Rectangle titleArea = new Rectangle();
  private ReplayProfileCard profile;
  private ReplayMenu inspection;
  private int playerCombat;
  private ReplayMenuFont menuFont;
  private ReplayTargets paintedTargets, queuedTargets;
  private final Rectangle inspectBounds = new Rectangle();
  private boolean unpainted;
  private int inspectX, inspectY, inspectStart;

  private Layout layout;
  private Point replayLocation, pointer, anchor, lastPointer;
  private Rectangle dragStart;
  private Action action, clickedAction;
  private int pressedButton, blockedButtons, blockedClicks, clickedButton, clickedSceneId;
  private boolean moved;
  private int sceneId, time, duration, availableFrom, replayArea;
  private boolean fixed, open, closed, playing, hideHelp, helpOpen;
  private String title = TITLE, playerName, bankValue;
  private ReplayStats displayedProfile;
  private ReplayItemPanel itemPanel;
  private BufferedImage displayedSkill, displayedBoss, displayedCoins;

  ReplayWindow(Supplier<Dimension> canvasSize, Point location, Consumer<Point> saveLocation,
      IntConsumer saveArea, Controls controls) {
    this.canvasSize = canvasSize;
    this.replayLocation = location;
    this.saveLocation = saveLocation;
    this.saveArea = saveArea;
    this.controls = controls;
    setPosition(OverlayPosition.DYNAMIC);
    setLayer(OverlayLayer.ALWAYS_ON_TOP);
    setMovable(false);
    setPriority(Overlay.PRIORITY_HIGHEST);
  }

  @Override
  public synchronized Dimension render(Graphics2D graphics) {
    if (!open && (camera == null || !camera.visible())) return null;
    Dimension size = canvasSize.get();
    canvas.setSize(size);
    if (!open) {
      Graphics2D badge = (Graphics2D) graphics.create();
      badge.translate(-getBounds().x, -getBounds().y);
      camera.paint(badge,canvas,null,pointer);
      badge.dispose();
      return null;
    }
    Rectangle next = replayBounds(canvas, fixed, replayArea);
    if (replayLocation != null) {
      next.setLocation(clampLocation(replayLocation, canvas, next.getSize()));
    }
    bounds.setBounds(next);
    if (bounds.isEmpty()) return null;
    if (layout == null || layout.width != bounds.width || layout.height != bounds.height) {
      layout = new Layout(bounds.width, bounds.height, hideHelp);
    }
    // OverlayRenderer translates to its previous reported location before calling render.
    Graphics2D g = (Graphics2D) graphics.create();
    g.translate(-getBounds().x, -getBounds().y);
    g.clip(canvas);
    Graphics2D replay = (Graphics2D) g.create(bounds.x, bounds.y, bounds.width, bounds.height);
    paintReplay(replay);
    replay.dispose();
    if (inspection != null) inspection.paint(g, canvas, bounds.x + inspectX, bounds.y + inspectY,
        pointer, inspectStart, inspectBounds);
    if (camera != null && camera.visible()) camera.paint(g,canvas,bounds,pointer);
    if (helpOpen) paintGuide(g);
    else guideBounds.setBounds(0, 0, 0, 0);
    g.dispose();
    getBounds().setLocation(bounds.getLocation());
    return bounds.getSize();
  }

  private void paintReplay(Graphics2D g) {
    int width = layout.width, height = layout.height;
    g.setColor(Color.BLACK);
    g.fillRect(0, 0, width, height);
    if (displayed != null && width > 4 && height > 4) {
      displayed.draw(g, width - 4, height - 4);
      if (unpainted) {
        ReplayTargets old = paintedTargets;
        paintedTargets = queuedTargets;
        queuedTargets = old;
        unpainted = false;
      }
      if (paintedTargets != null) paintedTargets.loot.paint(g, width - 4, height - 4);
    }
    g.setColor(EDGE);
    g.drawRect(1, 1, width - 3, height - 3);
    int headerHeight = paintHeader(g);
    paintProfile(g, headerHeight);
    if (pointer != null && bounds.contains(pointer) || action == Action.SEEK) {
      paintPlayback(g);
    }
    paintGrip(g);
  }

  private int paintHeader(Graphics2D g) {
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    Font font = FontManager.getRunescapeBoldFont().deriveFont(24f);
    int available = layout.headerWidth - 16;
    while (font.getSize() > 12 && g.getFontMetrics(font).stringWidth(title) > available) {
      font = font.deriveFont(font.getSize2D() - 4f);
    }
    g.setFont(font);
    FontMetrics metrics = g.getFontMetrics();
    Rectangle header = new Rectangle(2, 2, min(layout.headerWidth, metrics.stringWidth(title) + 16),
        min(layout.height - 4, metrics.getHeight() + 6));
    paintBox(g, header, PANEL);
    titleArea.setBounds(header);
    Graphics2D caption = (Graphics2D) g.create(header.x, header.y, header.width, header.height);
    caption.setColor(LABEL);
    caption.drawString(title, 8, 3 + metrics.getAscent());
    caption.dispose();
    paintButton(g, layout.close, "×", 26f);
    if (!hideHelp) paintButton(g, layout.help, "?", 16f);
    return header.y + header.height;
  }

  private void paintButton(Graphics2D g, Rectangle button, String text, float size) {
    paintBox(g, button, PANEL);
    g.setColor(over(button) ? PROGRESS : LABEL);
    g.setFont(FontManager.getRunescapeBoldFont().deriveFont(size));
    FontMetrics font = g.getFontMetrics();
    g.drawString(text, button.x + (button.width - font.stringWidth(text)) / 2,
        button.y + (button.height - font.getHeight()) / 2 + font.getAscent());
  }

  private static void paintBox(Graphics2D g, Rectangle box, Color color) {
    if (box.isEmpty()) return;
    g.setColor(color);
    g.fillRect(box.x, box.y, box.width, box.height);
    g.setColor(FRAME);
    g.drawRect(box.x, box.y, box.width - 1, box.height - 1);
  }

  private void paintProfile(Graphics2D graphics, int headerHeight) {
    itemPanel.clearBounds();
    int x = 8, y = headerHeight + 4;
    int room = layout.height - y - min(42, layout.height / 4);
    // Keep the collapsed tabs clear of the player at the centre, also in fixed mode.
    double scale = min(1.10, min((layout.width / 2. - x - 6) / (ReplayProfileCard.WIDTH + 32),
        (double) room / ReplayProfileCard.HEIGHT));
    // Keep the restore button available if a minimized replay is resized with Stats selected.
    if (profile.minimized && layout.width >= MIN_DRAG_WIDTH) scale = max(scale, ReplayProfileCard.MIN_SCALE);
    else if (itemPanel.showInsteadOfCard(layout.width)) scale = 0;
    int panelX = 6;
    profile.layout(x, y, scale);
    if (!profile.area.isEmpty()) {
      Graphics2D g = (Graphics2D) graphics.create(x, y, profile.area.width, profile.area.height);
      profile.paint(g, playerName, displayedProfile, displayedSkill, displayedBoss, displayedCoins,
          bankValue, scale, over(profile.toggle));
      g.dispose();
      panelX = x + profile.area.width + 3;
    }
    if (profile.minimized) return;
    itemPanel.time = time;
    itemPanel.paint(graphics, panelX, y,
        layout.width, layout.controls.y - 3, layout.help.x,
        pointer == null ? -1 : pointer.x - bounds.x, pointer == null ? -1 : pointer.y - bounds.y);
  }

  private void paintPlayback(Graphics2D g) {
    if (layout.controls.isEmpty()) return;
    paintBox(g, layout.controls, SHADE);
    int x = layout.play.x + layout.play.width / 2, y = layout.controls.y + layout.controls.height / 2;
    g.setColor(over(layout.play) ? PROGRESS : Color.WHITE);
    if (playing) {
      g.fillRoundRect(x - 5, y - 7, 4, 14, 2, 2);
      g.fillRoundRect(x + 2, y - 7, 4, 14, 2, 2);
    } else {
      g.fillPolygon(new int[] {x - 4, x - 4, x + 7}, new int[] {y - 8, y + 8, y}, 3);
    }
    int start = layout.trackStart(), width = layout.trackWidth();
    int head = duration == 0 ? 0 : (int) round(width * time / (double) duration);
    g.setColor(TRACK);
    g.fillRoundRect(start, y - 2, width, 4, 4, 4);
    int missing = duration == 0 ? 0 : (int) round(width * availableFrom / (double) duration);
    if (missing > 0) {
      g.setColor(PANEL);
      g.fillRect(start, y - 2, missing, 4);
      g.setColor(Color.GRAY);
      g.drawLine(start + missing, y - 4, start + missing, y + 4);
    }
    g.setColor(PROGRESS);
    g.fillRoundRect(start + missing, y - 2, max(0, head - missing), 4, 4, 4);
    g.setColor(Color.WHITE);
    g.fillOval(start + head - 5, y - 5, 10, 10);
  }

  private void paintGrip(Graphics2D g) {
    int right = layout.width - 4, bottom = layout.height - 4;
    g.setColor(SHADE);
    g.fillPolygon(new int[] {right - 12, right + 1, right + 1},
        new int[] {bottom + 1, bottom - 12, bottom + 1}, 3);
    g.setColor(over(layout.grip) ? PROGRESS : EDGE);
    for (int length = 3; length <= 9; length += 3) {
      g.drawLine(right - length, bottom, right, bottom - length);
    }
  }

  private void paintGuide(Graphics2D g) {
    Font key = FontManager.getRunescapeBoldFont().deriveFont(12f);
    Font detail = FontManager.getRunescapeSmallFont().deriveFont(12f);
    FontMetrics keyMetrics = g.getFontMetrics(key), detailMetrics = g.getFontMetrics(detail);
    int column = 0, details = 0;
    for (String[] row : GUIDE) {
      column = max(column, keyMetrics.stringWidth(row[0]));
      details = max(details, detailMetrics.stringWidth(row[1]));
    }
    int rowHeight = max(keyMetrics.getHeight(), detailMetrics.getHeight()) + 3;
    int width = min(column + details + 30, canvas.width);
    int height = min(GUIDE.length * rowHeight + 16, canvas.height);
    int x = max(0, min(bounds.x + layout.help.x + layout.help.width - width, canvas.width - width));
    int y = max(0, min(bounds.y + layout.help.height + 2, canvas.height - height));
    guideBounds.setBounds(x, y, width, height);
    Graphics2D menu = (Graphics2D) g.create(x, y, width, height);
    paintBox(menu, new Rectangle(0, 0, width, height), PANEL);
    for (int i = 0; i < GUIDE.length; i++) {
      int baseline = 8 + rowHeight * i + keyMetrics.getAscent();
      menu.setFont(key);
      menu.setColor(LABEL);
      menu.drawString(GUIDE[i][0], 8, baseline);
      menu.setFont(detail);
      menu.drawString(GUIDE[i][1], column + 20, baseline);
    }
    menu.dispose();
  }

  private boolean over(Rectangle local) {
    return pointer != null && local.contains(pointer.x - bounds.x, pointer.y - bounds.y);
  }

  private Action hit(Point point, int button, boolean alt) {
    boolean left = button == BUTTON1, right = button == BUTTON3;
    if (camera != null && camera.contains(point) && (left || right)) return Action.NOTICE;
    if (!open || layout == null) return null;
    if (inspection != null && inspectBounds.contains(point)) return Action.BLOCK;
    int x = point.x - bounds.x, y = point.y - bounds.y;
    if (bounds.contains(point)) {
      if (alt && left) return Action.MOVE;
      if (alt && right) return Action.RESET;
      if (left && layout.help.contains(x, y)) return Action.HELP;
      if (left && layout.close.contains(x, y)) return Action.CLOSE;
    }
    if (guideBounds.contains(point)) return Action.BLOCK;
    if (!bounds.contains(point)) return null;
    if (layout.grip.contains(x, y) && left) return Action.RESIZE;
    if (layout.play.contains(x, y) && left) return Action.PLAY;
    if (layout.timeline.contains(x, y) && left) return Action.SEEK;
    if (layout.close.contains(x, y) || layout.help.contains(x, y) || layout.controls.contains(x, y)) return Action.BLOCK;
    if (itemPanel.stats.contains(x, y)) return left ? Action.STATS : Action.BLOCK;
    if (itemPanel.bag.contains(x, y)) return left ? Action.INVENTORY : Action.BLOCK;
    if (itemPanel.worn.contains(x, y)) return left ? Action.EQUIPMENT : Action.BLOCK;
    if (itemPanel.panel.contains(x, y)) return Action.BLOCK;
    if (profile.toggle.contains(x, y)) return left ? Action.PROFILE : Action.BLOCK;
    if (!right) return Action.CAMERA;
    if (profile.area.contains(x, y) || titleArea.contains(x, y) || layout.grip.contains(x, y)) return Action.BLOCK;
    return Action.INSPECT;
  }

  @Override
  public synchronized MouseEvent mousePressed(MouseEvent e) {
    pointer = e.getPoint();
    int button = e.getButton();
    int mask = 1 << button;
    blockedClicks &= ~mask;
    // A fresh press of the same button can follow a release outside the client.
    if (pressedButton == button) {
      pressedButton = NOBUTTON;
      action = null;
    }
    if (pressedButton != NOBUTTON) {
      if (open && (bounds.contains(pointer) || guideBounds.contains(pointer))) {
        blockedButtons |= mask;
        e.consume();
      }
      return e;
    }
    Action target = hit(pointer, button, e.isAltDown());
    dismissInspection();
    if (target == null) {
      helpOpen = false;
      guideBounds.setBounds(0, 0, 0, 0);
      return e;
    }
    e.consume();
    action = target;
    if (target == Action.NOTICE) camera.press(pointer, e.isAltDown());
    pressedButton = button;
    anchor = lastPointer = pointer;
    dragStart = new Rectangle(bounds);
    moved = false;
    if (action == Action.INSPECT && paintedTargets != null) {
      inspectX = pointer.x - bounds.x;
      inspectY = pointer.y - bounds.y;
      inspectStart = 0;
      inspection = paintedTargets.menu(inspectX - 2, inspectY - 2, bounds.width - 4, bounds.height - 4,
          playerName, playerCombat, menuFont);
      // Capture the menu text only. Playback and its clock are independent of this menu.
    }
    if (action == Action.SEEK) seek(pointer);
    return e;
  }

  @Override
  public synchronized MouseEvent mouseDragged(MouseEvent e) {
    pointer = e.getPoint();
    if (pressedButton == NOBUTTON) return e;
    e.consume();
    if (action == Action.NOTICE) {
      if (pressedButton == BUTTON1) camera.drag(pointer,canvas);
      return e;
    }
    if (!open || action == null) return e;
    if (action == Action.MOVE) {
      Point offset = new Point(dragStart.x + pointer.x - anchor.x, dragStart.y + pointer.y - anchor.y);
      replayLocation = clampLocation(offset, canvas, dragStart.getSize());
      moved |= !replayLocation.equals(dragStart.getLocation());
    } else if (action == Action.RESIZE) {
      resize(pointer);
    } else if (action == Action.SEEK) {
      seek(pointer);
    } else if (action == Action.CAMERA) {
      int dx = round((pointer.x - lastPointer.x) * WIDTH / (float) max(1, bounds.width));
      int dy = round((pointer.y - lastPointer.y) * HEIGHT / (float) max(1, bounds.height));
      if (dx != 0 || dy != 0) command(e.isShiftDown() ? 'm' : 'o', dx, dy);
    }
    lastPointer = pointer;
    return e;
  }

  @Override
  public synchronized MouseEvent mouseReleased(MouseEvent e) {
    pointer = e.getPoint();
    int mask = 1 << e.getButton();
    if ((blockedButtons & mask) != 0) {
      blockedButtons &= ~mask;
      blockedClicks |= mask;
      e.consume();
      return e;
    }
    if (pressedButton == NOBUTTON || e.getButton() != pressedButton) return e;
    e.consume();
    blockedClicks |= mask;
    Action released = action;
    clickedButton = pressedButton;
    clickedAction = released;
    clickedSceneId = sceneId;
    pressedButton = NOBUTTON;
    action = null;
    if (released == Action.NOTICE && camera != null) {
      camera.release(pointer, e.getButton() == BUTTON3);
      return e;
    }
    if (!open || released == null) return e;
    // Click actions require release over the original control. Drag and seek always finish.
    if (released != Action.MOVE && released != Action.RESET && released != Action.RESIZE && released != Action.SEEK
        && hit(pointer, e.getButton(), e.isAltDown()) != released) return e;
    switch (released) {
      case MOVE:
        if (moved) saveLocation.accept(replayLocation);
        break;
      case RESET:
        replayLocation = null;
        saveLocation.accept(null);
        break;
      case RESIZE:
        if (moved) {
          saveArea.accept(replayArea);
          saveLocation.accept(replayLocation);
        }
        break;
      case SEEK:
        seek(pointer);
        break;
      case PLAY:
        command('p', 0, 0);
        break;
      case PROFILE:
        profile.minimized = !profile.minimized;
        if (profile.minimized) itemPanel.clearBounds();
        break;
      case STATS:
        itemPanel.select(3);
        break;
      case INVENTORY:
      case EQUIPMENT:
        itemPanel.toggle(released == Action.EQUIPMENT);
        break;
      case HELP:
        helpOpen = !helpOpen;
        if (!helpOpen) guideBounds.setBounds(0, 0, 0, 0);
        break;
      case CLOSE:
        command('x', 0, 0);
        end();
        break;
      default:
        break;
    }
    return e;
  }

  @Override
  public synchronized MouseEvent mouseClicked(MouseEvent e) {
    int mask = 1 << e.getButton();
    if ((blockedClicks & mask) == 0) return e;
    e.consume();
    blockedClicks &= ~mask;
    if (clickedButton == e.getButton()) {
      if (open && sceneId == clickedSceneId && clickedAction == Action.CAMERA
          && clickedButton == BUTTON2 && e.getClickCount() == 2) {
        command('r', 0, 0);
      }
      clickedButton = NOBUTTON;
    }
    return e;
  }

  @Override
  public synchronized MouseWheelEvent mouseWheelMoved(MouseWheelEvent e) {
    if (inspection != null && nearInspection(e.getPoint())) {
      int last = inspection.rows.size() - ReplayMenu.pageSize(canvas.height);
      inspectStart = max(0, min(last, inspectStart + e.getWheelRotation()));
      e.consume();
      return e;
    }
    pointer = e.getPoint();
    Action target = hit(pointer, BUTTON1, false);
    if (target != null) {
      e.consume();
      if (target == Action.CAMERA) command('z', e.getWheelRotation(), 0);
    }
    return e;
  }

  private boolean nearInspection(Point p) {
    if (inspectBounds.isEmpty()) return abs(p.x - bounds.x - inspectX) <= 12
        && abs(p.y - bounds.y - inspectY) <= 12;
    return inspectBounds.intersects(p.x - 12, p.y - 12, 25, 25);
  }

  private void dismissInspection() {
    inspection = null;
    inspectBounds.setBounds(0, 0, 0, 0);
  }

  @Override public synchronized MouseEvent mouseMoved(MouseEvent e) {
    pointer = e.getPoint();
    if (inspection != null && !nearInspection(pointer)) dismissInspection();
    return e;
  }
  @Override public MouseEvent mouseEntered(MouseEvent e) { return mouseMoved(e); }
  @Override public synchronized MouseEvent mouseExited(MouseEvent e) {
    pointer = null;
    dismissInspection();
    return e;
  }

  private void seek(Point point) {
    int x = point.x - bounds.x - layout.trackStart();
    double fraction = max(0., min(1., x / (double) max(1, layout.trackWidth())));
    int next = max(availableFrom, (int) round(duration * fraction));
    if (next != time || playing) {
      time = next;
      playing = false;
      command('t', time, 0);
    }
  }

  private void resize(Point point) {
    double dx = point.x - anchor.x;
    double dy = (point.y - anchor.y) * ((double) WIDTH / HEIGHT);
    double change = abs(dx) >= abs(dy) ? dx : dy;
    if (!moved && abs(change) < 3) return;
    double width = max(MIN_DRAG_WIDTH, dragStart.width + change);
    double area = 100. * width * width * HEIGHT / ((double) WIDTH * canvas.width * canvas.height);
    int percent = (int) round(max(1., min(100., area)));
    Rectangle size = replayBounds(canvas, fixed, percent);
    if (size.getSize().equals(bounds.getSize())) return;
    replayLocation = clampLocation(dragStart.getLocation(), canvas, size.getSize());
    replayArea = percent;
    moved = true;
  }

  private static Point clampLocation(Point offset, Rectangle canvasBounds, Dimension size) {
    return new Point(
        max(0, min(offset.x, canvasBounds.width - size.width)),
        max(0, min(offset.y, canvasBounds.height - size.height)));
  }

  static Rectangle replayBounds(Rectangle visibleCanvas, boolean fixed, int customArea) {
    int margin = visibleCanvas.width > 50 && visibleCanvas.height > 50 ? 8 : 0;
    int area = customArea > 0 ? min(customArea, 100) : AUTO_AREA;
    double fit = min((visibleCanvas.width - 2. * margin) / WIDTH,
        (visibleCanvas.height - 2. * margin) / HEIGHT);
    double limit = sqrt((double) visibleCanvas.width * visibleCanvas.height * area / (100. * WIDTH * HEIGHT));
    double preferred = customArea > 0 ? fit : fixed ? .5 : 1.;
    double scale = min(preferred, min(fit, limit));
    int width = (int) (WIDTH * scale), height = (int) (HEIGHT * scale);
    return new Rectangle(visibleCanvas.x + visibleCanvas.width - width - margin, visibleCanvas.y + margin,
        width, height);
  }

  synchronized void setFixed(boolean fixed) { this.fixed = fixed; }
  synchronized void setReplayArea(int area) { replayArea = area; }

  synchronized void setHelpHidden(boolean hidden) {
    if (hidden == hideHelp) return;
    hideHelp = hidden;
    if (layout != null) layout = new Layout(layout.width, layout.height, hidden);
    if (hidden) {
      helpOpen = false;
      guideBounds.setBounds(0, 0, 0, 0);
    }
  }

  synchronized void open(int id, ReplayClip clip) {
    if (closed) return;
    end();
    sceneId = id;
    title = clip.kind != ReplayDetails.HCW ? TITLE + " · " + ReplayDetails.label(clip.kind)
        : clip.pkVictim == null ? TITLE : TITLE + " · PK";
    String name = clip.name.replace('\u00a0', ' ').strip();
    playerName = name.isEmpty() ? "Player" : name;
    playerCombat = ReplayMenu.combat(clip.levels.at(clip.eventTime()));
    profile = new ReplayProfileCard();
    itemPanel = new ReplayItemPanel(clip);
    displayedProfile = clip.stats;
    bankValue = LocalBankValue.label(clip.bank);
    duration = clip.duration;
    time = availableFrom = clip.availableFrom;
    playing = true;
    open = true;
  }

  private boolean currentScene(int id) { return open && sceneId == id; }

  synchronized void setProfile(int id, ReplayStats stats, BufferedImage skill, BufferedImage boss) {
    if (!currentScene(id)) return;
    displayedProfile = stats;
    displayedSkill = skill;
    displayedBoss = boss;
  }

  synchronized void loadMenuFont(net.runelite.api.Client client) {
    if (menuFont != null || closed) return;
    try {
      menuFont = ReplayMenuFont.load(client);
    } catch (RuntimeException unavailable) {
      // The client may have changed state while loading. The bundled text rendering still works.
      org.slf4j.LoggerFactory.getLogger(ReplayWindow.class).debug("Replay menu font unavailable", unavailable);
    }
  }

  synchronized void configureItems(int id, SpriteManager sprites, Runnable load) {
    if (currentScene(id)) itemPanel.configure(sprites, load);
  }

  synchronized boolean loadItems(int id, SpriteManager sprites, ItemManager items, int count) {
    return !currentScene(id) || itemPanel.loadBatch(sprites, items, count);
  }

  synchronized void setCoinIcon(int id, BufferedImage coins) {
    if (currentScene(id)) displayedCoins = coins;
  }

  // Frames arrive serially from the replay worker. Scale there, never while holding
  // the overlay lock. The game thread only blits, even if it runs faster than playback.
  void frame(byte[] bytes) {
    frame(bytes, null);
  }

  void frame(byte[] bytes, ReplayRaster source) {
    if (bytes.length != (source == null ? 12 + WIDTH * HEIGHT * 3 : 12)) return;
    ByteBuffer frame = ByteBuffer.wrap(bytes);
    int id = frame.getInt();
    int flags = frame.get() & 255;
    frame.get(); // Playback speed.
    int frameTime = frame.getShort() & 65535;
    frame.getInt(); // Current and maximum HP.
    Frame next;
    int width, height;
    synchronized (this) {
      if (!currentScene(id)) return;
      next = spare;
      spare = null;
      width = bounds.width - 4;
      height = action == Action.RESIZE ? 0 : bounds.height - 4;
    }
    if (next == null) next = new Frame();
    next.prepare(frame, source, width, height);
    synchronized (this) {
      if (!currentScene(id)) return;
      // Frames may arrive faster than RuneLite paints. Only the overlay can change the visible hit map.
      if (source != null) {
        ReplayTargets recycled = queuedTargets;
        queuedTargets = source.targets;
        source.targets = recycled == null ? new ReplayTargets() : recycled;
      } else queuedTargets = null;
      unpainted = true;
      spare = displayed;
      displayed = next;
      if (action != Action.SEEK) {
        time = frameTime;
        playing = (flags & 1) != 0;
      }
    }
  }

  private static final class Frame {
    private final BufferedImage raw = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    private final int[] pixels = ((DataBufferInt) raw.getRaster().getDataBuffer()).getData();
    private BufferedImage scaled;

    void prepare(ByteBuffer frame, ReplayRaster source, int width, int height) {
      if (source != null) {
        System.arraycopy(source.rgb, 0, pixels, 0, pixels.length);
      } else {
        for (int i = 0; i < pixels.length; i++)
          pixels[i] = (frame.get() & 255) | ((frame.get() & 255) << 8) | ((frame.get() & 255) << 16);
      }
      // Bound the two scaled images to 8 MiB total, including on very large displays.
      if (width <= 0 || height <= 0 || (long) width * height > 1024 * 1024) {
        scaled = null;
        return;
      }
      if (!fits(width, height))
        scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = scaled.createGraphics();
      try {
        scale(g, 0, 0, width, height);
      } finally {
        g.dispose();
      }
    }

    private boolean fits(int width, int height) {
      return scaled != null && scaled.getWidth() == width && scaled.getHeight() == height;
    }

    void draw(Graphics2D g, int width, int height) {
      if (fits(width, height)) g.drawImage(scaled, 2, 2, null);
      else scale(g, 2, 2, width, height);
    }

    // Use the original pixels for a paused frame, a resize or the first frame before layout.
    private void scale(Graphics2D g, int x, int y, int width, int height) {
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.drawImage(raw, x, y, width, height, null);
    }
  }

  private void command(char op, int a, int b) {
    if (open) controls.send(sceneId, op, a, b);
  }

  synchronized void end() {
    paintedTargets = queuedTargets = null;
    unpainted = false;
    dismissInspection();
    open = helpOpen = false;
    displayed = spare = null;
    // The notification has its own lifecycle, even if a replay ends during the drag.
    if (action != Action.NOTICE) action = null;
    bounds.setBounds(0, 0, 0, 0);
    guideBounds.setBounds(0, 0, 0, 0);
    displayedProfile = null;
    profile = null;
    itemPanel = null;
    displayedSkill = displayedBoss = displayedCoins = null;
  }

  synchronized void close() {
    closed = true;
    if (camera != null) camera.enabled(false);
    end();
  }

  private static final class Layout {
    final int width, height, headerWidth;
    final Rectangle close, help, grip, controls, play, timeline;

    Layout(int width, int height, boolean hideHelp) {
      this.width = width;
      this.height = height;
      int contentWidth = max(0, width - 4), contentHeight = max(0, height - 4);
      int button = min(42, min(contentWidth, contentHeight));
      int helpWidth = hideHelp ? 0 : min(26, contentWidth - button);
      headerWidth = contentWidth - button - helpWidth;
      close = new Rectangle(width - 2 - button, 2, button, button);
      help = new Rectangle(close.x - helpWidth, 2, helpWidth, button);
      int margin = height >= 60 && width >= 80 ? 8 : 2;
      int barHeight = min(width < 480 ? 30 : 36, max(0, height - 2 * margin));
      controls = new Rectangle(margin, height - barHeight - margin, max(0, width - 2 * margin), barHeight);
      int playWidth = min(38, controls.width);
      play = new Rectangle(controls.x, controls.y, playWidth, barHeight);
      timeline = new Rectangle(controls.x + playWidth, controls.y, controls.width - playWidth, barHeight);
      int gripSize = min(GRIP_SIZE, min(width, height));
      grip = new Rectangle(width - gripSize, height - gripSize, gripSize, gripSize);
    }

    int trackInset() { return min(8, timeline.width / 2); }
    int trackStart() { return timeline.x + trackInset(); }
    int trackWidth() { return max(0, timeline.width - 2 * trackInset()); }
  }
}
