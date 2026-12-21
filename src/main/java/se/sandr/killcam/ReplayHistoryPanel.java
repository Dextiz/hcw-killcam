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
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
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
  private final DownloadedReplays downloads;
  private final Consumer<RecentDeaths.Death> play;
  private final Consumer<FavoriteReplays.Entry> playFavorite;
  private final Function<ReplayArchiveClient.Entry, CompletableFuture<Boolean>> archiveFilter;
  private final JToggleButton archiveView = new JToggleButton("Recent Deaths");
  private final JToggleButton localView = new JToggleButton("Local Deaths", true);
  private final JPanel preview = new JPanel(new BorderLayout());
  private JPanel modeChoices;
  private final JButton moreLocal = new JButton("Show more");
  private int localLimit = ReplayArchiveClient.PAGE_SIZE;
  private boolean onFirstPage = true;
  private final JComboBox<ReplayArchiveClient.Order> archiveOrder = new JComboBox<>(ReplayArchiveClient.Order.values());
  private final JPanel archiveControls = new JPanel(new GridLayout(1, 2, 4, 0));
  private final JButton refreshHistory = new JButton("Refresh");
  private final JButton olderHistory = new JButton("Next page");
  private List<ReplayArchiveClient.Entry> archiveEntries = List.of();
  private ReplayArchiveClient archiveConnection;
  private ReplayArchiveClient.Entry nextArchivePage;
  private long archiveRequest;
  private boolean archiveLoading;
  private String archiveStatus;
  private final BooleanSupplier demosHidden;
  private final JCheckBox hideDemos = new JCheckBox("Hide demos");
  private final JPanel demosPanel = new JPanel();
  private final JPanel cards = new JPanel();
  private final JPanel rowsPanel = new JPanel();
  private final JLabel uploads = new JLabel();
  private final JLabel status = new JLabel("No deaths yet");
  private final Timer refreshTimer = new Timer(1000, event -> refresh());
  private final ScheduledExecutorService files = Executors.newSingleThreadScheduledExecutor(task -> {
    Thread thread = new Thread(task, "hcw-saved-replays");
    thread.setDaemon(true);
    return thread;
  });
  private List<DownloadedReplays.Entry> cached = List.of();
  private final Map<UUID, FavoriteReplays.Entry> saved = new LinkedHashMap<>();
  private final Map<UUID, ReplayRow> rows = new LinkedHashMap<>();
  private List<UUID> displayed = List.of();
  private boolean closed;
  private boolean busy;
  private boolean reloadSaved;
  private String message;
  private Runnable onOpen;

  ReplayHistoryPanel(ReplayEngine replays, FavoriteReplays favorites, DownloadedReplays downloads,
      Function<ReplayArchiveClient.Entry, CompletableFuture<Boolean>> archiveFilter,
      Consumer<RecentDeaths.Death> play, Consumer<FavoriteReplays.Entry> playFavorite, Consumer<ReplayDemo> playDemo,
      BooleanSupplier demosHidden, Consumer<Boolean> setDemosHidden) {
    super(false);
    this.replays = replays;
    this.favorites = favorites;
    this.downloads = downloads;
    this.play = play;
    this.playFavorite = playFavorite;
    this.archiveFilter = archiveFilter;
    this.demosHidden = demosHidden;
    setLayout(new BorderLayout(0, 8));
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
    setBackground(ColorScheme.DARK_GRAY_COLOR);

    JPanel header = new JPanel(new BorderLayout(0, 6));
    header.setOpaque(false);
    JPanel heading = new JPanel(new BorderLayout(4, 0));
    heading.setOpaque(false);
    heading.add(new JLabel("Death replays"), BorderLayout.WEST);
    hideDemos.setOpaque(false);
    hideDemos.addActionListener(event -> {
      boolean hidden = hideDemos.isSelected();
      demosPanel.setVisible(!hidden && !archiveView.isSelected());
      setDemosHidden.accept(hidden);
    });
    heading.add(hideDemos, BorderLayout.EAST);
    header.add(heading, BorderLayout.NORTH);
    var tabs = new javax.swing.ButtonGroup();
    var tabBar = new JPanel(new GridLayout(1,2,3,0));
    for (JToggleButton tab : List.of(archiveView,localView)) {
      tabs.add(tab);
      tab.setMargin(new Insets(4,1,4,1));
      tabBar.add(tab);
    }
    archiveView.setToolTipText("Browse shared replays from the last 7 days");
    localView.setToolTipText("Your recordings, favorites, downloads and demos");
    archiveView.addActionListener(event -> loadArchive(null));
    localView.addActionListener(event -> {
      message = null;
      localLimit = ReplayArchiveClient.PAGE_SIZE;
      archiveRequest++;
      archiveLoading = false;
      archiveEntries = List.of();
      refresh();
    });
    JPanel navigation = new JPanel(new BorderLayout(0, 5));
    navigation.setOpaque(false);
    uploads.setForeground(new Color(0xe8b863));
    uploads.setHorizontalAlignment(JLabel.CENTER);
    navigation.add(uploads, BorderLayout.NORTH);
    navigation.add(tabBar, BorderLayout.CENTER);
    header.add(navigation, BorderLayout.CENTER);
    updateUploads();
    archiveOrder.getAccessibleContext().setAccessibleName("Sort shared replays");
    archiveOrder.setVisible(false);
    archiveOrder.addActionListener(event -> {
      if (archiveView.isSelected()) loadArchive(null);
    });
    header.add(archiveOrder, BorderLayout.SOUTH);
    add(header, BorderLayout.NORTH);
    rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
    rowsPanel.setOpaque(false);
    JPanel list = new JPanel(new BorderLayout());
    list.setBackground(ColorScheme.DARKER_GRAY_COLOR);
    demosPanel.setLayout(new BoxLayout(demosPanel, BoxLayout.Y_AXIS));
    demosPanel.setOpaque(false);
    for (ReplayDemo demo : ReplayDemo.values()) {
      ReplayRow row = new ReplayRow(false);
      row.showTitle(demo.displayName, () -> playDemo.accept(demo));
      demosPanel.add(row);
    }
    updateDemoVisibility();
    cards.setLayout(new BoxLayout(cards, BoxLayout.Y_AXIS));
    cards.setOpaque(false);
    cards.add(demosPanel);
    cards.add(rowsPanel);
    moreLocal.setAlignmentX(Component.CENTER_ALIGNMENT);
    moreLocal.addActionListener(e -> { localLimit += ReplayArchiveClient.PAGE_SIZE; refresh(); });
    moreLocal.setVisible(false);
    cards.add(moreLocal);
    preview.setOpaque(false);
    cards.add(preview);
    list.add(cards, BorderLayout.NORTH);
    JScrollPane scroller = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroller.setBorder(BorderFactory.createEmptyBorder());
    scroller.getVerticalScrollBar().setUnitIncrement(32);
    add(scroller, BorderLayout.CENTER);
    archiveControls.setOpaque(false);
    archiveControls.add(refreshHistory);
    archiveControls.add(olderHistory);
    refreshHistory.addActionListener(event -> loadArchive(null));
    olderHistory.addActionListener(event -> loadArchive(nextArchivePage));
    archiveControls.setVisible(false);
    JPanel footer = new JPanel(new BorderLayout(0, 6));
    footer.setOpaque(false);
    footer.add(archiveControls, BorderLayout.NORTH);
    footer.add(status, BorderLayout.SOUTH);
    add(footer, BorderLayout.SOUTH);
    files.scheduleWithFixedDelay(this::loadDownloads, 0, 1, TimeUnit.MINUTES);
  }

  // Only live builds can offer an online mode. The local tab and cached downloads stay usable.
  void offerModes(Runnable share, Runnable view) {
    if (closed || modeChoices != null) return;
    modeChoices = new JPanel();
    modeChoices.setLayout(new BoxLayout(modeChoices, BoxLayout.Y_AXIS));
    modeChoices.setOpaque(false);
    modeChoices.setBorder(BorderFactory.createEmptyBorder(15, 8, 14, 8));
    modeChoices.add(hint("Sharing and viewing are off", new Color(0xe8b863)));
    modeChoices.add(javax.swing.Box.createVerticalStrut(5));
    modeChoices.add(hint("Choose how to watch replays.", Color.WHITE));
    addMode("Accept sharing", "Share replays and HCW notices.", SharingNotice.Style.SHARE, share);
    addMode("Viewer only", "Watch without auto-sharing.", SharingNotice.Style.VIEWER, view);
    modeChoices.add(javax.swing.Box.createVerticalStrut(15));
    modeChoices.add(hint("Both connect to our server,", Color.LIGHT_GRAY));
    modeChoices.add(hint("which sees your IP address.", Color.LIGHT_GRAY));
    modeChoices.setVisible(false);
    cards.add(modeChoices, 0);
    refresh();
  }

  private static JLabel hint(String text, Color color) {
    JLabel label = new JLabel(text);
    label.setForeground(color);
    label.setAlignmentX(Component.CENTER_ALIGNMENT);
    return label;
  }

  private void addMode(String title, String detail, SharingNotice.Style style, Runnable select) {
    JButton button = SharingNotice.action(title, style, false);
    button.addActionListener(event -> {
      if (!closed && archiveView.isSelected() && replays.archive() == null) select.run();
    });
    button.getAccessibleContext().setAccessibleDescription(detail);
    modeChoices.add(javax.swing.Box.createVerticalStrut(13));
    modeChoices.add(button);
    modeChoices.add(javax.swing.Box.createVerticalStrut(3));
    modeChoices.add(hint(detail, Color.LIGHT_GRAY));
  }

  // Dev builds have no relay. Keep examples separate from history, favorites and the upload queue.
  void addUploadPreview(Runnable playDemo) {
    JToggleButton toggle = new JToggleButton("Upload preview · 1.2 dev", true);
    toggle.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, toggle.getPreferredSize().height));
    toggle.setAlignmentX(Component.CENTER_ALIGNMENT);
    JPanel examples = new JPanel();
    examples.setLayout(new BoxLayout(examples, BoxLayout.Y_AXIS));
    examples.setOpaque(false);
    JLabel hint = new JLabel("Simulated · nothing is sent");
    hint.setAlignmentX(Component.CENTER_ALIGNMENT);
    hint.setForeground(Color.LIGHT_GRAY);
    examples.add(hint);
    long at = System.currentTimeMillis();
    for (RecentDeaths.Delivery state : List.of(RecentDeaths.Delivery.PRIVATE, RecentDeaths.Delivery.FAILED,
        RecentDeaths.Delivery.SENT, RecentDeaths.Delivery.SENDING, RecentDeaths.Delivery.LOCAL)) {
      ReplayRow row = new ReplayRow(true);
      row.showTitle("HCW Demo", playDemo);
      row.starButton.setVisible(false);
      row.showDelivery(at, state);
      if (state == RecentDeaths.Delivery.FAILED) {
        row.allowRetry(() -> {
          row.uploadButton.setVisible(false);
          row.showDelivery(at, RecentDeaths.Delivery.SENDING);
          Timer done = new Timer(1500, event -> row.showDelivery(at, RecentDeaths.Delivery.SENT));
          done.setRepeats(false);
          done.start();
        });
        row.uploadButton.setToolTipText("Simulate a successful retry locally");
      }
      examples.add(row);
    }
    toggle.addActionListener(event -> examples.setVisible(toggle.isSelected()));
    preview.add(toggle, BorderLayout.NORTH);
    preview.add(examples, BorderLayout.CENTER);
  }

  void onOpen(Runnable action) { onOpen = action; }

  @Override public void onActivate() {
    if (closed) return;
    archiveView.setSelected(true);
    updateDemoVisibility();
    loadArchive(null);
    refreshTimer.start();
    files.execute(this::loadDownloads);
    if (!busy) updateFavorites(() -> {});
    if (onOpen != null) SwingUtilities.invokeLater(() -> {
      if (!closed && isShowing()) onOpen.run();
    });
  }

  @Override public void onDeactivate() { refreshTimer.stop(); }

  void close() {
    closed = true;
    refreshTimer.stop();
    files.shutdown();
  }

  void updateDemoVisibility() {
    boolean hidden = demosHidden.getAsBoolean();
    hideDemos.setSelected(hidden);
    demosPanel.setVisible(!hidden && !archiveView.isSelected());
  }

  void playbackUnavailable() {
    message = "Log in to play a replay";
    refresh();
  }

  @FunctionalInterface
  private interface FileChange {
    void run() throws IOException;
  }

  private void updateFavorites(FileChange change) {
    if (busy || closed) return;
    busy = true;
    message = null;
    refresh();
    files.execute(() -> {
      try {
        change.run();
        List<FavoriteReplays.Entry> loaded = favorites.load();
        SwingUtilities.invokeLater(() -> {
          if (closed) return;
          saved.clear();
          for (FavoriteReplays.Entry entry : loaded) saved.put(entry.id, entry);
          busy = false;
          if (reloadSaved) {
            reloadSaved = false;
            updateFavorites(() -> {});
          } else refresh();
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

  // Called on the file worker, including when the sidebar is hidden so files are pruned.
  private void loadDownloads() {
    try {
      boolean removed = favorites != null && favorites.prune(System.currentTimeMillis());
      List<DownloadedReplays.Entry> loaded = downloads.load();
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        cached = loaded;
        if (removed && !busy) updateFavorites(() -> {});
        else {
          if (removed) reloadSaved = true;
          refresh();
        }
      });
    } catch (IOException | UncheckedIOException e) {
      LOG.debug("Could not list downloaded replays", e);
    }
  }

  private void openDownloaded(DownloadedReplays.Entry entry, boolean save) {
    if (busy || closed) return;
    if (replays.lowOnMemory()) {
      message = "Low memory. Try again shortly.";
      refresh();
      return;
    }
    busy = true;
    refresh();
    long session = replays.session();
    files.execute(() -> {
      RecentDeaths.Death opened = null;
      try {
        opened = downloads.open(entry.id, null);
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not open downloaded replay", e);
      }
      RecentDeaths.Death death = opened;
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        busy = false;
        if (death == null) message = "Downloaded replay expired or unavailable";
        else if (session == replays.session()) {
          if (save) updateFavorites(() -> favorites.save(death));
          else play.accept(death);
        }
        if (reloadSaved && !busy) {
          reloadSaved = false;
          updateFavorites(() -> {});
        }
        refresh();
      });
      if (death == null) loadDownloads();
    });
    refresh();
  }

  void received(RecentDeaths.Death entry) {
    if (closed || !entry.fromRelay) return;
    files.execute(() -> {
      try {
        var stored = downloads.save(entry);
        if (stored != null) SwingUtilities.invokeLater(() -> {
          if (closed) return;
          var updated = new java.util.ArrayList<DownloadedReplays.Entry>(cached.size()+1);
          updated.add(stored);
          for (var item : cached) if (!item.id.equals(stored.id)) updated.add(item);
          cached = updated;
          if (refreshTimer.isRunning()) refresh();
        });
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not save an incoming replay",e);
        SwingUtilities.invokeLater(() -> {
          if (!closed) { message = "Could not cache this replay"; refresh(); }
        });
      }
    });
    if (archiveView.isSelected() && refreshTimer.isRunning() && onFirstPage && !archiveLoading) loadArchive(null);
  }

  void refreshArchive() {
    if (!closed && refreshTimer.isRunning() && archiveView.isSelected()) loadArchive(null);
  }

  private ReplayArchiveClient.Order archiveSort() {
    return (ReplayArchiveClient.Order) archiveOrder.getSelectedItem();
  }

  private void loadArchive(ReplayArchiveClient.Entry before) {
    onFirstPage = before == null;
    ReplayArchiveClient connection = replays.archive();
    archiveConnection = connection;
    long request = ++archiveRequest;
    archiveEntries = List.of();
    nextArchivePage = null;
    message = null;
    archiveLoading = connection != null;
    archiveStatus = connection == null ? "No recent downloads" : "Loading shared replays…";
    refresh();
    if (connection == null) return;
    connection.page(archiveSort(), before).thenCompose(page -> {
      List<CompletableFuture<Boolean>> matches = new java.util.ArrayList<>(page.size());
      for (ReplayArchiveClient.Entry entry : page) matches.add(archiveFilter.apply(entry));
      return CompletableFuture.allOf(matches.toArray(new CompletableFuture<?>[0])).thenApply(done -> {
        List<ReplayArchiveClient.Entry> entries = new java.util.ArrayList<>(page.size());
        for (int i = 0; i < page.size(); i++) {
          if (matches.get(i).join()) entries.add(page.get(i));
        }
        ReplayArchiveClient.Entry next =
            page.size() == ReplayArchiveClient.PAGE_SIZE ? page.get(page.size() - 1) : null;
        return new ArchivePage(entries, next);
      });
    }).whenComplete((page, error) -> SwingUtilities.invokeLater(() -> {
      if (!currentArchive(request, connection)) return;
      archiveLoading = false;
      if (error == null) {
        archiveEntries = page.entries;
        nextArchivePage = page.next;
      }
      archiveStatus = error == null ? "No matching shared replays" : "History unavailable";
      refresh();
    }));
  }

  private boolean currentArchive(long request, ReplayArchiveClient connection) {
    return !closed && archiveView.isSelected() && request == archiveRequest && connection == replays.archive();
  }

  private void openArchive(ReplayArchiveClient.Entry entry, boolean save) {
    if (archiveLoading || busy) return;
    FavoriteReplays.Entry favorite = saved.get(entry.favoriteId());
    if (favorite != null) {
      if (save) toggleFavorite(favorite);
      else playFavorite.accept(favorite);
      return;
    }
    ReplayArchiveClient connection = replays.archive();
    if (connection == null || connection != archiveConnection) return;
    long request = ++archiveRequest;
    archiveLoading = true;
    message = "Opening replay…";
    refresh();
    long session = replays.session();
    if (replays.lowOnMemory()) {
      archiveLoading = false;
      message = "Low memory. Try again shortly.";
      refresh();
      return;
    }
    downloads.getOrDownload(entry, files, () -> connection.download(entry, replays::lowOnMemory))
        .whenComplete((death, error) -> SwingUtilities.invokeLater(() -> {
      if (!currentArchive(request, connection)) return;
      archiveLoading = false;
      if (session != replays.session()) {
        message = null;
        refresh();
        return;
      }
      boolean lowMemory = error instanceof ReplayArchiveClient.LowMemoryException
          || error != null && error.getCause() instanceof ReplayArchiveClient.LowMemoryException;
      message = lowMemory ? "Low memory. Try again shortly." : error == null ? null : "Replay unavailable";
      if (error == null) {
        files.execute(this::loadDownloads);
        if (save) updateFavorites(() -> favorites.save(death));
        else play.accept(death);
      }
      refresh();
    }));
  }

  private static final class ArchivePage {
    final List<ReplayArchiveClient.Entry> entries;
    final ReplayArchiveClient.Entry next;

    ArchivePage(List<ReplayArchiveClient.Entry> entries, ReplayArchiveClient.Entry next) {
      this.entries = entries;
      this.next = next;
    }
  }

  void ownDeathSaved(FavoriteReplays.Entry entry) {
    if (closed) return;
    if (busy) {
      reloadSaved = true;
      return;
    }
    if (saved.replace(entry.id, entry) == null) {
      var previous = new LinkedHashMap<>(saved);
      saved.clear();
      saved.put(entry.id, entry);
      saved.putAll(previous);
    }
    if (!archiveView.isSelected()) refresh();
  }

  static String shareWarning(FavoriteReplays.Entry entry, boolean sharingEnabled) {
    String when = REPLAY_TIME.format(Instant.ofEpochMilli(entry.receivedAt).atZone(ZoneId.systemDefault()));
    String subject = entry.pk ? entry.ownerName + "’s PK of " + entry.displayName : entry.displayName + "’s death";
    String names = entry.pk ? "both character names" : "your name";
    return "Share " + subject + " from " + when + "?\n\n"
        + "Our server will receive your character name and can link it to your IP address.\n"
        + "Other plugin users can see " + names + ", combat levels, location,\n"
        + "your game mode, changing skill levels, inventory and equipped items (including quantities) if recorded,\n"
        + "visible ground items and amounts, recorded total level, boss KC and rank if available, and up to 14 seconds of gameplay.\n"
        + (sharingEnabled && !entry.pk ? "Your bank estimate is included if recorded." : "Your bank value is excluded.")
        + "\n\nThe replay and recorded player names may be visible to all viewers for up to 7 days. Viewers can keep a starred copy."
        + (sharingEnabled ? "" : "\nViewer only stays on. Future replays will not be shared automatically.");
  }

  static String unstarWarning(FavoriteReplays.Entry entry, long now) {
    String subject = entry.displayName == null ? "this replay" : entry.displayName + (entry.pk ? " · PK" : "");
    String when = entry.expired(now)
        ? "This replay is at least 7 days old. Removing the star will delete your local copy now."
        : "Your local copy will be deleted when this replay is 7 days old.";
    return "Remove " + subject + " from favorites?\n\n" + when;
  }

  private void toggleFavorite(FavoriteReplays.Entry entry) {
    if (busy || closed || replays.sharing(entry.id)) return;
    boolean keep = !entry.starred;
    if (!keep) {
      String[] choices = {"Keep favorite", "Remove star"};
      int answer = JOptionPane.showOptionDialog(this, unstarWarning(entry, System.currentTimeMillis()),
          "Remove favorite?", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[0]);
      if (answer != 1 || closed || saved.get(entry.id) != entry || replays.sharing(entry.id)) return;
    }
    updateFavorites(() -> favorites.setStarred(entry, keep, System.currentTimeMillis()));
  }

  private void askToShare(FavoriteReplays.Entry entry) {
    ReplayEngine.SavedShare offer = replays.offerShare(entry);
    if (closed || busy || offer == null) return;
    String[] choices = {entry.delivery == RecentDeaths.Delivery.FAILED ? "Try again" : "Share this replay", "Cancel"};
    int answer = JOptionPane.showOptionDialog(this, shareWarning(entry, offer.sharingEnabled), "Share this replay?",
        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
    offer.answer(answer == 0 && !closed && saved.get(entry.id) == entry);
    if (!closed) refresh();
  }

  void deliveryChanged(RecentDeaths.Death entry) {
    if (closed) return;
    if (isShowing() && !archiveView.isSelected()) refresh();
    // A star click and an upload response can race. Serialize both on the same file worker.
    if (!busy && !saved.containsKey(entry.id)) return;
    files.execute(() -> {
      try {
        FavoriteReplays.Entry updated = favorites.updateDelivery(entry);
        if (updated != null) SwingUtilities.invokeLater(() -> {
          if (!closed) saved.replace(updated.id, updated);
        });
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not update a saved replay status", e);
      }
    });
  }

  private void updateUploads() {
    String mode = replays.uploadMode();
    uploads.setText("Uploads · " + mode);
    uploads.setToolTipText("Sharing on".equals(mode) ? "Eligible hardcore deaths and HCW kills can be shared. Demos stay local."
        : "Viewer only".equals(mode) ? "Your hardcore deaths and HCW kills are saved locally. Share requires confirmation."
        : "Your hardcore deaths stay on this device until you remove the star. No uploads.");
  }

  private void refresh() {
    updateUploads();
    boolean chooseMode = modeChoices != null && archiveView.isSelected() && replays.archive() == null;
    if (modeChoices != null) modeChoices.setVisible(chooseMode);
    uploads.setVisible(!chooseMode);
    archiveControls.setVisible(archiveView.isSelected() && !chooseMode);
    archiveOrder.setVisible(archiveView.isSelected() && !chooseMode);
    hideDemos.setVisible(localView.isSelected());
    demosPanel.setVisible(localView.isSelected() && !hideDemos.isSelected());
    preview.setVisible(localView.isSelected());
    moreLocal.setVisible(false);
    if (archiveView.isSelected()) {
      if (archiveConnection != replays.archive()) {
        loadArchive(null);
        return;
      }
      refreshArchiveRows();
      return;
    }
    long session = replays.session();
    List<RecentDeaths.Death> recent = replays.visibleDeaths();
    long wallTime = System.currentTimeMillis();
    List<DownloadedReplays.Entry> local = cached.stream()
        .filter(entry -> entry.available(wallTime) && !saved.containsKey(entry.id) && replays.inbox.allowed(entry.kind,entry.total,entry.player))
        .collect(java.util.stream.Collectors.toList());
    var ids = new java.util.LinkedHashSet<UUID>();
    for (FavoriteReplays.Entry entry : saved.values()) if (entry.starred) ids.add(entry.id);
    for (RecentDeaths.Death death : recent) ids.add(death.id);
    ids.addAll(saved.keySet());
    for (DownloadedReplays.Entry entry : local) ids.add(entry.id);
    moreLocal.setVisible(ids.size() > localLimit);
    showRows(ids.stream().limit(localLimit).collect(java.util.stream.Collectors.toList()));
    for (FavoriteReplays.Entry entry : saved.values()) {
      ReplayRow row = rows.get(entry.id);
      if (row == null) continue;
      row.showReplay(entry.id, entry.displayName == null ? "Saved replay" : entry.displayName,
          entry.pk, entry.receivedAt, null, () -> playFavorite.accept(entry),
          () -> toggleFavorite(entry));
      if (entry.delivery != null) row.showDelivery(entry.receivedAt, entry.delivery);
      if (replays.sharing(entry.id)) {
        row.showDelivery(entry.receivedAt, RecentDeaths.Delivery.SENDING);
        row.starButton.setEnabled(false);
      } else if (!busy && replays.canShare(entry)) {
        row.allowShare(entry.delivery == RecentDeaths.Delivery.FAILED, () -> askToShare(entry));
      }
    }
    for (DownloadedReplays.Entry entry : local) {
      ReplayRow row = rows.get(entry.id);
      if (row == null) continue;
      row.showReplay(entry.id, entry.player, entry.pk, entry.receivedAt, "Downloaded",
          () -> openDownloaded(entry, false), () -> openDownloaded(entry, true));
      row.playButton.setEnabled(!busy);
    }
    for (RecentDeaths.Death death : recent) {
      if (rows.containsKey(death.id) && !saved.containsKey(death.id) && local.stream().noneMatch(entry -> entry.id.equals(death.id)))
        rows.get(death.id).showReplay(death.id, death.displayName, death.pk, death.receivedAt, death.kind == ReplayDetails.HCW ? null : ReplayDetails.label(death.kind),
            () -> { if (session == replays.session()) play.accept(death); },
            () -> { if (session == replays.session()) updateFavorites(() -> favorites.save(death)); });
    }
    for (RecentDeaths.Death death : recent) {
      if (rows.containsKey(death.id) && death.delivery != null && !replays.sharing(death.id)) {
        ReplayRow row = rows.get(death.id);
        row.showDelivery(death.receivedAt, death.delivery);
        if ((!saved.containsKey(death.id) || death.ownTotal < 0) && replays.canRetry(death))
          row.allowRetry(() -> replays.retry(death.id));
      }
    }
    status.setText(message != null ? message : ids.isEmpty() ? "No deaths yet" : " ");
  }

  private void refreshArchiveRows() {
    long now = System.currentTimeMillis();
    if (!archiveLoading && (archiveConnection == null || "History unavailable".equals(archiveStatus))) {
      List<DownloadedReplays.Entry> offline = cached.stream()
          .filter(e -> e.available(now) && replays.inbox.allowed(e.kind,e.total,e.player))
          .limit(ReplayArchiveClient.PAGE_SIZE).collect(java.util.stream.Collectors.toList());
      showRows(offline.stream().map(e -> e.id).collect(java.util.stream.Collectors.toList()));
      for (var entry : offline) {
        var favorite = saved.get(entry.id);
        rows.get(entry.id).showReplay(entry.id, entry.player, entry.pk, entry.receivedAt, "Downloaded",
            () -> openDownloaded(entry,false),
            () -> { if (favorite != null) toggleFavorite(favorite); else openDownloaded(entry,true); });
      }
      archiveOrder.setEnabled(false);
      refreshHistory.setEnabled(archiveConnection != null);
      olderHistory.setEnabled(false);
      String empty = modeChoices != null && archiveConnection == null ? " " : archiveStatus;
      String local = archiveConnection == null ? "Saved on this device" : "History unavailable · local copies";
      status.setText(message != null ? message : offline.isEmpty() ? empty : local);
      return;
    }
    List<ReplayArchiveClient.Entry> current = archiveEntries.stream().filter(entry -> entry.expiresAt() > now)
        .collect(java.util.stream.Collectors.toList());
    showRows(current.stream().map(ReplayArchiveClient.Entry::favoriteId)
        .collect(java.util.stream.Collectors.toList()));
    for (ReplayArchiveClient.Entry entry : current) {
      UUID id = entry.favoriteId();
      rows.get(id).showReplay(id, entry.player, entry.pk, entry.at, archiveDetail(entry),
          () -> openArchive(entry, false), () -> openArchive(entry, true));
    }
    archiveOrder.setEnabled(archiveConnection != null);
    refreshHistory.setEnabled(!archiveLoading && archiveConnection != null);
    olderHistory.setEnabled(!archiveLoading && nextArchivePage != null);
    status.setText(message != null ? message : archiveLoading || current.isEmpty() ? archiveStatus : " ");
  }

  private String archiveDetail(ReplayArchiveClient.Entry entry) {
    switch (archiveSort()) {
      case TOTAL: return entry.total == 0 ? "Total unknown" : "Total " + entry.total;
      case BANK: return entry.bank < 0 ? "Bank unknown" : NumberFormat.getIntegerInstance().format(entry.bank) + " gp";
      default: return entry.kind == ReplayDetails.HCW ? null : ReplayDetails.label(entry.kind);
    }
  }

  private void showRows(List<UUID> current) {
    if (current.equals(displayed)) return;
    rowsPanel.removeAll();
    rows.keySet().retainAll(current);
    for (UUID id : current) rowsPanel.add(rows.computeIfAbsent(id, key -> new ReplayRow(true)));
    displayed = current;
    rowsPanel.revalidate();
    rowsPanel.repaint();
  }

  private final class ReplayRow extends JPanel {
    private final JLabel name = new JLabel();
    private final JLabel time = new JLabel();
    private final JButton playButton = new JButton("Play");
    private final JButton starButton = new JButton("☆");
    private final JButton uploadButton = new JButton();
    private Runnable uploadAction;
    private final DateTimeFormatter shortTime = DateTimeFormatter.ofPattern("HH:mm");
    private Runnable playReplay;
    private Runnable saveReplay;

    ReplayRow(boolean canSave) {
      super(new BorderLayout(6, 0));
      setBackground(ColorScheme.DARKER_GRAY_COLOR);
      setBorder(BorderFactory.createCompoundBorder(
          BorderFactory.createMatteBorder(0, 0, 1, 0, ColorScheme.DARK_GRAY_COLOR),
          BorderFactory.createEmptyBorder(5, 5, 5, 5)));
      JPanel details = new JPanel(new GridLayout(canSave ? 2 : 1, 1));
      details.setOpaque(false);
      name.putClientProperty("html.disable", Boolean.TRUE);
      time.setForeground(Color.LIGHT_GRAY);
      details.add(name);
      if (canSave) details.add(time);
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
      if (canSave) actions.add(starButton, BorderLayout.EAST);
      add(actions, BorderLayout.EAST);
      uploadButton.setMargin(new Insets(1, 4, 1, 4));
      uploadButton.setVisible(false);
      uploadButton.addActionListener(event -> {
        uploadButton.setEnabled(false);
        if (uploadAction != null) uploadAction.run();
      });
      add(uploadButton, BorderLayout.SOUTH);
      playButton.addActionListener(event -> {
        message = null;
        refresh();
        playReplay.run();
      });
      if (canSave) starButton.addActionListener(event -> saveReplay.run());
    }

    void showTitle(String title, Runnable play) {
      playReplay = play;
      name.setText(title);
      name.setToolTipText(title);
      playButton.getAccessibleContext().setAccessibleName("Play " + title);
    }

    void showDelivery(long at, RecentDeaths.Delivery delivery) {
      var date = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault());
      time.setToolTipText(REPLAY_TIME.format(date) + " · " + delivery.label);
      time.setText(shortTime.format(date) + " · " + delivery.label);
      time.setForeground(delivery == RecentDeaths.Delivery.FAILED ? new Color(0xff947f)
          : delivery == RecentDeaths.Delivery.SENT ? new Color(0x9bd59c) : Color.LIGHT_GRAY);
    }

    void allowShare(boolean failed, Runnable action) {
      enableUpload(failed ? "Try again" : "Share", "Review what will be shared before uploading this replay", action);
    }

    void allowRetry(Runnable action) {
      enableUpload("Try again", "Retry this upload", action);
    }

    private void enableUpload(String title, String hint, Runnable action) {
      uploadButton.setText(title);
      uploadButton.setToolTipText(hint);
      uploadAction = action;
      uploadButton.setEnabled(true);
      uploadButton.setVisible(true);
    }

    void showReplay(UUID id, String player, boolean pk, long at, String detail, Runnable play, Runnable save) {
      uploadButton.setVisible(false);
      uploadAction = null;
      time.setForeground(Color.LIGHT_GRAY);
      saveReplay = save;
      boolean favorite = saved.containsKey(id) && saved.get(id).starred;
      String title = player + (pk ? " · PK" : "");
      showTitle(title, play);
      String timestamp = REPLAY_TIME.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
      time.setText(detail == null ? timestamp : detail);
      time.setToolTipText(detail == null ? timestamp : detail + " · " + timestamp);
      // Both archive and offline handlers reject clicks while the favorites index loads.
      playButton.setEnabled(!archiveView.isSelected() || (!archiveLoading && !busy));
      starButton.setEnabled(!busy && (!archiveView.isSelected() || !archiveLoading));
      starButton.setText(favorite ? "★" : "☆");
      starButton.setForeground(favorite ? Color.ORANGE : Color.LIGHT_GRAY);
      String action = favorite ? (saved.get(id).fromRelay ? "Remove permanent copy" : "Remove saved replay")
          : "Save replay permanently";
      starButton.setToolTipText(action);
      starButton.getAccessibleContext().setAccessibleName(action + " for " + title);
    }
  }
}
