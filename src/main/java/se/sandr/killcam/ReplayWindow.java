package se.sandr.killcam;

import java.awt.*;
import static java.awt.event.MouseEvent.*;
import static java.lang.Math.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.runelite.api.Client;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.MouseListener;
import net.runelite.client.input.MouseWheelListener;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import se.sandr.killcam.KillCamConfig.ReplayStyle;

final class ReplayWindow extends Overlay implements KeyListener, MouseListener, MouseWheelListener {
  static final int WIDTH = 708, HEIGHT = 408;
  private static final int AUTO_AREA = 20;
  private static final long OPEN_CRT_MS = 420;
  private static final int GRIP_SIZE = 16;
  static final int MIN_DRAG_WIDTH = 144;
  private static final String TITLE = KillCamPlugin.REPLAY_TITLE;
  private static final Font TITLE_FONT = FontManager.getRunescapeBoldFont().deriveFont(24f);

  interface Controls {
    void send(int id, char op, int a, int b);
  }

  private ReplayCamera camera;
  synchronized boolean pointerOverReplay() {
    return open && pointer != null && (bounds.contains(pointer) || guideBounds.contains(pointer)
        || paintedInspection.contains(pointer));
  }

  @Override public synchronized void keyPressed(KeyEvent event) {
    if (camera != null && event.getKeyCode() == KeyEvent.VK_ALT && !event.isAltGraphDown()) camera.alt(true);
  }

  @Override public synchronized void keyReleased(KeyEvent event) {
    if (camera != null && event.getKeyCode() == KeyEvent.VK_ALT) camera.alt(false);
  }

  @Override public void keyTyped(KeyEvent event) {}

  @Override public synchronized void focusLost() {
    cancelVolume();
    if (camera != null) camera.cancelPositioning();
    if (moved && (action == Action.MOVE || action == Action.RESIZE)) {
      replayLocation = dragLocation;
      replayArea = dragArea;
    }
    if (pressedButton != NOBUTTON) blockedButtons |= 1 << pressedButton;
    pressedButton = clickedButton = NOBUTTON;
    action = clickedAction = null;
    pointer = null;
    dismissInspection();
  }

  synchronized void camera(ReplayCamera value, boolean enabled) {
    camera = value;
    camera.enabled(enabled);
  }
  synchronized void restoreCameraLocation(Point location) {
    if (camera != null) camera.restore(location);
  }

  private enum Action {
    NOTICE, CAMERA, PLAY, SEEK, MUTE, VOLUME, HELP, CLOSE, MOVE, RESET, RESIZE, PROFILE, INVENTORY, EQUIPMENT, STATS,
    INSPECT, BLOCK, REAL_VIEW, PK_CAM, DEATH_CAM, REPLAY_3D, SPLIT_SCREEN;

    boolean gesture() { return this == MOVE || this == RESET || this == RESIZE || this == SEEK || this == VOLUME; }
    boolean view() { return this == REAL_VIEW || this == PK_CAM || this == DEATH_CAM || this == REPLAY_3D || this == SPLIT_SCREEN; }
  }
  private static final Action[] ITEM_TABS = {Action.INVENTORY, Action.EQUIPMENT, Action.STATS};
  static final class Track {
    final ReplayClip clip;
    final String title;
    final ReplayProfileCard profile;
    final ReplayItemPanel items;
    final PovHud pov;
    private boolean viewed;

    Track(ReplayClip clip, ReplayStyle style) {
      this.clip = clip;
      title = clip.kind != ReplayDetails.HCW ? TITLE + " · " + ReplayDetails.label(clip.kind)
          : clip.pkVictim == null ? TITLE : TITLE + " · PK";
      String name = clip.name.replace('\u00a0', ' ').strip();
      profile = new ReplayProfileCard(name.isEmpty() ? "Player" : name, clip.stats, LocalBankValue.label(clip.bank));
      items = new ReplayItemPanel(clip);
      pov = clip.hasRealView() ? new PovHud(clip.pov, clip.levels, profile.name) : null;
      if (pov != null) {
        pov.roster(clip);
        profile.minimized = style != ReplayStyle.REPLAY_3D_ONLY;
      }
    }

    ReplayEffects.Timeline sounds(int time) {
      return clip.pov == null || clip.pov.total(PovTrack.SOUND) == 0 ? null
          : new ReplayEffects.Timeline(clip, time);
    }
  }

  private Track primary, alternate, track;
  private Consumer<UUID> onViewed;
  private volatile ReplayStyle replayStyle = ReplayStyle.BOTH;
  private boolean showingPov;
  private int renderedTime, presentedTime;
  private long audioCommand, renderedCommand;
  private boolean presentedPov;

  private final Supplier<Dimension> canvasSize;
  private final Controls controls;
  private final Consumer<Point> saveLocation;
  private final IntConsumer saveArea;
  private final LongSupplier animationClock;
  private BufferedImage openingImage, crtNoise;
  private int crtNoisePhase;
  private long openingStart = Long.MIN_VALUE;
  private boolean opening;
  private final Rectangle canvas = new Rectangle();
  private final Rectangle bounds = new Rectangle();
  private final Rectangle guideBounds = new Rectangle();
  private ReplayHelp guide;
  private Frame displayed, spare, pending, companionSpare;
  private SoftReference<SplitBuffers> parkedSplit;
  private final Rectangle titleArea = new Rectangle();
  private ReplayMenu inspection;
  private ReplayMenuFont menuFont;
  private ReplayTargets paintedTargets, companionTargets;
  private final Rectangle inspectBounds = new Rectangle();
  private final Rectangle paintedInspection = new Rectangle();
  private boolean unpainted;
  private volatile ReplayEffects.Timeline effects;
  ReplayEffects.Timeline effects() { return effects; }
  private volatile int replayVolume = 100;
  private int audibleVolume = 100, savedVolume = 100;
  private IntConsumer saveVolume = level -> {};

  int replayVolume() { return replayVolume; }
  synchronized void onVolume(IntConsumer save) { saveVolume = save; }

  synchronized void setReplayVolume(boolean enabled, int level) {
    cancelVolume();
    audibleVolume = max(1, min(100, level));
    replayVolume = savedVolume = enabled ? audibleVolume : 0;
  }

  private void cancelVolume() {
    if (action == Action.VOLUME || action == Action.MUTE) action = Action.BLOCK;
    replayVolume = savedVolume;
  }

  private void volume(int level) {
    replayVolume = max(0, min(100, level));
    if (replayVolume == savedVolume) return;
    savedVolume = replayVolume;
    if (savedVolume > 0) audibleVolume = savedVolume;
    saveVolume.accept(savedVolume);
  }

  private int inspectX, inspectY, inspectStart;

  private Layout layout;
  private Point replayLocation, dragLocation, pointer, anchor, lastPointer;
  private Rectangle dragStart;
  private Action action, clickedAction;
  private int pressedButton, blockedButtons, blockedClicks, clickedButton, clickedSceneId;
  private boolean moved;
  private int sceneId, time, duration, availableFrom;
  private double replayArea, dragArea;
  private volatile int renderWidth;
  private boolean fixed, open, closed, playing, hideHelp, helpOpen;

  ReplayWindow(Supplier<Dimension> canvasSize, Point location, Consumer<Point> saveLocation,
      IntConsumer saveArea, Controls controls) {
    this(canvasSize, location, saveLocation, saveArea, controls, KillCamRuntime::now);
  }

  ReplayWindow(Supplier<Dimension> canvasSize, Point location, Consumer<Point> saveLocation,
      IntConsumer saveArea, Controls controls, LongSupplier animationClock) {
    this.canvasSize = canvasSize;
    this.animationClock = animationClock;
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
    boolean split = displayed != null && displayed.companion != null;
    PovLayout resized=displayed==null || split ? null : displayed.resized;
    boolean gameFrame=displayed!=null && (split || displayed.fixed || resized!=null);
    Rectangle next = split ? ReplaySplit.bounds(canvas, replayArea) : requestedBounds(gameFrame, resized);
    if (replayLocation != null) {
      next.setLocation(clampLocation(replayLocation, canvas, next.getSize()));
    }
    bounds.setBounds(next);
    requestWidth(bounds, gameFrame, split);
    if (bounds.isEmpty()) return null;
    int bottom = !split && displayed != null && displayed.fixed
        ? displayed.fixedBottom : ReplayResolution.FIXED_H;
    if (layout == null || layout.width != bounds.width || layout.height != bounds.height
        || layout.gameFrame!=gameFrame || layout.resized!=resized || (layout.split != null) != split
        || layout.fixedBottom != bottom) {
      layout = new Layout(bounds.width, bounds.height, hideHelp, gameFrame, resized,
          alternate != null, replayStyle == ReplayStyle.BOTH, split, bottom);
    }
    // OverlayRenderer translates to prior location before render.
    Graphics2D g = (Graphics2D) graphics.create();
    g.translate(-getBounds().x, -getBounds().y);
    g.clip(canvas);
    Graphics2D replay = (Graphics2D) g.create(bounds.x, bounds.y, bounds.width, bounds.height);
    boolean newFrame = unpainted;
    paintOpening(replay);
    replay.dispose();
    if (newFrame && !unpainted && effects != null && action != Action.SEEK && renderedCommand == audioCommand)
      effects.present(renderedTime, playing, KillCamRuntime.now());
    if (inspection != null) inspection.paint(g, canvas, bounds.x + inspectX, bounds.y + inspectY,
        pointer, inspectStart, inspectBounds);
    paintedInspection.setBounds(inspectBounds);
    if (camera != null && camera.visible()) camera.paint(g, canvas, bounds, pointer, headerEnd(),
        min(layout.controls.y, layout.grip.y), track.items.panel);
    if (helpOpen) paintGuide(g);
    else guideBounds.setBounds(0,0,0,0);
    g.dispose();
    getBounds().setLocation(bounds.getLocation());
    return bounds.getSize();
  }

  private void paintOpening(Graphics2D g) {
    if (opening) {
      if (openingStart == Long.MIN_VALUE) openingStart = animationClock.getAsLong();
      float t = (animationClock.getAsLong() - openingStart) / (float) OPEN_CRT_MS;
      if (t < 1) {
        t = max(0, t);
        int width = layout.width, height = layout.height;
        double scale = min(1, sqrt(ReplayScale.MAX_PIXELS / ((double) width * height)));
        int w = max(1, (int) (width * scale)), h = max(1, (int) (height * scale));
        if (openingImage == null || openingImage.getWidth() != w || openingImage.getHeight() != h)
          openingImage = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D layer = openingImage.createGraphics();
        try {
          layer.setRenderingHints(g.getRenderingHints());
          layer.scale(w / (double) width, h / (double) height);
          paintReplay(layer);
        } finally { layer.dispose(); }
        float spread = smooth(min(1f, t / .32f));
        int sw = max(1, (int) (width * smooth(min(1f, t / .16f))));
        int sh = min(height, max(2, (int) (height * spread)));
        int sx = (width - sw) / 2, sy = (height - sh) / 2;
        float signal = smooth(max(0f, min(1f, (t - .22f) / .78f)));
        float visible = smooth(min(1f, t / .12f));
        g.setComposite(AlphaComposite.SrcOver.derive(visible));
        g.drawImage(openingImage, sx, sy, sw, sh, null);
        int phase = (int) (t * OPEN_CRT_MS / 140);
        if (crtNoise == null || phase != crtNoisePhase) {
          if (crtNoise == null) crtNoise = new BufferedImage(256, 144, BufferedImage.TYPE_INT_RGB);
          crtNoisePhase = phase;
          int[] noise = ((java.awt.image.DataBufferInt) crtNoise.getRaster().getDataBuffer()).getData();
          java.util.Random random = new java.util.Random(phase);
          for (int i = 0; i < noise.length; i++) noise[i] = (58 + random.nextInt(96)) * 0x010101;
        }
        g.setComposite(AlphaComposite.SrcOver.derive((1f - signal) * visible));
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(crtNoise, sx, sy, sw, sh, null);
        g.setComposite(AlphaComposite.SrcOver.derive((1f - signal) * visible * .17f));
        g.setColor(Color.BLACK);
        for (int y = sy; y < sy + sh; y += 3) g.fillRect(sx, y, sw, 1);
        return;
      }
      opening = false;
      openingImage = crtNoise = null;
    }
    paintReplay(g);
  }

  private static float smooth(float t) { return t * t * (3 - 2 * t); }

  synchronized void onViewed(Consumer<UUID> callback) { onViewed = callback; }

  private void presented(Track view, Graphics2D g, int width, int height, boolean real) {
    if (opening || helpOpen || view.viewed || onViewed == null || view.clip.playedId == null) return;
    int inset = real ? 0 : 2;
    if (!g.hitClip(inset, inset, width - 2 * inset, height - 2 * inset)) return;
    view.viewed = true;
    onViewed.accept(view.clip.playedId);
  }

  private void paintReplay(Graphics2D g) {
    PovHud pov = track.pov;
    ReplayProfileCard profile = track.profile;
    int width = layout.width, height = layout.height;
    g.setColor(Color.BLACK);
    g.fillRect(0, 0, width, height);
    boolean frameVisible = displayed != null && width > 4 && height > 4;
    boolean realFrame = frameVisible && layout.gameFrame;
    if (frameVisible) {
      if (unpainted) {
        paintedTargets = displayed.swapTargets(paintedTargets);
        companionTargets = displayed.companion == null ? null : displayed.companion.swapTargets(companionTargets);
        unpainted = false;
        presentedTime = renderedTime;
        presentedPov = showingPov;
      }
      if (realFrame) {
        if (layout.split != null) {
          paintPane(g, displayed, paintedTargets);
          paintPane(g, displayed.companion, companionTargets);
        } else displayed.drawGameFrame(g, width, height, pov, paintedTargets, renderedTime);
      } else {
        displayed.draw(g, width - 4, height - 4);
        if (paintedTargets != null) paintedTargets.loot.paint(g, width - 4, height - 4,
            paintedTargets.width, paintedTargets.height);
        if (pov != null && showingPov) pov.paint(g, width - 4, height - 4, renderedTime);
      }
    }
    boolean showProfile = !realFrame && !lockedRealView();
    if (!showProfile) {
      track.items.clearBounds();
      profile.area.setBounds(0, 0, 0, 0);
      profile.toggle.setBounds(0, 0, 0, 0);
    }
    boolean controls = showControls();
    int header = 0;
    if (!realFrame || controls) {
      if (realFrame && layout.split == null) keepNameVisible(g);
      ReplayFrame.crisp(g);
      ReplayFrame.border(g, width, height);
      header = paintHeader(g);
      if (showProfile) paintProfile(g, header);
      if (controls) paintPlayback(g);
      paintGrip(g);
    } else titleArea.setBounds(0, 0, 0, 0);
    if (realFrame && layout.split == null) pov.mouseover(g, width, height, renderedTime, header);
    if (frameVisible && layout.split == null) presented(displayed.view, g, width, height, realFrame);
  }

  private void paintPane(Graphics2D g, Frame frame, ReplayTargets targets) {
    Track view = frame.view;
    boolean pk = view.clip.pkVictim != null;
    layout.split.caption(g, pk, view.profile.name, frame.hp, frame.maxHp);
    boolean real = frame.fixed || frame.resized != null;
    Rectangle box = layout.split.pane(pk, nativeWidth(real, frame.resized), nativeHeight(real, frame.resized));
    if (box.width <= 4 || box.height <= 4) return;
    Graphics2D layer = (Graphics2D) g.create(box.x, box.y, box.width, box.height);
    try {
      if (real) {
        frame.drawGameFrame(layer, box.width, box.height, view.pov, targets, renderedTime);
        view.pov.mouseover(layer, box.width, box.height, renderedTime, 0);
      } else {
        frame.draw(layer, box.width - 4, box.height - 4);
        targets.loot.paint(layer, box.width - 4, box.height - 4, targets.width, targets.height);
        view.pov.paint(layer, box.width - 4, box.height - 4, renderedTime);
      }
      presented(view, layer, box.width, box.height, real);
    } finally { layer.dispose(); }
    layout.rememberPane(box, real, frame.resized, targets, view);
  }

  private boolean showControls() {
    return layout.split != null || pointer != null && bounds.contains(pointer)
        || action == Action.SEEK || action == Action.VOLUME || action == Action.RESIZE || helpOpen;
  }

  private int paintHeader(Graphics2D g) {
    ReplayFrame.button(g,layout.close,true,false,over(layout.close),action==Action.CLOSE);
    if (!hideHelp) ReplayFrame.button(g,layout.help,false,helpOpen,over(layout.help),action==Action.HELP);
    boolean switchable = canSwitchViews();
    if (switchable || layout.gameFrame || lockedRealView()) {
      titleArea.setBounds(0,0,0,0);
      ReplayViewSwitch tabs=layout.views;
      return switchable ? tabs.paint(g, showingPov, track.clip.pkVictim != null, layout.split != null,
          over(tabs.real) || over(tabs.pk), over(tabs.death), over(tabs.threeD), over(tabs.split)) : 0;
    }
    Font font = TITLE_FONT;
    String title = track.title;
    int available = layout.headerWidth - 20;
    while (font.getSize() > 12 && (g.getFontMetrics(font).stringWidth(title) > available
        || g.getFontMetrics(font).getHeight() > layout.close.height-4)) {
      font = font.deriveFont(font.getSize2D() - 4f);
    }
    g.setFont(font);
    FontMetrics metrics = g.getFontMetrics();
    titleArea.setBounds(2,layout.close.y,min(layout.headerWidth,metrics.stringWidth(title)+20),layout.close.height);
    if (titleArea.isEmpty()) return 0;
    Graphics2D caption = (Graphics2D)g.create(titleArea.x,titleArea.y,titleArea.width,titleArea.height);
    try {
      ReplayFrame.panel(caption,0,0,titleArea.width,titleArea.height);
      int baseline = (titleArea.height - metrics.getHeight())/2 + metrics.getAscent();
      PovHud.text(caption,title,10,baseline,ReplayFrame.LIGHT);
    } finally { caption.dispose(); }
    return titleArea.y + titleArea.height;
  }

  private int headerEnd() {
    return canSwitchViews() ? layout.views.right : titleArea.x + titleArea.width;
  }

  private void paintProfile(Graphics2D graphics, int headerHeight) {
    ReplayItemPanel itemPanel = track.items;
    ReplayProfileCard profile = track.profile;
    itemPanel.clearBounds();
    int x = 8, y = headerHeight + 4;
    int room = min(layout.height - min(42, layout.height / 4), layout.controls.y - 2) - y;
    double scale = min(1.10, min((layout.width / 2. - x - 6) / (ReplayProfileCard.WIDTH + 32),
        (double) room / ReplayProfileCard.HEIGHT));
    if (profile.minimized && layout.width >= MIN_DRAG_WIDTH) scale = max(scale, ReplayProfileCard.MIN_SCALE);
    else if (itemPanel.showInsteadOfCard(layout.width)) scale = 0;
    int panelX = 6;
    profile.layout(x, y, scale);
    if (!profile.area.isEmpty()) {
      Graphics2D g = (Graphics2D) graphics.create(x, y, profile.area.width, profile.area.height);
      profile.paint(g, scale, over(profile.toggle));
      g.dispose();
      panelX = x + profile.area.width + 3;
    }
    if (profile.minimized) return;
    itemPanel.time = presentedTime;
    int hoverX = pointer == null ? -1 : pointer.x - bounds.x;
    int hoverY = pointer == null ? -1 : pointer.y - bounds.y;
    itemPanel.paint(graphics, panelX, y,
        layout.width, layout.controls.y - 3, layout.help.x, headerEnd(), hoverX, hoverY);
    if (!opening && !helpOpen && inspection == null && action == null)
      profile.hover(graphics, hoverX, hoverY, layout.width, layout.controls.y, itemPanel);
  }

  private void keepNameVisible(Graphics2D g) {
    Rectangle prompt = layout.prompt;
    if (prompt != null) {
      g.copyArea(prompt.x, prompt.y, prompt.width, prompt.height, 0,
          layout.controls.y - prompt.y - prompt.height);
    }
  }

  private void paintPlayback(Graphics2D g) {
    if (layout.controls.isEmpty()) return;
    Rectangle bar=layout.controls;
    ReplayFrame.panel(g,bar.x,bar.y,bar.width,bar.height);
    ReplayBar buttons = layout.bar;
    ReplayFrame.play(g, buttons.play, playing, over(buttons.play), action == Action.PLAY);
    ReplayFrame.timeline(g, buttons.trackStart, bar.y + bar.height / 2, buttons.trackWidth, bar.height,
        buttons.offset(availableFrom, duration), buttons.offset(time, duration),
        over(buttons.timeline) || action == Action.SEEK);
    buttons.paintVolume(g, replayVolume, effects != null, over(buttons.speaker), action == Action.MUTE,
        over(buttons.slider) || action == Action.VOLUME);
  }

  private void paintGrip(Graphics2D g) {
    ReplayFrame.grip(g,layout.width,layout.height,over(layout.grip) || action==Action.RESIZE);
  }

  private boolean canSwitchViews() {
    return track != null && track.pov != null && (replayStyle == ReplayStyle.BOTH
        || alternate != null && replayStyle == ReplayStyle.REAL_VIEW_ONLY);
  }
  private boolean lockedRealView() {
    return track != null && track.pov != null && (showingPov || replayStyle == ReplayStyle.REAL_VIEW_ONLY);
  }

  private void paintGuide(Graphics2D g) {
    boolean free = !lockedRealView(), both = canSwitchViews(), icon = camera != null && camera.enabled();
    if (guide == null || !guide.matches(free, both, track.profile.minimized, icon))
      guide = new ReplayHelp(free, both, track.profile.minimized, icon, alternate != null);
    guide.paint(g, canvas, bounds, layout.help, layout.controls, guideBounds);
  }

  private void hideGuide() {
    helpOpen=false;
    guide=null;
    guideBounds.setBounds(0,0,0,0);
  }

  private boolean over(Rectangle local) {
    return pointer != null && local.contains(pointer.x - bounds.x, pointer.y - bounds.y);
  }

  private Action hit(Point point, int button, boolean alt) {
    boolean left = button == BUTTON1, right = button == BUTTON3;
    if (guideBounds.contains(point)) return Action.BLOCK;
    if (camera != null && camera.contains(point) && (left || right)) return Action.NOTICE;
    if (!open) return null;
    if (paintedInspection.contains(point)) return Action.BLOCK;
    if (!bounds.contains(point)) return null;
    if (layout == null || opening) return Action.BLOCK;
    int x = point.x - bounds.x, y = point.y - bounds.y;
    if (alt) {
      if (left) return Action.MOVE;
      if (right) return Action.RESET;
    }
    Action control = layout.controlAt(x, y, left, canSwitchViews());
    if ((control == Action.MUTE || control == Action.VOLUME) && effects == null) return Action.BLOCK;
    if (control != null) return control;
    if (layout.split != null) return right && !layout.grip.contains(x,y) ? Action.INSPECT : Action.BLOCK;
    if (!layout.worldAt(x, y)) return Action.BLOCK;
    if (!right && (lockedRealView() || unpainted && presentedPov)) return Action.BLOCK;
    ReplayItemPanel itemPanel = track.items;
    ReplayProfileCard profile = track.profile;
    int tab = itemPanel.tabAt(x, y);
    if (tab > 0) return left ? ITEM_TABS[tab - 1] : Action.BLOCK;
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
    blockedButtons &= ~mask;
    blockedClicks &= ~mask;
    if (pressedButton == button) {
      cancelVolume();
      pressedButton = NOBUTTON;
      action = null;
    }
    if (pressedButton != NOBUTTON) {
      if (pointerOverReplay()) {
        blockedButtons |= mask;
        e.consume();
      }
      return e;
    }
    Action target = hit(pointer, button, e.isAltDown());
    dismissInspection();
    if (target == null) {
      hideGuide();
      return e;
    }
    e.consume();
    action = target;
    if (target == Action.NOTICE) camera.press(pointer, e.isAltDown());
    pressedButton = button;
    anchor = lastPointer = pointer;
    dragStart = new Rectangle(bounds);
    dragLocation = replayLocation;
    dragArea = replayArea;
    moved = false;
    if (action == Action.INSPECT && paintedTargets != null) {
      inspectX = pointer.x - bounds.x;
      inspectY = pointer.y - bounds.y;
      inspectStart = 0;
      inspection = layout.inspect(paintedTargets, inspectX, inspectY, track, menuFont, presentedTime, presentedPov);
    }
    if (action == Action.SEEK) seek(pointer);
    if (action == Action.VOLUME) replayVolume = layout.bar.level(pointer.x - bounds.x);
    return e;
  }

  @Override
  public synchronized MouseEvent mouseDragged(MouseEvent e) {
    followPointer(e);
    if (pressedButton == NOBUTTON) {
      for (int button = BUTTON1; blockedButtons != 0 && button <= BUTTON3; button++)
        if ((blockedButtons & (1 << button)) != 0 && (e.getModifiersEx() & getMaskForButton(button)) != 0)
          e.consume();
      return e;
    }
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
    } else if (action == Action.VOLUME) {
      replayVolume = layout.bar.level(pointer.x - bounds.x);
    } else if (action == Action.CAMERA) {
      int dx = cameraDelta(pointer.x, lastPointer.x, anchor.x, WIDTH, dragStart.width);
      int dy = cameraDelta(pointer.y, lastPointer.y, anchor.y, HEIGHT, dragStart.height);
      if (dx != 0 || dy != 0) command(e.isShiftDown() ? 'm' : 'o', dx, dy);
    }
    lastPointer = pointer;
    return e;
  }

  private static int cameraDelta(int current, int last, int start, int nativeSize, int windowSize) {
    double scale = (double) nativeSize / max(1, windowSize);
    return (int) (round((current - start) * scale) - round((last - start) * scale));
  }

  @Override
  public synchronized MouseEvent mouseReleased(MouseEvent e) {
    followPointer(e);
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
    if (!open || released == null || !released.gesture() && released != hit(pointer, e.getButton(), e.isAltDown()))
      return e;
    switch (released) {
      case MOVE:
      case RESIZE:
        if (moved) {
          if (released == Action.RESIZE) saveArea.accept(savedArea());
          saveLocation.accept(replayLocation);
        }
        break;
      case RESET:
        replayLocation = null;
        saveLocation.accept(null);
        break;
      case SEEK:
        seek(pointer);
        break;
      case MUTE:
        volume(replayVolume > 0 ? 0 : audibleVolume);
        break;
      case VOLUME:
        volume(layout.bar.level(pointer.x - bounds.x));
        break;
      case PLAY:
        command('p', 0, 0);
        break;
      case REAL_VIEW:
      case REPLAY_3D:
        command('v', released == Action.REAL_VIEW ? ReplayPlayback.REAL_VIEW : ReplayPlayback.REPLAY_3D, presentedTime);
        break;
      case PK_CAM:
      case DEATH_CAM:
        command('v', released == Action.PK_CAM ? ReplayPlayback.PK_CAM : ReplayPlayback.DEATH_CAM, presentedTime);
        break;
      case SPLIT_SCREEN:
        command('v', ReplayPlayback.SPLIT_SCREEN, presentedTime);
        break;
      case PROFILE:
        track.profile.minimized = !track.profile.minimized;
        if (track.profile.minimized) track.items.clearBounds();
        break;
      case INVENTORY:
      case EQUIPMENT:
      case STATS:
        for (int i = 0; i < ITEM_TABS.length; i++) if (ITEM_TABS[i] == released) track.items.select(i + 1);
        break;
      case HELP:
        if (helpOpen) hideGuide();
        else helpOpen = true;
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
      if (open && sceneId == clickedSceneId && clickedAction == Action.CAMERA && !lockedRealView()
          && clickedButton == BUTTON2 && e.getClickCount() == 2) {
        command('r', 0, 0);
      }
      clickedButton = NOBUTTON;
    }
    return e;
  }

  @Override
  public synchronized MouseWheelEvent mouseWheelMoved(MouseWheelEvent e) {
    followPointer(e);
    if (action == Action.VOLUME) {
      e.consume();
      return e;
    }
    if (guide != null && guideBounds.contains(pointer)) {
      guide.scroll(e.getWheelRotation());
      e.consume();
      return e;
    }
    if (inspection != null) {
      int last = inspection.rows.size() - ReplayMenu.pageSize(canvas.height);
      inspectStart = max(0, min(last, inspectStart + e.getWheelRotation()));
      e.consume();
      return e;
    }
    Action target = hit(pointer, BUTTON1, false);
    if (target != null) {
      e.consume();
      if (action == null && (target == Action.MUTE || target == Action.VOLUME))
        volume(replayVolume - 5 * e.getWheelRotation());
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

  private void followPointer(MouseEvent e) {
    pointer = e.getPoint();
    if (inspection != null && !nearInspection(pointer)) dismissInspection();
  }

  @Override public synchronized MouseEvent mouseMoved(MouseEvent e) {
    followPointer(e);
    return e;
  }
  @Override public MouseEvent mouseEntered(MouseEvent e) { return mouseMoved(e); }
  @Override public synchronized MouseEvent mouseExited(MouseEvent e) {
    pointer = null;
    dismissInspection();
    return e;
  }

  private void seek(Point point) {
    int next = max(availableFrom, layout.bar.timeAt(point.x - bounds.x, duration));
    if (next != time || playing) {
      time = next;
      playing = false;
      command('t', time, 0);
    }
  }

  private void resize(Point point) {
    double dx = point.x - anchor.x;
    double ratio = layout.aspect();
    double dy = (point.y - anchor.y)*ratio;
    double change = abs(dx) >= abs(dy) ? dx : dy;
    if (!moved && abs(change) < 3) return;
    double width = max(MIN_DRAG_WIDTH, dragStart.width + change);
    double height = layout.split == null ? width / ratio : ReplaySplit.heightFor((int) round(width));
    double area = 100. * width * height / (canvas.width * (double) canvas.height);
    double percent = min(100., area);
    Rectangle size = layout.split != null ? ReplaySplit.bounds(canvas, percent)
        : layout.gameFrame ? clientBounds(canvas,percent,layout.resized) : replayBounds(canvas, fixed, percent);
    if (!moved && size.getSize().equals(bounds.getSize())) return;
    replayLocation = clampLocation(dragStart.getLocation(), canvas, size.getSize());
    replayArea = percent;
    requestWidth(size, layout.gameFrame, layout.split != null);
    moved = true;
  }

  private Rectangle requestedBounds(boolean gameFrame, PovLayout resized) {
    double area = !gameFrame && track.pov != null && replayArea == 0 ? 65 : replayArea;
    if (!canvas.isEmpty() && (area > 0 || !gameFrame)) {
      double height = MIN_DRAG_WIDTH * (double) nativeHeight(gameFrame, resized) / nativeWidth(gameFrame, resized);
      double minimum = 100. * MIN_DRAG_WIDTH * height / canvas.width / canvas.height;
      if (minimum > (area == 0 ? AUTO_AREA : area)) area = minimum;
    }
    return gameFrame ? clientBounds(canvas, area, resized) : replayBounds(canvas, fixed, area);
  }

  private void requestWidth(Rectangle size, boolean real, boolean split) {
    if (split) {
      renderWidth = primary.pov.loaded() && alternate.pov.loaded()
          ? ReplaySplit.panelWidth(size.width) : 0;
    } else renderWidth = real ? (track.pov.loaded() ? size.width : 0) : Math.max(0, size.width - 4);
  }

  private static Point clampLocation(Point offset, Rectangle canvasBounds, Dimension size) {
    return new Point(
        max(0, min(offset.x, canvasBounds.width - size.width)),
        max(0, min(offset.y, canvasBounds.height - size.height)));
  }

  static int toNative(int pixel,int size,int logical){
    return (int)((2L*pixel+1)*logical / (2L*max(1,size)));
  }
  static Rectangle fixedBounds(Rectangle canvas,int customArea){
    return clientBounds(canvas,customArea,null);
  }
  static Rectangle clientBounds(Rectangle canvas, double customArea, PovLayout resized) {
    return windowBounds(canvas, customArea, nativeWidth(true, resized), nativeHeight(true, resized), true, false);
  }

  static Rectangle replayBounds(Rectangle canvas, boolean fixed, double customArea) {
    return windowBounds(canvas, customArea, WIDTH, HEIGHT, false, fixed);
  }

  private static Rectangle windowBounds(Rectangle canvas, double customArea, int w, int h,
      boolean gameFrame, boolean fixed) {
    int margin = !gameFrame && canvas.width > 50 && canvas.height > 50 ? 8 : 0;
    double fit = min((canvas.width - 2. * margin) / w, (canvas.height - 2. * margin) / h);
    double area = customArea > 0 ? min(customArea, 100) : gameFrame ? fit <= 1 ? 100 : 65 : AUTO_AREA;
    double preferred = gameFrame || customArea > 0 ? fit : fixed ? .5 : 1.;
    double scale = min(preferred, min(fit, sqrt((double) canvas.width * canvas.height * area / (100. * w * h))));
    if (gameFrame && customArea == 0 && fit >= 1 && scale < 1) scale = 1;
    int width = gameFrame ? (int) round(w * scale) : (int) (w * scale + 1e-7);
    int height = gameFrame ? (int) round(h * scale) : (int) (h * scale + 1e-7);
    return new Rectangle(canvas.x + canvas.width - width - margin, canvas.y + margin, width, height);
  }

  synchronized void setFixed(boolean fixed) { this.fixed = fixed; }
  private int savedArea() { return replayArea <= 0 ? 0 : max(1, (int) round(replayArea)); }
  synchronized void setReplayArea(int area) { if (area != savedArea()) replayArea = area; }
  int replayWidth() { return renderWidth; }

  ReplayStyle replayStyle() { return replayStyle; }

  synchronized void setReplayStyle(ReplayStyle style) {
    if (style == replayStyle) return;
    replayStyle = style;
    if (style == ReplayStyle.REPLAY_3D_ONLY) discardSplit();
    if (lockedRealView() && action == Action.CAMERA) action = Action.BLOCK;
    refreshViews();
    dismissInspection();
  }

  synchronized void setHelpHidden(boolean hidden) {
    if (hidden == hideHelp) return;
    hideHelp = hidden;
    refreshViews();
    if (hidden) hideGuide();
  }

  private void refreshViews() {
    if (action != null && action.view()) action = Action.BLOCK;
    guide = null;
    if (layout != null) layout = new Layout(layout.width, layout.height, hideHelp, layout.gameFrame,
        layout.resized, alternate != null, replayStyle == ReplayStyle.BOTH, layout.split != null, layout.fixedBottom);
  }

  synchronized Track perspective(int id, ReplayClip clip) {
    if (!currentScene(id)) return null;
    if (alternate != null) {
      dismissInspection();
      if (paintedTargets != null) paintedTargets.repeat();
      if (unpainted && displayed != null && displayed.targets != null) displayed.targets.repeat();
      discardSplit();
      spare = null;
      boolean clearImage = track == alternate || displayed != null && displayed.partnerIcons;
      if (track == alternate) {
        if (effects != null) effects.stop();
        track = primary;
        effects = track.sounds(time);
        availableFrom = track.clip.availableFrom;
        duration = track.clip.availableUntil();
      }
      if (clearImage) {
        displayed = null;
        paintedTargets = null;
        unpainted = false;
        clearLayout();
      }
    }
    alternate = clip == null ? null : new Track(clip, replayStyle);
    refreshViews();
    return alternate;
  }

  private void discardSplit() {
    parkedSplit = null;
    pending = companionSpare = null;
    companionTargets = null;
    if (displayed != null) displayed.companion = null;
    if (layout != null && layout.split != null) clearLayout();
    availableFrom = track == null ? 0 : track.clip.availableFrom;
    if (track != null) duration = track.clip.availableUntil();
    if (effects != null) effects.range(availableFrom, duration);
  }

  private void clearLayout() {
    cancelVolume();
    layout = null;
    dismissInspection();
    if (action != Action.NOTICE) action = null;
  }

  synchronized Track open(int id, ReplayClip clip) {
    if (closed) return null;
    end();
    sceneId = id;
    primary = track = new Track(clip, replayStyle);
    showingPov = track.pov != null && replayStyle != ReplayStyle.REPLAY_3D_ONLY;
    duration = clip.availableUntil();
    time = presentedTime = availableFrom = clip.availableFrom;
    effects = track.sounds(time);
    playing = true;
    opening = true;
    openingStart = Long.MIN_VALUE;
    open = true;
    return track;
  }

  private boolean currentScene(int id) { return open && sceneId == id; }

  private boolean current(Track view) { return open && view != null && (view == primary || view == alternate); }

  synchronized void setProfile(Track view, BufferedImage skill, BufferedImage boss) {
    if (!current(view)) return;
    view.profile.skillIcon = skill;
    view.profile.bossIcon = boss;
  }

  synchronized void loadMenuFont(net.runelite.api.Client client) {
    if (menuFont != null || closed) return;
    try {
      menuFont = ReplayMenuFont.load(client);
    } catch (RuntimeException unavailable) {
      org.slf4j.LoggerFactory.getLogger(ReplayWindow.class).debug("Replay menu font unavailable", unavailable);
    }
  }

  synchronized void configureItems(Track view, SpriteManager sprites, Runnable load) {
    if (current(view)) {
      view.items.configure(sprites, load);
      if (view.pov != null) load.run();
    }
  }

  synchronized boolean loadItems(Track view, SpriteManager sprites, ItemManager items, Client client) {
    if (!current(view)) return true;
    int count = client.getItemCount();
    return (view.pov == null || view.pov.load(sprites,items,count,client)) && view.items.loadBatch(sprites, items, count);
  }

  synchronized void setCoinIcon(Track view, BufferedImage coins) {
    if (current(view)) view.profile.coinIcon = coins;
  }

  void frame(byte[] bytes, ReplayRaster source) {
    if (bytes.length != 12) return;
    ByteBuffer frame = ByteBuffer.wrap(bytes);
    int id = frame.getInt();
    int flags = frame.get() & 255;
    frame.get();
    int frameTime = frame.getShort() & 65535;
    int hp = frame.getShort(), maxHp = frame.getShort();
    boolean split = source.pass != ReplayRaster.Pass.SINGLE;
    boolean first = source.pass == ReplayRaster.Pass.COMPANION;
    long command;
    Frame next;
    int width, height;
    boolean gameFrame;
    PovLayout resized;
    PovHud loadedHud;
    Track nextTrack;
    synchronized (this) {
      if (!currentScene(id)) return;
      command = source.pendingClockCommands.get() == 0 ? audioCommand : -1;
      nextTrack = source.alternate ? alternate : primary;
      if (nextTrack == null || split && !canSplit()) return;
      PovHud pov = nextTrack.pov;
      if (first) {
        var parked = parkedSplit == null ? null : parkedSplit.get();
        parkedSplit = null;
        next = parked == null ? companionSpare : parked.front;
        companionSpare = parked == null ? null : parked.back;
        if (parked != null) companionTargets = parked.targets;
        pending = null;
      } else {
        next = spare;
        spare = null;
      }
      gameFrame=(flags&4)!=0 && pov!=null && pov.fixedAt(frameTime);
      resized=(flags&4)!=0 && pov!=null?pov.resizeAt(frameTime):null;
      boolean real = gameFrame || resized != null;
      Rectangle target;
      if (split) {
        Rectangle size = ReplaySplit.bounds(canvas, replayArea);
        target = new ReplaySplit(size.width, size.height).pane(nextTrack.clip.pkVictim != null,
            nativeWidth(real, resized), nativeHeight(real, resized));
      } else target = source.resolution != null && !canvas.isEmpty()
          ? requestedBounds(real, resized) : bounds;
      width = target.width - (real ? 0 : 4);
      height = target.height - (real ? 0 : 4);
      if (action == Action.RESIZE && source.resolution == null) height = 0;
      loadedHud = real && pov.loaded() ? pov : null;
    }
    if (next == null) next = new Frame();
    next.prepare(source, width, height,gameFrame,resized,loadedHud,frameTime);
    synchronized (this) {
      if (!currentScene(id) || !current(nextTrack) || split && !canSplit()) return;
      next.view = nextTrack;
      next.time = frameTime;
      next.hp = hp;
      next.maxHp = maxHp;
      ReplayTargets recycled = next.swapTargets(source.targets);
      source.targets = recycled == null || recycled.pixels.length < source.rgb.length
          ? new ReplayTargets(source.rgb.length) : recycled;
      if (first) {
        pending = next;
        return;
      }
      if (split && (pending == null || pending.view == nextTrack
          || !current(pending.view) || pending.time != frameTime)) {
        pending = null;
        return;
      }
      next.companion = split ? pending : null;
      pending = null;
      boolean wasSplit = displayed != null && displayed.companion != null;
      boolean changed = nextTrack != track;
      if (changed) {
        if (effects != null) effects.stop();
        track = nextTrack;
        effects = track.sounds(frameTime);
      }
      availableFrom = split ? max(primary.clip.availableFrom, alternate.clip.availableFrom) : track.clip.availableFrom;
      duration = split ? min(primary.clip.availableUntil(), alternate.clip.availableUntil()) : track.clip.availableUntil();
      if (split != wasSplit || changed) {
        if (effects != null) effects.range(availableFrom, duration);
        if (paintedTargets != null) paintedTargets.repeat();
        if (companionTargets != null) companionTargets.repeat();
        clearLayout();
      }
      unpainted = true;
      spare = displayed;
      if (wasSplit) {
        if (split) companionSpare = spare.companion;
        else {
          parkedSplit = new SoftReference<>(new SplitBuffers(spare.companion, companionSpare, companionTargets));
          companionSpare = null;
          companionTargets = null;
        }
        spare.companion = null;
      }
      if (!split && next.pixels.length > ReplayScale.MAX_PIXELS / 2) parkedSplit = null;
      displayed = next;
      renderedTime=frameTime;
      renderedCommand = command;
      showingPov=track.pov!=null && (flags & 2)==0;
      if (lockedRealView() && action == Action.CAMERA) action = Action.BLOCK;
      if (action != Action.SEEK) {
        time = frameTime;
        playing = (flags & 1) != 0;
      }
    }
  }

  private boolean canSplit() {
    return alternate != null && alternate.pov != null && primary.pov != null
        && replayStyle != ReplayStyle.REPLAY_3D_ONLY;
  }

  private static final class SplitBuffers {
    final Frame front, back;
    final ReplayTargets targets;

    SplitBuffers(Frame front, Frame back, ReplayTargets targets) {
      this.front = front;
      this.back = back;
      this.targets = targets;
    }
  }

  private static final class Frame {
    private Track view;
    private int time, hp, maxHp;
    private Frame companion;
    private ReplayTargets targets;
    private BufferedImage raw;
    private int[] pixels;
    private BufferedImage chrome;
    private boolean fixed, separateWorld, composed, partnerIcons;
    private int fixedBottom;
    private PovLayout resized;
    private int hudVersion;

    ReplayTargets swapTargets(ReplayTargets replacement) {
      ReplayTargets previous = targets;
      targets = replacement;
      return previous;
    }

    void prepare(ReplayRaster source, int width, int height,boolean gameFrame,PovLayout layout,
        PovHud hud, int time) {
      int rw=source.width, rh=source.height;
      partnerIcons = source.partnerIcons;
      int capacity=Math.min(source.rgb.length, ReplayScale.capacity(rw*rh));
      fixed=gameFrame;
      fixedBottom=source.targets.fixedBottom;
      resized=layout;
      composed = source.resolution != null && width > 0 && height > 0
          && (hud != null || (!fixed && resized == null));
      if (composed) {
        int limit = source.pass == ReplayRaster.Pass.SINGLE ? ReplayScale.MAX_PIXELS : ReplayScale.MAX_PIXELS / 2;
        double fit = Math.min(Math.min(1, 16384.0 / Math.max(width,height)),
            Math.sqrt(limit / ((double)width*height)));
        rw=Math.max(1,(int)(width*fit));
        rh=Math.max(1,(int)(height*fit));
        capacity=Math.min(limit, ReplayScale.capacity(rw*rh));
      }
      if(pixels==null || pixels.length<capacity || composed && source.pass != ReplayRaster.Pass.SINGLE
          && pixels.length > ReplayScale.MAX_PIXELS / 2){
        pixels=new int[capacity];raw=null;
      }
      if(raw==null || raw.getWidth()!=rw || raw.getHeight()!=rh){
        raw=ReplayScale.packedImage(pixels,rw,rh,false);
      }
      source.targets.composedWidth = composed ? rw : 0;
      source.targets.composedHeight = composed ? rh : 0;
      if (composed) {
        chrome=null;
        source.output.compose(source,raw,pixels,hud,layout,time);
        return;
      }
      System.arraycopy(source.rgb, 0, pixels, 0, rw*rh);
      source.hits.paint(source, pixels, rw, rw, rh);
      separateWorld = gameFrame && source.fixedWorld && rw > ReplayResolution.FIXED_W;
      hudVersion=-1;
      if(fixed){
        int type=separateWorld?BufferedImage.TYPE_INT_ARGB_PRE:BufferedImage.TYPE_INT_RGB;
        if(chrome==null || chrome.getType()!=type)
          chrome=new BufferedImage(PovProjection.FIXED_WIDTH,PovProjection.FIXED_HEIGHT,type);
      } else chrome=null;
    }

    void draw(Graphics2D g, int width, int height) {
      scale(g, 2, 2, width, height);
    }

    void drawGameFrame(Graphics2D g, int width, int height, PovHud hud, ReplayTargets targets, int t) {
      if (composed) {
        scale(g, 0, 0, width, height);
        return;
      }
      if (resized != null) {
        if (hudVersion < 0 && raw.getWidth() == resized.width() && raw.getHeight() == resized.height() && hud.loaded()) {
          Graphics2D layer = raw.createGraphics();
          try { hud.paintResizable(layer, raw.getWidth(), raw.getHeight(), t, targets, resized); }
          finally { layer.dispose(); }
          hudVersion = hud.assetVersion();
        }
        drawPixelArt(g, raw, width, height);
        if (hudVersion < 0) hud.paintResizable(g, width, height, t, targets, resized);
      } else {
        if (hudVersion != hud.assetVersion()) {
          hud.composeFixed(chrome, separateWorld ? null : raw, targets, t);
          hudVersion = hud.assetVersion();
        }
        if (separateWorld) scale(g, 0, 0, ReplayScale.fixedWidth(width), ReplayScale.fixedHeight(height, fixedBottom));
        drawPixelArt(g, chrome, width, height);
      }
    }

    private static void drawPixelArt(Graphics2D g, BufferedImage image, int width, int height) {
      boolean integer = width % image.getWidth() == 0 && height % image.getHeight() == 0;
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, integer
          ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.drawImage(image, 0, 0, width, height, null);
    }

    private void scale(Graphics2D g, int x, int y, int width, int height) {
      if (width==raw.getWidth() && height==raw.getHeight()) {
        g.drawImage(raw,x,y,null);
        return;
      }
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, composed ?
          RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR:RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.drawImage(raw, x, y, width, height, null);
    }
  }

  private void command(char op, int a, int b) {
    if (effects != null && (op == 't' || op == 'p' || op == 'd')) {
      audioCommand++;
      effects.control(op, a, playing, time);
    }
    if (open) controls.send(sceneId, op, a, b);
  }

  synchronized void end() {
    cancelVolume();
    if (effects != null) effects.stop();
    effects = null;
    renderWidth = 0;
    paintedTargets = companionTargets = null;
    unpainted = false;
    dismissInspection();
    paintedInspection.setBounds(0, 0, 0, 0);
    open = false;
    opening = false;
    openingImage = crtNoise = null;
    hideGuide();
    displayed = spare = pending = companionSpare = null;
    parkedSplit = null;
    titleArea.setBounds(0,0,0,0);
    layout=null;
    if (action != Action.NOTICE) action = null;
    bounds.setBounds(0, 0, 0, 0);
    primary = alternate = track = null;
    showingPov=false;
  }

  synchronized void close() {
    closed = true;
    onViewed = null;
    if (camera != null) camera.enabled(false);
    end();
  }

  private static int nativeWidth(boolean gameFrame, PovLayout resized) {
    return resized != null ? resized.width() : gameFrame ? PovProjection.FIXED_WIDTH : WIDTH;
  }

  private static int nativeHeight(boolean gameFrame, PovLayout resized) {
    return resized != null ? resized.height() : gameFrame ? PovProjection.FIXED_HEIGHT : HEIGHT;
  }

  private static final class Layout {
    final int width, height, headerWidth, fixedBottom;
    final boolean gameFrame;
    final PovLayout resized;
    final ReplaySplit split;
    private Pane left, right;
    final ReplayViewSwitch views;
    final ReplayBar bar;
    final Rectangle close, help, grip, controls, prompt;
    private static final Action[] BUTTONS = {Action.HELP, Action.CLOSE, Action.RESIZE, Action.PLAY, Action.SEEK,
        Action.MUTE, Action.VOLUME, Action.BLOCK,
        Action.REAL_VIEW, Action.PK_CAM, Action.DEATH_CAM, Action.REPLAY_3D, Action.SPLIT_SCREEN};
    private final Rectangle[] buttonBounds;

    Layout(int width, int height, boolean hideHelp, boolean gameFrame, PovLayout resized,
        boolean paired, boolean show3D, boolean sideBySide, int fixedBottom) {
      this.fixedBottom = fixedBottom;
      this.gameFrame=gameFrame;
      this.resized=resized;
      split = sideBySide ? new ReplaySplit(width, height) : null;
      this.width = width;
      this.height = height;
      int margin = height >= 60 && width >= 80 ? 8 : 2;
      if(gameFrame)margin=min(margin,8*width/nativeWidth());
      int edge = width<200 ? 24 : width<280 ? 28 : 34;
      int corner = max(0,min(edge,width-4));
      int keyHeight = max(0,min(min(edge,30),sideBySide ? height/3-2 : height/2));
      int helpWidth = hideHelp ? 0 : min(corner,max(0,width-4-corner));
      close = new Rectangle(width-2-corner,2,corner,keyHeight);
      help = new Rectangle(close.x-helpWidth,2,helpWidth,keyHeight);
      headerWidth=max(0,help.x-2);
      int barHeight = min(width < 480 ? 30 : 36, max(0, height - 2 * margin));
      if(gameFrame)barHeight=min(barHeight,max(12,height/8-margin));
      barHeight = min(barHeight, max(0, height - margin - keyHeight - 4));
      controls = sideBySide ? split.controls
          : new Rectangle(margin, height-margin-barHeight, max(0,width-2*margin), barHeight);
      prompt=gameFrame && !sideBySide && fixedBottom == ReplayResolution.FIXED_H
          ? coveredPrompt(width,height,resized,controls) : null;
      views=new ReplayViewSwitch(2,2,headerWidth,max(0,min(keyHeight,controls.y-4)), paired, show3D);
      int gripSize = min(GRIP_SIZE, min(width, max(0, height - keyHeight - 2)));
      grip = new Rectangle(width - gripSize, height - gripSize, gripSize, gripSize);
      bar = new ReplayBar(controls, grip);
      buttonBounds = new Rectangle[]{help, close, grip, bar.play, bar.timeline, bar.speaker, bar.slider, bar.label,
          views.real, views.pk, views.death, views.threeD, views.split};
    }

    private static Rectangle coveredPrompt(int width,int height,PovLayout layout,Rectangle bar) {
      if (layout != null && !layout.shows(PovLayout.CHAT)) return null;
      Rectangle chat=layout==null?new Rectangle(0,338,519,142):layout.bounds(PovLayout.CHAT);
      if(chat.width<48 || chat.height<42)return null;
      double sx=width/(double)ReplayWindow.nativeWidth(true, layout);
      double sy=height/(double)ReplayWindow.nativeHeight(true, layout);
      int left=max(0,(int)round((chat.x+8)*sx));
      int right=min(width,(int)round((chat.x+chat.width-9)*sx));
      int top=(int)round((chat.y+chat.height-PovFixed.NAME_ROW)*sy);
      int bottom=(int)round((chat.y+chat.height-4)*sy);
      if(bottom<=bar.y || bottom>height || top<0 || left>=right || bottom<=top)return null;
      return new Rectangle(left,top,right-left,bottom-top);
    }

    int nativeWidth() { return ReplayWindow.nativeWidth(gameFrame, resized); }
    int nativeHeight() { return ReplayWindow.nativeHeight(gameFrame, resized); }
    double aspect() { return split != null ? width / (double) height
        : nativeWidth() / (double) nativeHeight(); }
    int nativeX(int x) { return toNative(x, width, nativeWidth()); }
    int nativeY(int y) { return toNative(y, height, nativeHeight()); }

    private boolean worldAt(int x, int y) {
      if (!gameFrame) return true;
      int u = nativeX(x), v = nativeY(y);
      return resized != null ? !resized.covers(u, v) : u >= 4 && u < 516 && v >= 4 && v < fixedBottom;
    }

    void rememberPane(Rectangle box, boolean real, PovLayout layout, ReplayTargets targets, Track view) {
      Pane pane = new Pane(box, real, layout, targets, view);
      if (view.clip.pkVictim != null) left = pane;
      else right = pane;
    }

    ReplayMenu inspect(ReplayTargets targets, int x, int y, Track view, ReplayMenuFont font, int time, boolean pov) {
      Pane pane = split == null ? new Pane(new Rectangle(width, height), gameFrame, resized, targets, view)
          : x < width / 2 ? left : right;
      return pane == null ? null : pane.inspect(x, y, font, time, pov);
    }

    private static final class Pane {
      final Rectangle box;
      final boolean real;
      final PovLayout resized;
      final ReplayTargets targets;
      final Track view;

      Pane(Rectangle box, boolean real, PovLayout resized, ReplayTargets targets, Track view) {
        this.box = box;
        this.real = real;
        this.resized = resized;
        this.targets = targets;
        this.view = view;
      }

      private static int fromBlit(int pixel, int extent, int source) {
        return (int)(((2L * pixel + 1) * source - 1) / (2L * extent));
      }

      ReplayMenu inspect(int x, int y, ReplayMenuFont font, int time, boolean pov) {
        if (!box.contains(x,y)) return null;
        x -= box.x;
        y -= box.y;
        String name = view.profile.name;
        int combat = ReplayMenu.combat(view.clip.displayLevels(time)), w = box.width, h = box.height;
        if (!real) {
          if (pov && view.pov != null && view.pov.coversWorld(x - 2, y - 2, w - 4, h - 4, time)) return null;
          x -= 2; y -= 2; w -= 4; h -= 4;
          if (targets.composedWidth == 0 || x < 0 || y < 0 || x >= w || y >= h)
            return targets.menu(x, y, w, h, name, combat, font);
          return targets.menuAt(fromBlit(x, w, targets.composedWidth), fromBlit(y, h, targets.composedHeight),
              targets.composedWidth, targets.composedHeight, x, y, name, combat, font);
        }
        if (targets.composedWidth != 0) {
          x = fromBlit(x, w, targets.composedWidth);
          y = fromBlit(y, h, targets.composedHeight);
          w = targets.composedWidth;
          h = targets.composedHeight;
        }
        int u = toNative(x, w, ReplayWindow.nativeWidth(true, resized));
        int v = toNative(y, h, ReplayWindow.nativeHeight(true, resized));
        if (view.pov.coversWorld(u, v, time)) return null;
        if (resized != null) return resized.covers(u, v) ? null
            : targets.menuAt(x, y, w, h, u, v, name, combat, font);
        if (u < 4 || u >= 516 || v < 4 || v >= targets.fixedBottom) return null;
        if (targets.composedWidth == 0 && targets.fixedWorld && targets.width <= ReplayResolution.FIXED_W)
          return targets.menu(u, v, targets.width, targets.height, name, combat, font);
        return targets.fixedWorld ? targets.menuAt(x, y, ReplayScale.fixedWidth(w),
            ReplayScale.fixedHeight(h, targets.fixedBottom),
            u, v, name, combat, font) : targets.menu(u, v, WIDTH, HEIGHT, name, combat, font);
      }
    }

    Action controlAt(int x, int y, boolean left, boolean switchable) {
      for (int i = 0; i < BUTTONS.length; i++) {
        Action action = BUTTONS[i];
        if (!switchable && action.view()) continue;
        if ((left || action != Action.RESIZE) && buttonBounds[i].contains(x, y))
          return left ? action : Action.BLOCK;
      }
      return null;
    }

  }
}
