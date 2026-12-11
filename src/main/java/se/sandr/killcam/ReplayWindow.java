package se.sandr.killcam;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicSliderUI;

/** A RuneLite-owned, mouse-operated viewport with local playback controls. */
final class ReplayWindow extends JPanel {
  static final int WIDTH = 708, HEIGHT = 408;
  private static final int AUTO_AREA = 20;
  private static final int GRIP_SIZE = 16;
  private static final int MIN_DRAG_WIDTH = 144;
  private static final int TITLE_FONT_SIZE = 24;
  private static final int MIN_TITLE_FONT_SIZE = 12;
  private static final String TITLE = "HCW Kill Cam";
  private static final Color FRAME = new Color(109, 101, 82);
  private static final Color TRACK = new Color(255, 255, 255, 75);
  private static final Color PROGRESS = ReplayProfileCard.YELLOW;

  interface Controls {
    void send(int id, char op, int a, int b);
  }

  private final Component canvas;
  private final Controls controls;
  private final Consumer<Point> saveLocation;
  private final IntConsumer saveArea;
  private final JPanel viewport, overlay;
  private String playerName = "Player";
  private ReplayStats displayedProfile;
  private BufferedImage displayedSkill, displayedBoss, displayedCoins;
  private String bankValue = LocalBankValue.label(null);
  private final JButton play = new ReplayButton();
  private final JLabel caption = new JLabel(TITLE);
  private final JButton closeButton = new ReplayButton();
  private final JButton helpButton = new ReplayButton();
  private final JPopupMenu controlsMenu = new JPopupMenu();

  private final class ReplayButton extends JButton {
    @Override
    protected void processMouseEvent(MouseEvent e) {
      if (!moveReplay(e)) super.processMouseEvent(e);
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent e) {
      if (!moveReplay(e)) super.processMouseMotionEvent(e);
    }
  }
  private final JSlider timeline =
      new JSlider(0, 0, 0) {
        private void seekAt(MouseEvent e, boolean force) {
          int value = ((BasicSliderUI) getUI()).valueForXPosition(e.getX());
          if (force && value == getValue()) command('t', value, 0);
          else setValue(value);
        }

        @Override
        protected void processMouseEvent(MouseEvent e) {
          if (moveReplay(e)) return;
          if (SwingUtilities.isLeftMouseButton(e)) {
            if (e.getID() == MouseEvent.MOUSE_PRESSED) {
              updating = true;
              setValueIsAdjusting(true);
              updating = false;
              seekAt(e, true);
              return;
            }
            if (e.getID() == MouseEvent.MOUSE_RELEASED && getValueIsAdjusting()) {
              seekAt(e, false);
              updating = true;
              setValueIsAdjusting(false);
              updating = false;
              updateHover(e);
              return;
            }
          }
          super.processMouseEvent(e);
        }

        @Override
        protected void processMouseMotionEvent(MouseEvent e) {
          if (moveReplay(e)) return;
          if (e.getID() == MouseEvent.MOUSE_DRAGGED && getValueIsAdjusting()) {
            seekAt(e, false);
            return;
          }
          super.processMouseMotionEvent(e);
        }
      };

  private final AtomicReference<byte[]> latest = new AtomicReference<>();
  private final AtomicBoolean scheduled = new AtomicBoolean();
  private final BufferedImage image =
      new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
  private final byte[] pixels = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
  private final ComponentAdapter followCanvas =
      new ComponentAdapter() {
        @Override
        public void componentMoved(ComponentEvent e) {
          positionWindow();
        }

        @Override
        public void componentResized(ComponentEvent e) {
          positionWindow();
        }
      };
  private JWindow popup;
  private Point replayLocation, dragOffset;
  private Point resizeAnchor;
  private Rectangle resizeStart;
  private boolean resized;
  private int moveButton = MouseEvent.NOBUTTON;
  private boolean moved;
  private int sceneId, time, displayed;
  private int replayArea;
  private boolean fixed;
  private boolean cached, closed, updating, hasFrame, playing, freeCamera, testReplay;

  ReplayWindow(Component canvas, Point location,
      Consumer<Point> saveLocation, IntConsumer saveArea, Controls controls) {
    super(new BorderLayout());
    this.canvas = canvas;
    replayLocation = location;
    this.saveLocation = saveLocation;
    this.saveArea = saveArea;
    this.controls = controls;
    setPreferredSize(new Dimension(WIDTH, HEIGHT));
    setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createLineBorder(new Color(32, 27, 21)),
        BorderFactory.createLineBorder(new Color(166, 149, 113))));
    getAccessibleContext().setAccessibleName(TITLE);
    caption.setName("replay-title");
    caption.setOpaque(true);
    caption.setBackground(new Color(25, 22, 17));
    caption.setForeground(new Color(236, 218, 172));
    caption.setFont(caption.getFont().deriveFont(Font.BOLD, (float) MIN_TITLE_FONT_SIZE));
    caption.setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(0, 0, 1, 1, FRAME), new EmptyBorder(3, 8, 3, 8)));
    int closeButtonSize = 2 * caption.getPreferredSize().height;
    Insets titleInsets = caption.getInsets();
    Font largeTitle = caption.getFont().deriveFont((float) TITLE_FONT_SIZE);
    caption.setFont(largeTitle);
    viewport =
        new JPanel() {
          @Override
          protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (hasFrame) {
              Graphics2D scaled = (Graphics2D) g.create();
              scaled.setRenderingHint(
                  RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
              scaled.drawImage(image, 0, 0, getWidth(), getHeight(), null);
              scaled.dispose();
            }
            paintProfile(g, caption.getPreferredSize().height);
          }
        };
    viewport.setName("scene");
    viewport.setBackground(Color.BLACK);
    overlay =
        new JPanel(new BorderLayout(8, 0)) {
          @Override
          protected void paintComponent(Graphics g) {
            Graphics2D shade = (Graphics2D) g.create();
            shade.setColor(new Color(25, 22, 17, 230));
            shade.fillRect(0, 0, getWidth(), getHeight());
            shade.setColor(FRAME);
            shade.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            shade.dispose();
          }
        };
    overlay.setName("playback-overlay");
    overlay.setOpaque(false);
    overlay.setBorder(new EmptyBorder(1, 5, 1, 12));
    overlay.setVisible(false);

    play.setName("playback-toggle");
    play.setPreferredSize(new Dimension(32, 32));
    play.setIcon(new PlaybackIcon());
    play.setFocusable(false);
    play.setContentAreaFilled(false);
    play.setBorderPainted(false);
    play.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    play.addActionListener(e -> command('p', 0, 0));
    overlay.add(play, BorderLayout.WEST);

    timeline.setName("timeline");
    timeline.setFocusable(false);
    timeline.setOpaque(false);
    timeline.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    timeline.getAccessibleContext().setAccessibleName("Seek");
    timeline.setUI(new TimelineUI(timeline));
    timeline.addChangeListener(
        e -> {
          if (!updating) command('t', timeline.getValue(), 0);
        });
    overlay.add(timeline, BorderLayout.CENTER);

    closeButton.setText("\u00d7");
    closeButton.setName("replay-close");
    closeButton.getAccessibleContext().setAccessibleName("Close replay");
    closeButton.setFocusable(false);
    closeButton.setMargin(new Insets(0, 0, 1, 0));
    closeButton.setForeground(caption.getForeground());
    closeButton.setBackground(caption.getBackground());
    closeButton.setFont(closeButton.getFont().deriveFont(Font.BOLD, 26f));
    closeButton.setBorder(BorderFactory.createMatteBorder(0, 1, 1, 0, FRAME));
    closeButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    closeButton.addActionListener(e -> closeReplay());

    helpButton.setText("?");
    helpButton.setName("replay-controls");
    helpButton.getAccessibleContext().setAccessibleName("Show replay controls");
    helpButton.setToolTipText("Show replay controls");
    helpButton.setFocusable(false);
    helpButton.setMargin(new Insets(0, 0, 0, 0));
    helpButton.setForeground(caption.getForeground());
    helpButton.setBackground(caption.getBackground());
    helpButton.setBorder(BorderFactory.createMatteBorder(0, 1, 1, 0, FRAME));
    helpButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

    JLabel guide = new JLabel("<html><table cellspacing='4' cellpadding='0'>"
        + "<tr><td><b>Drag the scene</b></td><td>Rotate camera</td></tr>"
        + "<tr><td><b>Hold Shift + drag</b></td><td>Pan camera</td></tr>"
        + "<tr><td><b>Scroll over the scene</b></td><td>Zoom</td></tr>"
        + "<tr><td><b>Double-click middle button</b></td><td>Reset camera</td></tr>"
        + "<tr><td><b>Play button</b></td><td>Play or pause</td></tr>"
        + "<tr><td><b>Click or drag timeline</b></td><td>Seek</td></tr>"
        + "<tr><td><b>Hold Alt + drag</b></td><td>Move replay window</td></tr>"
        + "<tr><td><b>Alt + right-click</b></td><td>Reset window position</td></tr>"
        + "<tr><td><b>Drag bottom-right corner</b></td><td>Resize window</td></tr>"
        + "<tr><td><b>× or right-click the scene</b></td><td>Close replay</td></tr>"
        + "</table></html>");
    guide.setForeground(caption.getForeground());
    controlsMenu.setBackground(caption.getBackground());
    controlsMenu.setBorder(BorderFactory.createCompoundBorder(
        BorderFactory.createLineBorder(FRAME), new EmptyBorder(5, 6, 5, 6)));
    controlsMenu.add(guide);
    helpButton.addActionListener(e -> {
      if (controlsMenu.isVisible()) controlsMenu.setVisible(false);
      else controlsMenu.show(helpButton, helpButton.getWidth() - controlsMenu.getPreferredSize().width,
          helpButton.getHeight());
    });

    JPanel grip = new JPanel() {
      @Override
      protected void paintComponent(Graphics g) {
        int right = getWidth() - 3;
        int bottom = getHeight() - 3;
        g.setColor(new Color(25, 22, 17, 210));
        g.fillPolygon(new int[] {right - 12, right + 1, right + 1},
            new int[] {bottom + 1, bottom - 12, bottom + 1}, 3);
        g.setColor(new Color(166, 149, 113));
        for (int length = 3; length <= 9; length += 3) {
          g.drawLine(right - length, bottom, right, bottom - length);
        }
      }
    };
    grip.setName("resize-grip");
    grip.setOpaque(false);
    grip.setCursor(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR));
    grip.getAccessibleContext().setAccessibleName("Resize replay");

    JLayeredPane layers =
        new JLayeredPane() {
          @Override
          public void doLayout() {
            int margin = getHeight() >= 60 && getWidth() >= 80 ? 6 : 0;
            int h = Math.min(getWidth() < 480 ? 30 : 36, getHeight() - 2 * margin);
            viewport.setBounds(0, 0, getWidth(), getHeight());
            overlay.setBounds(margin, getHeight() - h - margin, getWidth() - 2 * margin, h);
            int closeSize = Math.min(closeButtonSize, Math.min(getWidth(), getHeight()));
            int helpSize = helpButton.isVisible() ? Math.min(26, getWidth() - closeSize) : 0;
            int headerWidth = getWidth() - closeSize - helpSize;
            int availableTitleWidth = headerWidth - titleInsets.left - titleInsets.right;
            Font titleFont = largeTitle;
            while (titleFont.getSize() > MIN_TITLE_FONT_SIZE
                && caption.getFontMetrics(titleFont).stringWidth(caption.getText()) > availableTitleWidth) {
              titleFont = largeTitle.deriveFont(titleFont.getSize2D() - 4f);
            }
            if (!titleFont.equals(caption.getFont())) caption.setFont(titleFont);
            Dimension labelSize = caption.getPreferredSize();
            caption.setBounds(
                0,
                0,
                Math.min(headerWidth, labelSize.width),
                Math.min(getHeight(), labelSize.height));
            helpButton.setBounds(headerWidth, 0, helpSize, closeSize);
            closeButton.setBounds(getWidth() - closeSize, 0, closeSize, closeSize);
            int gripSize = Math.min(GRIP_SIZE, Math.min(getWidth(), getHeight()));
            grip.setBounds(getWidth() - gripSize, getHeight() - gripSize, gripSize, gripSize);
          }
        };
    layers.add(viewport, JLayeredPane.DEFAULT_LAYER);
    layers.add(overlay, JLayeredPane.PALETTE_LAYER);
    layers.add(caption, JLayeredPane.MODAL_LAYER);
    layers.add(helpButton, JLayeredPane.MODAL_LAYER);
    layers.add(closeButton, JLayeredPane.MODAL_LAYER);
    layers.add(grip, JLayeredPane.DRAG_LAYER);
    add(layers, BorderLayout.CENTER);

    MouseAdapter hover =
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent e) {
            updateHover(e);
          }

          @Override
          public void mouseExited(MouseEvent e) {
            updateHover(e);
          }
        };
    for (Component c : new Component[] {viewport, overlay, play, timeline, caption, helpButton, closeButton, grip, this})
      c.addMouseListener(hover);

    MouseAdapter placement = new MouseAdapter() {
      @Override public void mousePressed(MouseEvent e) { moveReplay(e); }
      @Override public void mouseReleased(MouseEvent e) { moveReplay(e); }
      @Override public void mouseClicked(MouseEvent e) { moveReplay(e); }
      @Override public void mouseDragged(MouseEvent e) { moveReplay(e); }
    };
    for (Component c : new Component[] {viewport, overlay, caption, this}) {
      c.addMouseListener(placement);
      c.addMouseMotionListener(placement);
    }

    MouseAdapter resizing = new MouseAdapter() {
      @Override
      public void mousePressed(MouseEvent e) {
        if (moveReplay(e) || popup == null || !SwingUtilities.isLeftMouseButton(e)) return;
        resizeAnchor = e.getLocationOnScreen();
        resizeStart = popup.getBounds();
      }

      @Override
      public void mouseDragged(MouseEvent e) {
        if (resizeAnchor == null) {
          moveReplay(e);
          return;
        }
        resizeReplay(e.getLocationOnScreen());
      }

      @Override
      public void mouseReleased(MouseEvent e) {
        if (!moveReplay(e) && SwingUtilities.isLeftMouseButton(e)) finishResize();
      }

      @Override
      public void mouseClicked(MouseEvent e) {
        moveReplay(e);
      }
    };
    grip.addMouseListener(resizing);
    grip.addMouseMotionListener(resizing);

    MouseAdapter camera =
        new MouseAdapter() {
          private Point last;

          @Override
          public void mousePressed(MouseEvent e) {
            if (e.isConsumed()) return;
            if (SwingUtilities.isLeftMouseButton(e) || SwingUtilities.isMiddleMouseButton(e))
              last = e.getPoint();
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            last = null;
          }

          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.isConsumed()) return;
            if (SwingUtilities.isRightMouseButton(e)) closeReplay();
            if (SwingUtilities.isMiddleMouseButton(e) && e.getClickCount() == 2) command('r', 0, 0);
          }

          @Override
          public void mouseDragged(MouseEvent e) {
            if (e.isConsumed() || last == null) return;
            int dx =
                Math.round((e.getX() - last.x) * WIDTH / (float) Math.max(1, viewport.getWidth()));
            int dy =
                Math.round(
                    (e.getY() - last.y) * HEIGHT / (float) Math.max(1, viewport.getHeight()));
            last = e.getPoint();
            if (dx != 0 || dy != 0) command(e.isShiftDown() ? 'm' : 'o', dx, dy);
          }

          @Override
          public void mouseWheelMoved(MouseWheelEvent e) {
            command('z', e.getWheelRotation(), 0);
            e.consume();
          }
        };
    viewport.addMouseListener(camera);
    viewport.addMouseMotionListener(camera);
    viewport.addMouseWheelListener(camera);
  }

  private void paintProfile(Graphics graphics, int captionHeight) {
    int x = 6, y = captionHeight + 4;
    int room = viewport.getHeight() - y - Math.min(42, viewport.getHeight() / 4);
    double scale = Math.min(1.10, Math.min((viewport.getWidth() - 2. * x) / ReplayProfileCard.WIDTH,
        (double) room / ReplayProfileCard.HEIGHT));
    if (scale < .55) return;
    Graphics2D g = (Graphics2D) graphics.create(x, y, (int) (ReplayProfileCard.WIDTH * scale),
        (int) (ReplayProfileCard.HEIGHT * scale));
    ReplayProfileCard.paint(g, viewport, playerName, displayedProfile, displayedSkill, displayedBoss, displayedCoins,
        bankValue, scale);
    g.dispose();
  }

  void setProfile(int id, ReplayStats stats, BufferedImage skill, BufferedImage boss) {
    SwingUtilities.invokeLater(() -> {
      if (popup == null || sceneId != id) return;
      displayedProfile = stats;
      displayedSkill = skill;
      displayedBoss = boss;
      describeProfile();
      viewport.repaint();
    });
  }

  private void describeProfile() {
    String profile = playerName;
    if (displayedProfile != null) {
      profile += ", total level " + displayedProfile.total;
      if (displayedProfile.skill != null) {
        profile += ", highest skill " + displayedProfile.skill.getName() + " " + displayedProfile.level;
      }
      if (displayedProfile.boss != null) {
        profile += ", " + displayedProfile.boss.getName() + " " + displayedProfile.kc
            + " KC, rank " + displayedProfile.rank;
      }
    }
    viewport.getAccessibleContext().setAccessibleDescription(profile + ", bank value " + bankValue);
  }

  void setCoinIcon(int id, BufferedImage coins) {
    SwingUtilities.invokeLater(() -> {
      if (popup == null || sceneId != id) return;
      displayedCoins = coins;
      viewport.repaint();
    });
  }

  private void updateHover(MouseEvent e) {
    Point pointer = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), this);
    overlay.setVisible(contains(pointer) || timeline.getValueIsAdjusting());
  }

  private void command(char op, int a, int b) {
    if (popup != null) controls.send(sceneId, op, a, b);
  }

  private void closeReplay() {
    command('x', 0, 0);
    dismiss();
  }

  void open(int id, ReplayClip clip, boolean fromCache) {
    SwingUtilities.invokeLater(
        () -> {
          if (closed || !canvas.isShowing()) return;
          dismiss();
          Window owner = SwingUtilities.getWindowAncestor(canvas);
          if (owner == null) return;
          sceneId = id;
          String name = clip.name.replace('\u00a0', ' ').strip();
          caption.setText(clip.pkVictim == null ? TITLE : TITLE + " · PK");
          caption.setToolTipText(clip.pkVictim == null ? null : name + " killed " + clip.pkVictim);
          playerName = name.isEmpty() ? "Player" : name;
          displayedProfile = clip.stats;
          displayedSkill = null;
          displayedBoss = null;
          bankValue = LocalBankValue.label(clip.bank);
          describeProfile();
          cached = fromCache;
          testReplay = clip.test;
          time = 0;
          displayed = 0;
          hasFrame = false;
          playing = true;
          freeCamera = false;
          updating = true;
          timeline.setValueIsAdjusting(false);
          timeline.setMaximum(clip.duration);
          timeline.setValue(0);
          updating = false;
          overlay.setVisible(false);
          popup = new JWindow(owner);
          popup.setName("hcw-killcam-replay");
          popup.setAutoRequestFocus(false);
          popup.setFocusableWindowState(false);
          popup.setContentPane(this);
          owner.addComponentListener(followCanvas);
          canvas.addComponentListener(followCanvas);
          positionWindow();
          popup.setVisible(true);
          overlay.setVisible(getMousePosition(true) != null);
        });
  }

  private void positionWindow() {
    if (popup == null || !canvas.isShowing()) return;
    Rectangle bounds = visibleCanvas();
    if (bounds.isEmpty()) return;
    Rectangle position = replayBounds(bounds, fixed, replayArea);
    if (replayLocation != null) {
      Point offset = clampLocation(replayLocation, bounds, position.getSize());
      position.setLocation(bounds.x + offset.x, bounds.y + offset.y);
    }
    popup.setBounds(position);
  }

  private Rectangle visibleCanvas() {
    Point origin = canvas.getLocationOnScreen();
    Rectangle game = new Rectangle(origin.x, origin.y, canvas.getWidth(), canvas.getHeight());
    return canvas.getGraphicsConfiguration().getBounds().intersection(game);
  }

  private static Point clampLocation(Point offset, Rectangle canvasBounds, Dimension size) {
    return new Point(
        Math.max(0, Math.min(offset.x, canvasBounds.width - size.width)),
        Math.max(0, Math.min(offset.y, canvasBounds.height - size.height)));
  }

  private boolean moveReplay(MouseEvent e) {
    if (popup == null) return false;
    switch (e.getID()) {
      case MouseEvent.MOUSE_PRESSED:
        moveButton = MouseEvent.NOBUTTON;
        if (!e.isAltDown()
            || (!SwingUtilities.isLeftMouseButton(e) && !SwingUtilities.isRightMouseButton(e)))
          return false;
        moveButton = e.getButton();
        if (SwingUtilities.isRightMouseButton(e)) {
          replayLocation = null;
          saveLocation.accept(null);
          positionWindow();
        } else {
          dragOffset = e.getLocationOnScreen();
          dragOffset.translate(-popup.getX(), -popup.getY());
        }
        break;
      case MouseEvent.MOUSE_DRAGGED:
        if (dragOffset == null || !canvas.isShowing()) return false;
        Rectangle bounds = visibleCanvas();
        if (bounds.isEmpty()) break;
        Point offset = e.getLocationOnScreen();
        offset.translate(-bounds.x - dragOffset.x, -bounds.y - dragOffset.y);
        Point clamped = clampLocation(offset, bounds, popup.getSize());
        Point position = new Point(bounds.x + clamped.x, bounds.y + clamped.y);
        if (!position.equals(popup.getLocation())) {
          replayLocation = clamped;
          popup.setLocation(position);
          moved = true;
        }
        break;
      case MouseEvent.MOUSE_RELEASED:
        if (moveButton != e.getButton()) return false;
        finishMove();
        break;
      case MouseEvent.MOUSE_CLICKED:
        if (moveButton != e.getButton()) return false;
        moveButton = MouseEvent.NOBUTTON;
        break;
      default:
        return false;
    }
    e.consume();
    return true;
  }

  private void finishMove() {
    if (moved) saveLocation.accept(replayLocation);
    dragOffset = null;
    moved = false;
  }

  private void resizeReplay(Point pointer) {
    if (popup == null || !canvas.isShowing()) return;
    Rectangle bounds = visibleCanvas();
    if (bounds.isEmpty()) return;
    double dx = pointer.x - resizeAnchor.x;
    double dy = (pointer.y - resizeAnchor.y) * ((double) WIDTH / HEIGHT);
    double change = Math.abs(dx) >= Math.abs(dy) ? dx : dy;
    if (!resized && Math.abs(change) < 3) return;
    double width = Math.max(MIN_DRAG_WIDTH, resizeStart.width + change);
    double area = 100. * width * width * HEIGHT / ((double) WIDTH * bounds.width * bounds.height);
    int sizePercent = (int) Math.round(Math.max(1., Math.min(100., area)));
    Rectangle size = replayBounds(bounds, fixed, sizePercent);
    if (size.getSize().equals(popup.getSize())) return;
    Point offset = new Point(resizeStart.x - bounds.x, resizeStart.y - bounds.y);
    replayLocation = clampLocation(offset, bounds, size.getSize());
    replayArea = sizePercent;
    positionWindow();
    resized = true;
  }

  private void finishResize() {
    if (resized) {
      saveArea.accept(replayArea);
      saveLocation.accept(replayLocation);
    }
    resizeAnchor = null;
    resizeStart = null;
    resized = false;
  }

  static Rectangle replayBounds(Rectangle visibleCanvas, boolean fixed, int customArea) {
    int margin = visibleCanvas.width > 50 && visibleCanvas.height > 50 ? 8 : 0;
    int area = customArea > 0 ? Math.min(customArea, 100) : AUTO_AREA;
    double fit =
        Math.min(
            (visibleCanvas.width - 2. * margin) / WIDTH,
            (visibleCanvas.height - 2. * margin) / HEIGHT);
    double limit =
        Math.sqrt(
            (double) visibleCanvas.width * visibleCanvas.height * area / (100. * WIDTH * HEIGHT));
    double preferred = customArea > 0 ? fit : fixed ? .5 : 1.;
    double scale = Math.min(preferred, Math.min(fit, limit));
    int width = (int) (WIDTH * scale);
    int height = (int) (HEIGHT * scale);
    return new Rectangle(
        visibleCanvas.x + visibleCanvas.width - width - margin,
        visibleCanvas.y + margin,
        width,
        height);
  }

  void setFixed(boolean fixed) {
    SwingUtilities.invokeLater(
        () -> {
          this.fixed = fixed;
          positionWindow();
        });
  }

  void setHelpHidden(boolean hidden) {
    SwingUtilities.invokeLater(() -> {
      if (hidden) controlsMenu.setVisible(false);
      helpButton.setVisible(!hidden);
      revalidate();
      repaint();
    });
  }

  void setReplayArea(int area) {
    SwingUtilities.invokeLater(
        () -> {
          replayArea = area;
          positionWindow();
        });
  }

  void frame(byte[] bytes) {
    if (bytes.length != 12 + WIDTH * HEIGHT * 3) return;
    latest.set(bytes);
    if (scheduled.compareAndSet(false, true)) SwingUtilities.invokeLater(this::display);
  }

  private void display() {
    byte[] data = latest.getAndSet(null);
    if (data != null && popup != null) {
      ByteBuffer b = ByteBuffer.wrap(data);
      if (b.getInt() == sceneId) {
        int flags = b.get() & 255;
        b.get(); // Playback speed.
        time = b.getShort() & 65535;
        b.getInt(); // Current and maximum HP.
        b.get(pixels);
        displayed++;
        hasFrame = true;
        playing = (flags & 1) != 0;
        freeCamera = (flags & 2) != 0;
        play.getAccessibleContext()
            .setAccessibleName(
                playing ? "Pause" : (time == timeline.getMaximum() ? "Replay" : "Play"));
        if (!timeline.getValueIsAdjusting()) {
          updating = true;
          timeline.setValue(time);
          updating = false;
        }
        viewport.repaint();
        if (overlay.isVisible()) play.repaint();
      }
    }
    scheduled.set(false);
    if (latest.get() != null && scheduled.compareAndSet(false, true))
      SwingUtilities.invokeLater(this::display);
  }

  boolean cached() {
    return cached;
  }

  int time() {
    return time;
  }

  int displayedFrames() {
    return displayed;
  }

  boolean playing() {
    return playing;
  }

  boolean testReplay() {
    return testReplay;
  }

  boolean freeCamera() {
    return freeCamera;
  }

  private void dismiss() {
    controlsMenu.setVisible(false);
    if (popup != null) {
      finishMove();
      finishResize();
      moveButton = MouseEvent.NOBUTTON;
      canvas.removeComponentListener(followCanvas);
      popup.getOwner().removeComponentListener(followCanvas);
      popup.dispose();
      popup = null;
      hasFrame = false;
      Arrays.fill(pixels, (byte) 0);
      playerName = "Player";
      displayedProfile = null;
      displayedSkill = null;
      displayedBoss = null;
      displayedCoins = null;
      bankValue = LocalBankValue.label(null);
      viewport.getAccessibleContext().setAccessibleDescription(null);
    }
  }

  void end() {
    SwingUtilities.invokeLater(this::dismiss);
  }

  void close() {
    SwingUtilities.invokeLater(
        () -> {
          closed = true;
          dismiss();
        });
  }

  private final class PlaybackIcon implements Icon {
    @Override
    public int getIconWidth() {
      return 18;
    }

    @Override
    public int getIconHeight() {
      return 18;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
      Graphics2D icon = (Graphics2D) g.create();
      icon.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      icon.translate(x, y);
      icon.setColor(play.getModel().isRollover() ? PROGRESS : Color.WHITE);
      if (playing) {
        icon.fillRoundRect(4, 2, 4, 14, 2, 2);
        icon.fillRoundRect(11, 2, 4, 14, 2, 2);
      } else {
        icon.fillPolygon(new int[] {5, 5, 16}, new int[] {1, 17, 9}, 3);
      }
      icon.dispose();
    }
  }

  private static final class TimelineUI extends BasicSliderUI {
    TimelineUI(JSlider bar) {
      super(bar);
    }

    @Override
    protected Dimension getThumbSize() {
      return new Dimension(14, 14);
    }

    @Override
    public void paintTrack(Graphics g) {
      int y = trackRect.y + trackRect.height / 2 - 2;
      int head = thumbRect.x + thumbRect.width / 2;
      g.setColor(TRACK);
      g.fillRoundRect(trackRect.x, y, trackRect.width, 4, 4, 4);
      g.setColor(PROGRESS);
      g.fillRoundRect(trackRect.x, y, Math.max(0, head - trackRect.x), 4, 4, 4);
    }

    @Override
    public void paintThumb(Graphics g) {
      Graphics2D thumb = (Graphics2D) g.create();
      thumb.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      thumb.setColor(Color.WHITE);
      thumb.fillOval(thumbRect.x + 2, thumbRect.y + 2, 10, 10);
      thumb.dispose();
    }
  }
}
