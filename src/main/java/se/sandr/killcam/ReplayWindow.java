package se.sandr.killcam;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.List;
import java.util.function.*;
import net.runelite.api.Client;
import net.runelite.client.game.*;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.MouseListener;
import net.runelite.client.input.MouseWheelListener;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import se.sandr.killcam.KillCamConfig.ReplayStyle;
import static java.lang.Math.*;
import static java.awt.RenderingHints.*;
import static java.awt.event.MouseEvent.*;
import static se.sandr.killcam.KillCamConfig.ReplayStyle.*;
import static se.sandr.killcam.PovPaint.*;
import static se.sandr.killcam.ReplayProfileCard.*;
import static se.sandr.killcam.ReplayWindow.Action.*;

final class ReplayWindow extends Overlay implements KeyListener, MouseListener, MouseWheelListener {
  static final int WIDTH = 708, HEIGHT = 408;
  private static final int TOP = 28, BAR = 30, PAD = 7;
  private static final Font TITLE = BOLD.deriveFont(24f);

  interface Controls { void send(int scene, char operation, int a, int b); }

  enum Action {
    REAL(ReplayPlayback.REAL_VIEW), FREE(ReplayPlayback.REPLAY_3D), PK(ReplayPlayback.PK_CAM),
    DEATH(ReplayPlayback.DEATH_CAM), SPLIT(ReplayPlayback.SPLIT_SCREEN),
    INFO, HELP, CLOSE, PLAY, SEEK, MUTE, VOLUME, RESIZE, CAMERA, NOTICE, MOVE, RESET, TAB, INSPECT, BLOCK;

    final int view;
    Action() { this(0); }
    Action(int view) { this.view = view; }
  }

  private static final class Frame {
    BufferedImage image, minimap;
    ReplayTargets targets;
    int time, flags, hp, maximum;
    long clock;
    boolean fresh;

    void copy(ReplayRaster source, ByteBuffer header, long version) {
      int w = source.width, h = source.height;
      if (image == null || image.getWidth() != w || image.getHeight() != h)
        image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
      int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
      System.arraycopy(source.rgb, 0, pixels, 0, w * h);
      ReplayTargets spare = targets;
      if (spare == null || spare.pixels.length < source.rgb.length) spare = new ReplayTargets(source.rgb.length);
      targets = source.targets;
      source.targets = spare;
      flags = header.get(4);
      time = header.getShort(6) & 65535;
      minimap = source.minimap;
      hp = header.getShort(8);
      maximum = header.getShort(10);
      clock = version;
      fresh = true;
    }
  }

  static final class Track {
    final ReplayClip clip;
    final ReplayProfileCard card;
    final PovHud hud;
    final boolean pk;
    final Rectangle panel = new Rectangle(), world = new Rectangle();
    Frame front = new Frame(), back = new Frame();
    boolean viewed;

    Track(ReplayClip clip, ReplayStyle style) {
      this.clip = clip;
      pk = clip.pkVictim != null;
      card = new ReplayProfileCard(clip);
      hud = clip.hasRealView() ? new PovHud(card) : null;
      card.open = hud == null || style == REPLAY_3D_ONLY;
    }

    void flip() {
      Frame previous = front;
      front = back;
      back = previous;
      world.setSize(0, 0);
    }

    boolean recorded() { return hud != null && (front.flags & 4) != 0; }

    List<String> inspect(Point mouse) {
      if (card.contains(mouse)) {
        String item = card.inspect(mouse, front.time);
        return item == null ? List.of() : List.of(item);
      }
      if (recorded()) {
        var lines = hud.inspect(mouse.x - panel.x, mouse.y - panel.y, front.time);
        if (lines != null) return lines;
      }
      if (!world.contains(mouse)) return List.of();
      return front.targets.inspect(mouse, world, front.image.getWidth(), front.image.getHeight(), clip, front.time);
    }
  }

  private final Supplier<Dimension> size;
  private final Consumer<Point> saveLocation;
  private final IntConsumer saveArea;
  private final Controls commands;
  private Consumer<UUID> viewed;
  private IntConsumer saveVolume;
  private volatile int renderWidth, volume = 100;
  private volatile ReplayStyle style = BOTH;
  private volatile ReplayEffects.Timeline effects;
  private ReplayCamera camera;
  private Track primary, alternate, focus, second, queued, pending;
  private int scene, start, end, time, audible = 100;
  private boolean closed, playing, fixed;
  private long clock, opened;
  private double area;
  private Point location;

  ReplayWindow(Supplier<Dimension> size, Point location, Consumer<Point> move, IntConsumer resize, Controls commands) {
    this.size = size;
    this.location = location;
    this.saveLocation = move;
    this.saveArea = resize;
    this.commands = commands;
    setLayer(OverlayLayer.ALWAYS_ON_TOP);
    setPosition(OverlayPosition.DYNAMIC);
    setMovable(false);
    setPriority(Overlay.PRIORITY_HIGHEST);
  }

  int replayWidth() { return renderWidth; }
  int replayVolume() { return volume; }
  ReplayStyle replayStyle() { return style; }
  ReplayEffects.Timeline effects() { return effects; }
  synchronized void setFixed(boolean value) { fixed = value; }
  synchronized void onViewed(Consumer<UUID> listener) { viewed = listener; }
  synchronized void onVolume(IntConsumer save) { saveVolume = save; }
  synchronized void setReplayArea(int percent) { area = max(0, min(100, percent)); }

  synchronized void camera(ReplayCamera value, boolean enabled) {
    camera = value;
    camera.enabled = enabled;
    if (!enabled) camera.cancel();
  }

  synchronized void restoreCameraLocation(Point p) { if (camera != null) camera.restore(p); }

  synchronized void setReplayVolume(boolean enabled, int level) {
    if (drag == VOLUME || drag == MUTE) drag = BLOCK;
    audible = max(1, min(100, level));
    volume = enabled ? audible : 0;
  }

  synchronized void setReplayStyle(ReplayStyle value) {
    if (style == value) return;
    style = value;
    if (value == REPLAY_3D_ONLY) {
      pending = queued = null;
      if (second != null) select(focus, null, time);
    }
    cancel();
    dismiss();
    buttons.clear();
  }

  private boolean current(Track view) { return view != null && (view == primary || view == alternate); }

  synchronized void setProfile(Track view, BufferedImage skill, BufferedImage boss) {
    if (!current(view)) return;
    view.card.icons[0] = skill;
    view.card.icons[1] = boss;
  }

  synchronized void setCoinIcon(Track view, BufferedImage coins) {
    if (current(view)) view.card.icons[2] = coins;
  }

  synchronized boolean loadItems(Track view, SpriteManager sprites, ItemManager items, Client client) {
    if (!current(view)) return true;
    int count = client.getItemCount();
    boolean ready = view.card.load(sprites, items, count);
    return (view.hud == null || view.hud.options.load(client, count)) && ready;
  }

  synchronized Track open(int id, ReplayClip clip) {
    if (closed) return null;
    end();
    scene = id;
    primary = new Track(clip, style);
    playing = true;
    time = clip.availableFrom;
    select(primary, null, time);
    return primary;
  }

  synchronized Track perspective(int id, ReplayClip clip) {
    if (primary == null || scene != id) return null;
    if (alternate != null) {
      if (focus == alternate || second != null) select(primary, null, time);
      queued = pending = null;
      primary.world.setSize(0, 0);
      primary.front.image = null;
      dismiss();
      cancel();
      buttons.clear();
    }
    alternate = clip == null ? null : new Track(clip, style);
    return alternate;
  }

  private void select(Track main, Track side, int at) {
    if (focus != main) {
      if (effects != null) effects.stop();
      focus = main;
      var pov = main.clip.pov;
      effects = pov == null || pov.total(PovTrack.SOUND) == 0 ? null : new ReplayEffects.Timeline(main.clip, at);
    }
    second = side;
    start = focus.clip.availableFrom;
    end = focus.clip.availableUntil();
    if (side != null) {
      start = max(start, side.clip.availableFrom);
      end = min(end, side.clip.availableUntil());
    }
    if (effects != null) effects.range(start, end);
  }

  synchronized void end() {
    if (effects != null) effects.stop();
    effects = null;
    primary = alternate = focus = second = pending = queued = null;
    renderWidth = 0;
    opened = 0;
    box.setSize(0, 0);
    body.setSize(0, 0);
    buttons.clear();
    dismiss();
    if (drag != NOTICE) cancel();
  }

  synchronized void close() {
    focusLost();
    end();
    closed = true;
    camera = null;
    viewed = null;
    saveVolume = null;
  }

  // A pair reaches the screen only after both passes agree on time and command generation.
  synchronized void frame(byte[] bytes, ReplayRaster source) {
    if (primary == null || bytes.length != 12) return;
    var header = source.header.array() == bytes ? source.header : ByteBuffer.wrap(bytes);
    if (header.getInt(0) != scene) return;
    var track = source.alternate ? alternate : primary;
    if (track == null) return;
    long version = source.pendingClockCommands.get() == 0 ? clock : -1;
    var pass = source.pass;
    if (pass != ReplayRaster.Pass.SINGLE && (alternate == null || style == REPLAY_3D_ONLY)) return;
    if (pass == ReplayRaster.Pass.FOCUS && (pending == null || pending == track
        || pending.back.time != (header.getShort(6) & 65535) || pending.back.clock != version)) {
      pending = null;
      return;
    }
    track.back.copy(source, header, version);
    if (pass == ReplayRaster.Pass.COMPANION) {
      pending = track;
      queued = null;
    } else {
      queued = track;
      if (pass == ReplayRaster.Pass.SINGLE) pending = null;
    }
  }

  private void command(char op, int a, int b) {
    if (op == 't' || op == 'p') {
      clock++;
      if (effects != null) effects.control(op, a, playing, time);
    }
    commands.send(scene, op, a, b);
  }

  private final Rectangle box = new Rectangle(), body = new Rectangle(), popup = new Rectangle();
  private final EnumMap<Action, Rectangle> buttons = new EnumMap<>(Action.class);
  private Point mouse, menuOrigin;
  private List<String> menu = List.of();
  private int first;
  private static final List<String> GUIDE = List.of(PovLabels.load("controls", 14));

  private double aspect() {
    if (second != null) return 2 * 765.0 / 503;
    if (focus.recorded()) {
      int[] camera = focus.clip.pov.at(PovTrack.CAM, focus.front.time);
      if (camera.length >= 12 && camera[10] > 0 && camera[11] > 0) return camera[10] / (double) camera[11];
    }
    return WIDTH / (double) HEIGHT;
  }

  private void position(Dimension canvas) {
    double ratio = aspect();
    int trim = TOP + BAR, limit = min(canvas.width, (int) ((canvas.height - trim) * ratio));
    double half = trim * ratio / 2;
    double desired = area == 0 ? second != null ? 1540 : focus.recorded() ? 765 : fixed ? WIDTH / 2 : WIDTH
        : sqrt(half * half + area * .01 * canvas.width * canvas.height * ratio) - half;
    int w = max(1, min(limit, max(168, (int) round(desired))));
    int h = min(canvas.height, trim + (int) round(w / ratio));
    Point at = location != null ? location : new Point(canvas.width - w - 6, 6);
    box.setSize(w, h);
    box.setLocation(ReplayCamera.clamp(at, canvas, w, h));
    body.setBounds(box.x, box.y + TOP, w, h - trim);
    renderWidth = second != null ? w / 2 : w;
  }

  @Override public synchronized Dimension render(Graphics2D graphics) {
    if (primary == null && (camera == null || !camera.visible())) return null;
    Dimension canvas = size.get();
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.translate(-getBounds().x, -getBounds().y);
      g.clipRect(0, 0, canvas.width, canvas.height);
      g.setRenderingHint(KEY_INTERPOLATION, VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
      if (primary != null && canvas.width > 0 && canvas.height > TOP + BAR) {
        if (queued != null && (body.isEmpty() || g.hitClip(body.x, body.y, body.width, body.height))) {
          if (focus != queued || second != pending) {
            select(queued, pending, queued.back.time);
            dismiss();
            cancel();
          }
          focus.flip();
          if (second != null) second.flip();
          queued = pending = null;
          if (drag != SEEK) {
            time = focus.front.time;
            playing = (focus.front.flags & 1) != 0;
          }
        }
        position(canvas);
        if (g.hitClip(box.x, box.y, box.width, box.height)) {
          long now = KillCamRuntime.now();
          if (opened == 0 && focus.front.image != null) opened = now;
          fill(g, Color.BLACK, box.x, box.y, box.width, box.height);
          int left = body.x, right = left + body.width / 2;
          int width = second == null ? body.width : body.width / 2;
          paint(g, focus, second == null || focus.pk ? left : right, width, now);
          if (second != null) paint(g, second, second.pk ? left : right, width, now);
          focus.card.paint(g, focus.panel, mouse, focus.front.time, second == null ? 0 : 18);
          if (opened != 0 && now - opened < 240)
            fill(g, new Color(0, 0, 0, (int) max(0, min(190, 190 - (now - opened) * 190 / 240))),
                body.x, body.y, body.width, body.height);
          bars(g);
        }
        drawMenu(g, canvas);
        getBounds().setLocation(box.getLocation());
      }
      if (camera != null) camera.draw(g, canvas, box, mouse);
      return primary == null ? null : box.getSize();
    } finally { g.dispose(); }
  }

  private void paint(Graphics2D g, Track view, int x, int w, long now) {
    Rectangle pane = view.panel;
    pane.setBounds(x, body.y, w, body.height);
    Frame frame = view.front;
    if (frame.image == null || pane.isEmpty() || !g.hitClip(x, pane.y, w, pane.height)) return;
    var world = view.world;
    world.setBounds(view.recorded() ? view.hud.viewport(w, pane.height, frame.time) : new Rectangle(w, pane.height));
    world.translate(x, pane.y);
    boolean visible = !world.isEmpty() && g.hitClip(world.x, world.y, world.width, world.height);
    g.setRenderingHint(KEY_INTERPOLATION, VALUE_INTERPOLATION_BILINEAR);
    g.drawImage(frame.image, world.x, world.y, world.width, world.height, null);
    var layer = frame.targets;
    if (visible && !layer.labels.isEmpty()) {
      var overlay = (Graphics2D) g.create(world.x, world.y, world.width, world.height);
      try {
        float ratio = (float) world.width / layer.width, scale = max(.75f, min(4, ratio));
        if (abs(scale - round(scale)) <= round(scale) * .125f) scale = round(scale);
        overlay.scale(scale, scale);
        overlay.setRenderingHint(KEY_INTERPOLATION, VALUE_INTERPOLATION_BICUBIC);
        for (var label : layer.labels) label.paint(overlay, ratio / scale);
      } finally { overlay.dispose(); }
    }
    g.setRenderingHint(KEY_INTERPOLATION, VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    if (view.recorded()) {
      var hud = (Graphics2D) g.create(x, pane.y, w, pane.height);
      try { view.hud.paint(hud, w, pane.height, frame.time, frame.minimap); }
      finally { hud.dispose(); }
    }
    if (second != null) {
      String health = frame.maximum > 0 ? "   " + frame.hp + "/" + frame.maximum : "";
      g.setFont(COMPACT);
      String label = (view.pk ? "PK  " : "Death  ") + view.clip.name + health;
      if (width(g, label) + 10 > w) label = view.pk ? "PK" : "Death";
      fill(g, SHADOW, x, pane.y, width(g, label) + 10, 18);
      text(g, label, x + 5, pane.y + 14, LIGHT);
    }
    if (!visible) return;
    if (frame.fresh && view == focus && effects != null && drag != SEEK && frame.clock == clock)
      effects.present(frame.time, playing, now);
    frame.fresh = false;
    if (!view.viewed && menu != GUIDE && viewed != null && view.clip.playedId != null) {
      view.viewed = true;
      viewed.accept(view.clip.playedId);
    }
  }

  private void button(Graphics2D g, Action action, String label, int x, int y, int w, int h, boolean active) {
    if (w < 1) return;
    var r = new Rectangle(x, y, w, h);
    buttons.put(action, r);
    boolean hot = drag == action || mouse != null && r.contains(mouse);
    int cx = x + w / 2, cy = y + h / 2;
    Color ink = hot ? Color.WHITE : active ? LIGHT : IVORY;
    if (action == INFO) {
      fill(g, SHADOW, x + 1, y + 1, w - 2, h - 2);
      g.setFont(TITLE);
      centerText(g, label, cx - 12, cy + 9, hot ? LIGHT : IVORY);
      int arrow = x + w - 13;
      keycap(g, arrow - 10, cy - 10, 20, 20, false, hot, false);
      for (int i = 0; i < 6; i++) {
        if (focus.card.open) fill(g, hot ? Color.YELLOW : GOLD, arrow - 5 + i, cy - 2 + i, 11 - 2*i, 1);
        else fill(g, hot ? Color.YELLOW : GOLD, arrow - 2 + i, cy - 5 + i, 1, 11 - 2*i);
      }
      g.setFont(COMPACT);
    } else if (action == RESIZE) {
      for (int d = 4; d <= 14; d += 4) line(g, hot ? LIGHT : LIP, x + w - d - 2, y + h - 3, x + w - 3, y + h - d - 2);
    } else if (action == SEEK || action == VOLUME) {
      int span = max(1, w - 2 * PAD), from = x + PAD;
      boolean seek = action == SEEK;
      int range = seek ? max(1, end) : 100;
      int low = from + (seek ? span * start / range : 0);
      int head = from + span * (seek ? time : volume) / range;
      inset(g, from - 2, cy - 5, span + 5, 11, Color.BLACK, SHADOW, LIP);
      fill(g, HOVER, low, cy - 3, from + span - low + 1, 7);
      fill(g, GOLD, low, cy - 3, head - low, 6);
      fill(g, LIGHT, low, cy - 3, head - low, 1);
      for (int i = -7; i <= 7; i++) {
        int d = 7 - abs(i);
        line(g, Color.BLACK, head - d, cy + i, head + d, cy + i);
        if (d > 0) line(g, GOLD, head - d + 1, cy + i, head + d - 1, cy + i);
        if (d > 2) line(g, hot ? Color.WHITE : LIGHT, head - d + 3, cy + i, head + d - 3, cy + i);
      }
    } else {
      keycap(g, x + 1, y + 1, w - 2, h - 2, active, hot, action == CLOSE);
      g.setColor(action == MUTE && effects == null ? Color.GRAY : ink);
      if (action == MUTE) {
        g.fillRect(cx-8, cy-3, 5, 6);
        g.fillPolygon(new int[]{cx-4, cx+1, cx+1}, new int[]{cy, cy-7, cy+7}, 3);
        if (volume == 0 || effects == null) g.drawLine(cx-6, cy-7, cx+7, cy+7);
        else {
          g.drawArc(cx, cy-4, 9, 8, -58, 116);
          g.drawArc(cx-3, cy-7, 16, 14, -54, 108);
        }
      } else if (action == PLAY) {
        if (playing) {
          g.fillRect(cx-5, cy-6, 4, 12);
          g.fillRect(cx+2, cy-6, 4, 12);
        } else g.fillPolygon(new int[]{cx-4, cx-4, cx+7}, new int[]{cy-7, cy+7, cy}, 3);
      } else if (action == CLOSE) {
        for (int i = -6; i <= 6; i++) {
          g.fillRect(cx + i - 1, cy + i, 3, 1);
          g.fillRect(cx - i - 1, cy + i, 3, 1);
        }
      } else if (width(g, label) <= w - 3) centerText(g, label, cx, cy + 5, ink);
    }
  }

  private void bars(Graphics2D g) {
    buttons.clear();
    g.setFont(COMPACT);
    noTextAA(g);
    int w = box.width, x = box.x, y = box.y, right = x + w;
    int size = max(1, min(30, w / 7));
    inset(g, x, y, w, TOP, STONE, LIP, SHADOW);
    boolean pair = focus.hud != null && alternate != null && style != REPLAY_3D_ONLY;
    boolean free = focus.hud != null && style == BOTH;
    boolean compact = w < (pair ? 414 : free ? 298 : 176);
    int title = compact ? 60 : 146;
    button(g, INFO, compact ? "HC" : "HC Kill Cam", x, y, title, TOP, false);
    x += title;
    int tab = min(88, (right - size - x) / (pair ? free ? 4 : 3 : 2));
    if (pair) {
      boolean single = second == null && locked();
      button(g, PK, tab < 54 ? "PK" : "PK Cam", x, y, tab, TOP, single && focus.pk);
      button(g, DEATH, tab < 42 ? "D" : tab < 72 ? "Death" : "Death Cam", x += tab, y, tab, TOP, single && !focus.pk);
      button(g, SPLIT, tab < 34 ? "S" : tab < 86 ? "Split" : "Split Screen", x += tab, y, tab, TOP, second != null);
      x += tab;
    } else if (free) {
      button(g, REAL, tab < 64 ? "Real" : "Real View", x, y, tab, TOP, locked());
      x += tab;
    }
    if (free) button(g, FREE, tab < 70 ? "3D" : "3D Replay", x, y, tab, TOP, !locked());
    button(g, CLOSE, "", right - size, y, size, TOP, false);

    y = body.y + body.height;
    inset(g, box.x, y, w, BAR, STONE, LIP, SHADOW);
    int grip = min(20, w / 9), slider = effects == null ? 0 : min(88, w / 5);
    int audio = right - grip - size - slider;
    button(g, PLAY, "", box.x, y, size, BAR, false);
    button(g, SEEK, "", box.x + size, y, audio - box.x - size, BAR, false);
    button(g, MUTE, "", audio, y, size, BAR, false);
    button(g, VOLUME, "", audio + size, y, slider, BAR, false);
    button(g, RESIZE, "", right - grip, y, grip, BAR, false);
  }

  private void dismiss() {
    menu = List.of();
    first = 0;
    popup.setSize(0, 0);
  }

  private void drawMenu(Graphics2D g, Dimension canvas) {
    if (menu.isEmpty()) return;
    g.setFont(COMPACT);
    int w = popup.width;
    if (w == 0) {
      w = 144;
      for (String line : menu) w = max(w, width(g, line) + 12);
    }
    int n = min(menu.size(), max(1, (canvas.height - 25) / 16));
    first = min(first, menu.size() - n);
    popup.setSize(w, n * 16 + 23);
    popup.setLocation(ReplayCamera.clamp(menuOrigin, canvas, w, popup.height));
    String title = menu == GUIDE ? "Replay controls" : "Choose Option";
    if (n < menu.size()) title += "   " + (first + 1) + "/" + menu.size();
    menuFrame(g, popup.x, popup.y, w, popup.height, title);
    for (int i = 0; i < n; i++) {
      int y = popup.y + i * 16 + 33;
      boolean hover = mouse != null && popup.contains(mouse) && mouse.y >= y - 13 && mouse.y < y + 3;
      text(g, menu.get(first + i), popup.x + 5, y, hover ? Color.YELLOW : Color.WHITE);
    }
  }

  private Action drag;
  private int held, clicks, blocked, previousVolume;
  private Point anchor, previousLocation, last;
  private Rectangle origin;
  private double previousArea;

  synchronized boolean pointerOverReplay() {
    return primary != null && mouse != null && (box.contains(mouse) || popup.contains(mouse));
  }

  private boolean locked() {
    return focus.hud != null && (style == REAL_VIEW_ONLY || second != null || (focus.front.flags & 2) == 0);
  }

  private Action hit(int button, boolean alt) {
    boolean left = button == BUTTON1, right = button == BUTTON3;
    if ((left || right) && camera != null && camera.contains(mouse)) return NOTICE;
    if (!pointerOverReplay()) return null;
    if (popup.contains(mouse)) return BLOCK;
    if (alt && (left || right)) return left ? MOVE : RESET;
    if (right && mouse.y < body.y) return HELP;
    for (var entry : buttons.entrySet()) if (entry.getValue().contains(mouse)) {
      var key = entry.getKey();
      return left && (effects != null || key != MUTE && key != VOLUME) ? key : BLOCK;
    }
    if (focus.card.contains(mouse) && !right) return left ? TAB : BLOCK;
    if (!body.contains(mouse)) return left ? MOVE : BLOCK;
    return right ? INSPECT : locked() ? BLOCK : CAMERA;
  }

  private void cancel() {
    if (drag == NOTICE && camera != null) camera.cancel();
    if (drag == VOLUME) volume = previousVolume;
    if (drag == MOVE || drag == RESIZE) {
      area = previousArea;
      location = previousLocation;
    }
    drag = null;
  }

  private void saveSound(int level) {
    volume = max(0, min(100, level));
    if (volume > 0) audible = volume;
    if (saveVolume != null) saveVolume.accept(volume);
  }

  private void slide() {
    if (drag != VOLUME && drag != SEEK) return;
    var slider = buttons.get(drag);
    if (slider == null) return;
    double fraction = max(0., min(1., (mouse.x - slider.x - PAD) / (double) max(1, slider.width - 2 * PAD)));
    if (drag == VOLUME) volume = (int) round(fraction * 100);
    else {
      int position = max(start, (int) round(fraction * end));
      if (playing || position != time) command('t', position, 0);
      playing = false;
      time = position;
    }
  }

  @Override public synchronized MouseEvent mousePressed(MouseEvent e) {
    mouse = e.getPoint();
    int button = e.getButton();
    if (button == NOBUTTON) return e;
    int mask = getMaskForButton(button);
    clicks &= ~mask;
    blocked &= ~mask;
    if (held != 0 && held != mask) {
      if (pointerOverReplay()) {
        blocked |= mask;
        e.consume();
      }
      return e;
    }
    cancel();
    drag = hit(button, e.isAltDown());
    if (drag != HELP) dismiss();
    held = drag == null ? 0 : mask;
    if (drag == null) return e;
    e.consume();
    anchor = mouse;
    last = new Point();
    previousLocation = location;
    previousArea = area;
    previousVolume = volume;
    origin = new Rectangle(box);
    if (drag == NOTICE) camera.press(mouse, e.isAltDown());
    if (drag == INSPECT) {
      Track view = second != null && second.panel.contains(mouse) ? second : focus;
      menu = view.inspect(mouse);
      menuOrigin = mouse;
    }
    slide();
    return e;
  }

  @Override public synchronized MouseEvent mouseDragged(MouseEvent e) {
    mouse = e.getPoint();
    if (held == 0) {
      if ((blocked & e.getModifiersEx()) != 0) e.consume();
      return e;
    }
    e.consume();
    int dx = mouse.x - anchor.x, dy = mouse.y - anchor.y;
    if (drag == NOTICE && held == BUTTON1_DOWN_MASK) camera.drag(mouse, size.get());
    else if (drag == RESIZE || drag == MOVE) {
      var canvas = size.get();
      if (drag == RESIZE) {
        double ratio = aspect();
        double width = max(168, origin.width + (abs(dx) >= abs(dy * ratio) ? dx : dy * ratio));
        area = min(100, 100 * width * (TOP + BAR + width / ratio) / max(1, canvas.width) / max(1, canvas.height));
        location = origin.getLocation();
      } else location = ReplayCamera.clamp(new Point(origin.x + dx, origin.y + dy), canvas, origin.width, origin.height);
    } else if (drag == CAMERA && !locked()) {
      int x = (int) round(dx * (double) WIDTH / max(1, origin.width));
      int y = (int) round(dy * (double) HEIGHT / max(1, origin.height - TOP - BAR));
      if (x != last.x || y != last.y) command(e.isShiftDown() ? 'm' : 'o', x - last.x, y - last.y);
      last.setLocation(x, y);
    } else slide();
    return e;
  }

  @Override public synchronized MouseEvent mouseReleased(MouseEvent e) {
    mouse = e.getPoint();
    int button = e.getButton();
    if (button == NOBUTTON) return e;
    int mask = getMaskForButton(button);
    if ((blocked & mask) == 0 && held != mask) return e;
    e.consume();
    clicks |= mask;
    blocked &= ~mask;
    if (held != mask) return e;
    held = 0;
    slide();
    Action action = drag;
    drag = null;
    if (action == NOTICE) camera.release(mouse, button == BUTTON3);
    else if (focus != null && action != null) {
      if (action == VOLUME) {
        if (volume != previousVolume) saveSound(volume);
      } else if (action == RESIZE || action == MOVE) {
        if (action == RESIZE && area != previousArea) saveArea.accept(max(1, (int) round(area)));
        if (location != previousLocation) saveLocation.accept(location);
      } else if (action == RESET) saveLocation.accept(location = null);
      else if (action == hit(button, e.isAltDown())) {
        if (action.view != 0) command('v', action.view, focus.front.time);
        else if (action == PLAY) command('p', 0, 0);
        else if (action == MUTE) saveSound(volume == 0 ? audible : 0);
        else if (action == TAB) focus.card.click(mouse);
        else if (action == INFO) focus.card.open = !focus.card.open;
        else if (action == HELP) {
          if (menu == GUIDE) dismiss();
          else {
            dismiss();
            menu = GUIDE;
            menuOrigin = new Point(box.x, body.y);
          }
        } else if (action == CLOSE) {
          command('x', 0, 0);
          end();
        }
      }
    }
    return e;
  }

  @Override public synchronized MouseEvent mouseClicked(MouseEvent e) {
    int button = e.getButton();
    if (button != NOBUTTON && (clicks & getMaskForButton(button)) != 0) {
      clicks &= ~getMaskForButton(button);
      e.consume();
      mouse = e.getPoint();
      if (button == BUTTON2 && e.getClickCount() == 2 && hit(button, false) == CAMERA) command('r', 0, 0);
    }
    return e;
  }

  @Override public synchronized MouseWheelEvent mouseWheelMoved(MouseWheelEvent e) {
    mouse = e.getPoint();
    Action target = hit(BUTTON1, false);
    if (target == null) return e;
    e.consume();
    int steps = e.getWheelRotation();
    if (!menu.isEmpty()) first = max(0, min(menu.size() - 1, first + steps));
    else if (drag == null && (target == VOLUME || target == MUTE)) saveSound(volume - 5 * steps);
    else if (target == CAMERA && drag != VOLUME) command('z', steps, 0);
    return e;
  }

  @Override public synchronized MouseEvent mouseMoved(MouseEvent e) {
    mouse = e.getPoint();
    if (menu != GUIDE && !popup.isEmpty() && !popup.intersects(mouse.x - 10, mouse.y - 10, 21, 21)) dismiss();
    return e;
  }

  @Override public MouseEvent mouseEntered(MouseEvent e) { return mouseMoved(e); }
  @Override public synchronized MouseEvent mouseExited(MouseEvent e) {
    mouse = null;
    if (menu != GUIDE) dismiss();
    return e;
  }

  @Override public synchronized void keyPressed(KeyEvent e) {
    if (camera != null && e.getKeyCode() == KeyEvent.VK_ALT && !e.isAltGraphDown()) camera.alt = true;
  }

  @Override public synchronized void keyReleased(KeyEvent e) {
    if (camera != null && e.getKeyCode() == KeyEvent.VK_ALT) camera.alt = false;
  }

  @Override public void keyTyped(KeyEvent e) {}

  @Override public synchronized void focusLost() {
    cancel();
    dismiss();
    blocked |= held;
    held = 0;
    mouse = null;
    if (camera != null) camera.cancel();
  }
}
