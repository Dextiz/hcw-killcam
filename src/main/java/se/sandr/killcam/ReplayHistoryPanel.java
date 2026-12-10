package se.sandr.killcam;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ReplayHistoryPanel extends PluginPanel {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayHistoryPanel.class);
  private static final DateTimeFormatter REPLAY_TIME = DateTimeFormatter.ofPattern("dd MMM HH:mm");
  private static final Icon PLAY_ICON = new Icon() {
    @Override public int getIconWidth() { return 9; }
    @Override public int getIconHeight() { return 10; }

    @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
      Graphics icon = graphics.create();
      try {
        icon.setColor(component.getForeground());
        icon.fillPolygon(new int[] {x, x, x + 8}, new int[] {y, y + 9, y + 4}, 3);
      } finally {
        icon.dispose();
      }
    }
  };
  private final ReplayEngine replays;
  private final FavoriteReplays favorites;
  private final Consumer<RecentDeaths.Death> play;
  private final JPanel rowsPanel = new JPanel();
  private final JLabel status = new JLabel("No replays yet");
  private final Timer refreshTimer = new Timer(1000, event -> refresh());
  private final ExecutorService files = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "hcw-saved-replays");
    thread.setDaemon(true);
    return thread;
  });
  private final Map<UUID, RecentDeaths.Death> saved = new LinkedHashMap<>();
  private final Map<UUID, ReplayRow> rows = new LinkedHashMap<>();
  private List<UUID> displayed = List.of();
  private boolean closed;
  private boolean busy;
  private String message;

  ReplayHistoryPanel(ReplayEngine replays, FavoriteReplays favorites, Consumer<RecentDeaths.Death> play) {
    super(false);
    this.replays = replays;
    this.favorites = favorites;
    this.play = play;
    setLayout(new BorderLayout(0, 8));
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    setBackground(ColorScheme.DARK_GRAY_COLOR);

    add(new JLabel("Death replays"), BorderLayout.NORTH);
    rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
    rowsPanel.setOpaque(false);
    JPanel list = new JPanel(new BorderLayout());
    list.setBackground(ColorScheme.DARKER_GRAY_COLOR);
    list.add(rowsPanel, BorderLayout.NORTH);
    JScrollPane scroller = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroller.setBorder(BorderFactory.createEmptyBorder());
    scroller.getVerticalScrollBar().setUnitIncrement(32);
    add(scroller, BorderLayout.CENTER);
    add(status, BorderLayout.SOUTH);
  }

  @Override public void onActivate() {
    if (closed) return;
    refresh();
    refreshTimer.start();
    if (!busy) updateFavorites(() -> {});
  }

  @Override public void onDeactivate() { refreshTimer.stop(); }

  void close() {
    closed = true;
    refreshTimer.stop();
    files.shutdown();
  }

  void playbackUnavailable() {
    message = "Log in to play a replay";
    refresh();
  }

  private void toggleFavorite(RecentDeaths.Death death) {
    if (busy) return;
    boolean remove = saved.containsKey(death.id);
    updateFavorites(() -> {
      if (remove) favorites.remove(death);
      else favorites.save(death);
    });
  }

  @FunctionalInterface
  private interface FileChange {
    void run() throws IOException;
  }

  private void updateFavorites(FileChange change) {
    busy = true;
    message = null;
    refresh();
    files.execute(() -> {
      try {
        change.run();
        List<RecentDeaths.Death> loaded = favorites.load();
        SwingUtilities.invokeLater(() -> {
          if (closed) return;
          saved.clear();
          for (RecentDeaths.Death death : loaded) saved.put(death.id, death);
          busy = false;
          refresh();
        });
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not update saved HCW replays", e);
        SwingUtilities.invokeLater(() -> {
          if (closed) return;
          busy = false;
          message = "Could not update saved replays";
          refresh();
        });
      }
    });
  }

  private void refresh() {
    Map<UUID, RecentDeaths.Death> entries = new LinkedHashMap<>(saved);
    for (RecentDeaths.Death death : replays.visibleDeaths()) entries.putIfAbsent(death.id, death);
    List<UUID> current = List.copyOf(entries.keySet());
    if (!current.equals(displayed)) {
      rowsPanel.removeAll();
      rows.keySet().retainAll(entries.keySet());
      for (UUID id : current) rowsPanel.add(rows.computeIfAbsent(id, key -> new ReplayRow()));
      displayed = current;
      rowsPanel.revalidate();
      rowsPanel.repaint();
    }
    entries.forEach((id, death) -> rows.get(id).showReplay(death, saved.containsKey(id)));
    status.setText(message != null ? message : current.isEmpty() ? "No replays yet" : " ");
  }

  private final class ReplayRow extends JPanel {
    private final JLabel name = new JLabel();
    private final JLabel time = new JLabel();
    private final JButton playButton = new JButton("Play");
    private final JButton starButton = new JButton("☆");
    private RecentDeaths.Death replay;

    ReplayRow() {
      super(new BorderLayout(6, 0));
      setBackground(ColorScheme.DARKER_GRAY_COLOR);
      setBorder(BorderFactory.createCompoundBorder(
          BorderFactory.createMatteBorder(0, 0, 1, 0, ColorScheme.DARK_GRAY_COLOR),
          BorderFactory.createEmptyBorder(5, 5, 5, 5)));
      JPanel details = new JPanel(new GridLayout(2, 1));
      details.setOpaque(false);
      name.putClientProperty("html.disable", Boolean.TRUE);
      time.setForeground(Color.LIGHT_GRAY);
      details.add(name);
      details.add(time);
      add(details, BorderLayout.CENTER);

      JPanel actions = new JPanel(new BorderLayout(4, 0));
      actions.setOpaque(false);
      playButton.setIcon(PLAY_ICON);
      playButton.setIconTextGap(4);
      playButton.setBackground(new Color(0xe8b863));
      playButton.setForeground(new Color(0x23180d));
      playButton.setOpaque(true);
      Font buttonFont = playButton.getFont();
      playButton.setFont(buttonFont.deriveFont(Font.BOLD, buttonFont.getSize2D() + 1));
      playButton.setMargin(new Insets(4, 8, 4, 8));
      starButton.setMargin(new Insets(2, 4, 2, 4));
      actions.add(playButton, BorderLayout.CENTER);
      actions.add(starButton, BorderLayout.EAST);
      add(actions, BorderLayout.EAST);
      playButton.addActionListener(event -> {
        message = null;
        refresh();
        play.accept(replay);
      });
      starButton.addActionListener(event -> toggleFavorite(replay));
    }

    void showReplay(RecentDeaths.Death death, boolean favorite) {
      replay = death;
      String title = death.displayName + (death.pk ? " · PK" : "");
      name.setText(title);
      name.setToolTipText(title);
      time.setText(REPLAY_TIME.format(Instant.ofEpochMilli(death.receivedAt).atZone(ZoneId.systemDefault())));
      playButton.getAccessibleContext().setAccessibleName("Play " + title);
      starButton.setEnabled(!busy);
      starButton.setText(favorite ? "★" : "☆");
      starButton.setForeground(favorite ? Color.ORANGE : Color.LIGHT_GRAY);
      String action = favorite ? "Remove saved replay" : "Save replay permanently";
      starButton.setToolTipText(action);
      starButton.getAccessibleContext().setAccessibleName(action + " for " + title);
    }
  }
}
