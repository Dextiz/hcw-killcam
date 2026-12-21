package se.sandr.killcam;

import java.awt.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;
import se.sandr.killcam.ReplayArchiveClient.Entry;
import se.sandr.killcam.ReplayArchiveClient.Order;
import static java.awt.BorderLayout.*;
import static java.util.stream.Collectors.toList;
import static javax.swing.Box.createVerticalStrut;
import static javax.swing.SwingUtilities.invokeLater;
import static se.sandr.killcam.ReplayArchiveClient.PAGE_SIZE;

@Slf4j
final class ReplayHistoryPanel extends PluginPanel {
  private static final String LOW_MEMORY = "Low memory. Try again shortly.";
  private static final DateTimeFormatter SHORT_TIME = DateTimeFormatter.ofPattern("HH:mm");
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
  private final Consumer<Death> play;
  private final Consumer<FavoriteReplays.Entry> playFavorite;
  private final Function<Entry, CompletableFuture<Boolean>> archiveFilter;
  private final JToggleButton archiveView = new JToggleButton("Recent Deaths");
  private final JToggleButton localView = new JToggleButton("Local Deaths", true);
  final JPanel preview = transparent(new BorderLayout());
  private JPanel modeChoices;
  private final JButton moreLocal = new JButton("Show more");
  private int localLimit = PAGE_SIZE;
  private boolean onFirstPage = true;
  private final JComboBox<Order> archiveOrder = new JComboBox<>(Order.values());
  private final JPanel archiveControls = transparent(new GridLayout(1, 2, 4, 0));
  private final JButton refreshHistory = new JButton("Refresh");
  private final JButton olderHistory = new JButton("Next page");
  private List<Entry> archiveEntries = List.of();
  private ReplayArchiveClient archiveConnection;
  private Entry nextArchivePage;
  private long archiveRequest;
  private boolean archiveLoading;
  private enum ArchiveStatus {
    OFFLINE("No recent downloads"), LOADING("Loading shared replays…"),
    EMPTY("No matching shared replays"), FAILED("History unavailable");

    final String label;
    ArchiveStatus(String label) { this.label = label; }
  }

  private ArchiveStatus archiveStatus = ArchiveStatus.OFFLINE;
  private final BooleanSupplier demosHidden;
  private final JCheckBox hideDemos = new JCheckBox("Hide demos");
  private final JPanel demosPanel = column();
  private final JPanel cards = column();
  private final JPanel rowsPanel = column();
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
      Function<Entry, CompletableFuture<Boolean>> archiveFilter,
      Consumer<Death> play, Consumer<FavoriteReplays.Entry> playFavorite, Consumer<ReplayDemo> playDemo,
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

    JPanel header = transparent(new BorderLayout(0, 6));
    JPanel heading = transparent(new BorderLayout(4, 0));
    heading.add(new JLabel("Death replays"), WEST);
    hideDemos.setOpaque(false);
    hideDemos.addActionListener(event -> {
      boolean hidden = hideDemos.isSelected();
      demosPanel.setVisible(!hidden && !archiveView.isSelected());
      setDemosHidden.accept(hidden);
    });
    heading.add(hideDemos, EAST);
    header.add(heading, NORTH);
    var tabs = new ButtonGroup();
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
      localLimit = PAGE_SIZE;
      archiveRequest++;
      archiveLoading = false;
      archiveEntries = List.of();
      refresh();
    });
    JPanel navigation = transparent(new BorderLayout(0, 5));
    uploads.setForeground(new Color(0xe8b863));
    uploads.setHorizontalAlignment(JLabel.CENTER);
    navigation.add(uploads, NORTH);
    navigation.add(tabBar, CENTER);
    header.add(navigation, CENTER);
    updateUploads();
    archiveOrder.getAccessibleContext().setAccessibleName("Sort shared replays");
    archiveOrder.setVisible(false);
    archiveOrder.addActionListener(event -> {
      if (archiveView.isSelected()) loadArchive(null);
    });
    header.add(archiveOrder, SOUTH);
    add(header, NORTH);
    JPanel list = new JPanel(new BorderLayout());
    list.setBackground(ColorScheme.DARKER_GRAY_COLOR);
    for (ReplayDemo demo : ReplayDemo.values()) {
      ReplayRow row = new ReplayRow(false);
      row.showTitle(demo.displayName, () -> playDemo.accept(demo));
      demosPanel.add(row);
    }
    updateDemoVisibility();
    cards.add(demosPanel);
    cards.add(rowsPanel);
    moreLocal.setAlignmentX(Component.CENTER_ALIGNMENT);
    moreLocal.addActionListener(e -> { localLimit += PAGE_SIZE; refresh(); });
    moreLocal.setVisible(false);
    cards.add(moreLocal);
    cards.add(preview);
    list.add(cards, NORTH);
    JScrollPane scroller = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroller.setBorder(BorderFactory.createEmptyBorder());
    scroller.getVerticalScrollBar().setUnitIncrement(32);
    add(scroller, CENTER);
    archiveControls.add(refreshHistory);
    archiveControls.add(olderHistory);
    refreshHistory.addActionListener(event -> loadArchive(null));
    olderHistory.addActionListener(event -> loadArchive(nextArchivePage));
    archiveControls.setVisible(false);
    JPanel footer = transparent(new BorderLayout(0, 6));
    footer.add(archiveControls, NORTH);
    footer.add(status, SOUTH);
    add(footer, SOUTH);
    files.scheduleWithFixedDelay(this::loadDownloads, 0, 1, TimeUnit.MINUTES);
  }

  private static JPanel transparent(LayoutManager layout) {
    JPanel panel = new JPanel(layout);
    panel.setOpaque(false);
    return panel;
  }

  static JPanel column() {
    JPanel panel = transparent(null);
    panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
    return panel;
  }

  // Only live builds can offer an online mode. The local tab and cached downloads stay usable.
  void offerModes(Runnable share, Runnable view) {
    if (closed || modeChoices != null) return;
    modeChoices = column();
    modeChoices.setBorder(BorderFactory.createEmptyBorder(15, 8, 14, 8));
    modeChoices.add(hint("Sharing and viewing are off", new Color(0xe8b863)));
    modeChoices.add(createVerticalStrut(5));
    modeChoices.add(hint("Choose how to watch replays.", Color.WHITE));
    addMode("Accept sharing", "Share replays and HCW notices.", SharingNotice.Style.SHARE, share);
    addMode("Viewer only", "Watch without auto-sharing.", SharingNotice.Style.VIEWER, view);
    modeChoices.add(createVerticalStrut(15));
    modeChoices.add(hint("Both connect to our server,", Color.LIGHT_GRAY));
    modeChoices.add(hint("which sees your IP address.", Color.LIGHT_GRAY));
    modeChoices.setVisible(false);
    cards.add(modeChoices, 0);
    refresh();
  }

  static JLabel hint(String text, Color color) {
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
    modeChoices.add(createVerticalStrut(13));
    modeChoices.add(button);
    modeChoices.add(createVerticalStrut(3));
    modeChoices.add(hint(detail, Color.LIGHT_GRAY));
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
    if (onOpen != null) invokeLater(() -> {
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

  private void refreshAfterFileChange() {
    if (reloadSaved && !busy) updateFavorites(() -> {});
    else refresh();
  }

  private void updateFavorites(FileChange change) {
    if (busy || closed) return;
    busy = true;
    if (!reloadSaved) message = null;
    reloadSaved = false;
    refresh();
    files.execute(() -> {
      try {
        change.run();
        List<FavoriteReplays.Entry> loaded = favorites.load();
        invokeLater(() -> {
          if (closed) return;
          saved.clear();
          for (FavoriteReplays.Entry entry : loaded) saved.put(entry.id, entry);
          busy = false;
          refreshAfterFileChange();
        });
      } catch (IOException | UncheckedIOException e) {
        log.debug("Could not update saved HCW replays", e);
        invokeLater(() -> {
          if (closed) return;
          busy = false;
          message = "Could not update saved replays";
          refreshAfterFileChange();
        });
      }
    });
  }

  // Called on the file worker, including when the sidebar is hidden so files are pruned.
  private void loadDownloads() {
    try {
      boolean removed = favorites != null && favorites.prune(System.currentTimeMillis());
      List<DownloadedReplays.Entry> loaded = downloads.load();
      invokeLater(() -> {
        if (closed) return;
        cached = loaded;
        if (removed && !busy) updateFavorites(() -> {});
        else {
          if (removed) reloadSaved = true;
          refresh();
        }
      });
    } catch (IOException | UncheckedIOException e) {
      log.debug("Could not list downloaded replays", e);
    }
  }

  private void playOrSave(Death death, boolean save) {
    if (save) updateFavorites(() -> favorites.save(death));
    else play.accept(death);
  }

  private void openDownloaded(DownloadedReplays.Entry entry, boolean save) {
    if (busy || closed) return;
    if (replays.lowOnMemory()) {
      message = LOW_MEMORY;
      refresh();
      return;
    }
    busy = true;
    refresh();
    long session = replays.session();
    files.execute(() -> {
      Death opened = null;
      try {
        opened = downloads.open(entry);
      } catch (IOException | UncheckedIOException e) {
        log.debug("Could not open downloaded replay", e);
      }
      Death death = opened;
      invokeLater(() -> {
        if (closed) return;
        busy = false;
        if (death == null) message = "Downloaded replay expired or unavailable";
        else if (session == replays.session()) playOrSave(death, save);
        refreshAfterFileChange();
      });
      if (death == null) loadDownloads();
    });
  }

  void received(Death entry) {
    if (closed || !entry.fromRelay) return;
    files.execute(() -> {
      try {
        var stored = downloads.save(entry);
        if (stored != null) invokeLater(() -> {
          if (closed) return;
          var updated = new ArrayList<DownloadedReplays.Entry>(cached.size()+1);
          updated.add(stored);
          for (var item : cached) if (!item.id.equals(stored.id)) updated.add(item);
          cached = updated;
          if (refreshTimer.isRunning()) refresh();
        });
      } catch (IOException | UncheckedIOException e) {
        log.debug("Could not save an incoming replay",e);
        invokeLater(() -> {
          if (!closed) { message = "Could not cache this replay"; refresh(); }
        });
      }
    });
    if (onFirstPage && !archiveLoading) refreshArchive();
  }

  void refreshArchive() {
    if (!closed && refreshTimer.isRunning() && archiveView.isSelected()) loadArchive(null);
  }

  private Order archiveSort() {
    return (Order) archiveOrder.getSelectedItem();
  }

  private void loadArchive(Entry before) {
    onFirstPage = before == null;
    ReplayArchiveClient connection = replays.archive();
    archiveConnection = connection;
    long request = ++archiveRequest;
    archiveEntries = List.of();
    nextArchivePage = null;
    message = null;
    archiveLoading = connection != null;
    archiveStatus = connection == null ? ArchiveStatus.OFFLINE : ArchiveStatus.LOADING;
    refresh();
    if (connection == null) return;
    connection.page(archiveSort(), before).thenCompose(page -> {
      List<CompletableFuture<Boolean>> matches = new ArrayList<>(page.size());
      for (Entry entry : page) matches.add(archiveFilter.apply(entry));
      return CompletableFuture.allOf(matches.toArray(new CompletableFuture<?>[0])).thenApply(done -> {
        List<Entry> entries = new ArrayList<>(page.size());
        for (int i = 0; i < page.size(); i++) {
          if (matches.get(i).join()) entries.add(page.get(i));
        }
        Entry next =
            page.size() == PAGE_SIZE ? page.get(page.size() - 1) : null;
        return new ArchivePage(entries, next);
      });
    }).whenComplete((page, error) -> invokeLater(() -> {
      if (!currentArchive(request, connection)) return;
      archiveLoading = false;
      if (error == null) {
        archiveEntries = page.entries;
        nextArchivePage = page.next;
      }
      archiveStatus = error == null ? ArchiveStatus.EMPTY : ArchiveStatus.FAILED;
      refresh();
    }));
  }

  private boolean currentArchive(long request, ReplayArchiveClient connection) {
    return !closed && archiveView.isSelected() && request == archiveRequest && connection == replays.archive();
  }

  private void openArchive(Entry entry, boolean save) {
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
      message = LOW_MEMORY;
      refresh();
      return;
    }
    downloads.getOrDownload(entry, files, () -> connection.download(entry, replays::lowOnMemory))
        .whenComplete((death, error) -> invokeLater(() -> {
      if (!currentArchive(request, connection)) return;
      archiveLoading = false;
      if (session != replays.session()) {
        message = null;
        refresh();
        return;
      }
      boolean lowMemory = error instanceof ReplayArchiveClient.LowMemoryException
          || error != null && error.getCause() instanceof ReplayArchiveClient.LowMemoryException;
      message = lowMemory ? LOW_MEMORY : error == null ? null : "Replay unavailable";
      if (error == null) {
        files.execute(this::loadDownloads);
        playOrSave(death, save);
      }
      refresh();
    }));
  }

  @RequiredArgsConstructor
  private static final class ArchivePage {
    final List<Entry> entries;
    final Entry next;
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
    return "Share " + subject + " from " + when + "?\n\n"
        + "Our server will receive your character name and can link it to your IP address.\n"
        + "Other plugin users may see your name and the names of other combat participants,\n"
        + "combat levels, location, your game mode, changing skill levels,\n"
        + "inventory and equipped items (including quantities) if recorded,\n"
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
    String[] choices = {entry.delivery == Delivery.FAILED ? "Try again" : "Share this replay", "Cancel"};
    int answer = JOptionPane.showOptionDialog(this, shareWarning(entry, offer.sharingEnabled), "Share this replay?",
        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
    offer.answer(answer == 0 && !closed && saved.get(entry.id) == entry);
    if (!closed) refresh();
  }

  void deliveryChanged(Death entry) {
    if (closed) return;
    if (isShowing() && !archiveView.isSelected()) refresh();
    // A star click and an upload response can race. Serialize both on the same file worker.
    if (!busy && !saved.containsKey(entry.id)) return;
    files.execute(() -> {
      try {
        FavoriteReplays.Entry updated = favorites.updateDelivery(entry);
        if (updated != null) invokeLater(() -> {
          if (!closed) saved.replace(updated.id, updated);
        });
      } catch (IOException | UncheckedIOException e) {
        log.debug("Could not update a saved replay status", e);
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
    boolean archive = archiveView.isSelected();
    boolean chooseMode = modeChoices != null && archive && replays.archive() == null;
    if (modeChoices != null) modeChoices.setVisible(chooseMode);
    uploads.setVisible(!chooseMode);
    archiveControls.setVisible(archive && !chooseMode);
    archiveOrder.setVisible(archive && !chooseMode);
    hideDemos.setVisible(localView.isSelected());
    demosPanel.setVisible(localView.isSelected() && !hideDemos.isSelected());
    preview.setVisible(localView.isSelected());
    if (archive) {
      moreLocal.setVisible(false);
      if (archiveConnection != replays.archive()) {
        loadArchive(null);
        return;
      }
      refreshArchiveRows();
      return;
    }
    long session = replays.session();
    List<Death> recent = replays.visibleDeaths();
    long wallTime = System.currentTimeMillis();
    var local = new LinkedHashMap<UUID, DownloadedReplays.Entry>();
    for (var entry : cached) {
      if (entry.available(wallTime) && !saved.containsKey(entry.id)
          && replays.inbox.allowed(entry.kind, entry.total, entry.player)) local.put(entry.id, entry);
    }
    var ids = new LinkedHashSet<UUID>();
    for (FavoriteReplays.Entry entry : saved.values()) if (entry.starred) ids.add(entry.id);
    for (Death death : recent) ids.add(death.id);
    ids.addAll(saved.keySet());
    ids.addAll(local.keySet());
    moreLocal.setVisible(ids.size() > localLimit);
    showRows(ids.stream().limit(localLimit).collect(toList()));
    for (UUID id : displayed) {
      ReplayRow row = rows.get(id);
      var entry = saved.get(id);
      if (entry == null) {
        var download = local.get(id);
        if (download != null) {
          row.showDownload(download, null);
          row.playButton.setEnabled(!busy);
        }
        continue;
      }
      row.showReplay(entry.id, entry.displayName == null ? "Saved replay" : entry.displayName,
          entry.pk, entry.receivedAt, null, () -> playFavorite.accept(entry),
          () -> toggleFavorite(entry));
      if (entry.delivery != null) row.showDelivery(entry.receivedAt, entry.delivery);
      if (replays.sharing(entry.id)) {
        row.showDelivery(entry.receivedAt, Delivery.SENDING);
        row.starButton.setEnabled(false);
      } else if (!busy && replays.canShare(entry)) {
        row.allowShare(entry.delivery == Delivery.FAILED, () -> askToShare(entry));
      }
    }
    for (Death death : recent) {
      ReplayRow row = rows.get(death.id);
      if (row == null) continue;
      if (!saved.containsKey(death.id) && !local.containsKey(death.id))
        row.showReplay(death.id, death.displayName, death.pk, death.receivedAt, death.kind == ReplayDetails.HCW ? null : ReplayDetails.label(death.kind),
            () -> { if (session == replays.session()) play.accept(death); },
            () -> { if (session == replays.session()) updateFavorites(() -> favorites.save(death)); });
      if (death.delivery != null && !replays.sharing(death.id)) {
        row.showDelivery(death.receivedAt, death.delivery);
        if ((!saved.containsKey(death.id) || death.ownTotal < 0) && replays.canRetry(death))
          row.allowRetry(() -> replays.retry(death.id));
      }
    }
    status.setText(message != null ? message : ids.isEmpty() ? "No deaths yet" : " ");
  }

  private void refreshArchiveRows() {
    long now = System.currentTimeMillis();
    if (!archiveLoading && (archiveConnection == null || archiveStatus == ArchiveStatus.FAILED)) {
      List<DownloadedReplays.Entry> offline = cached.stream()
          .filter(e -> e.available(now) && replays.inbox.allowed(e.kind,e.total,e.player))
          .limit(PAGE_SIZE).collect(toList());
      showRows(offline.stream().map(e -> e.id).collect(toList()));
      for (var entry : offline) rows.get(entry.id).showDownload(entry, saved.get(entry.id));
      archiveOrder.setEnabled(false);
      refreshHistory.setEnabled(archiveConnection != null);
      olderHistory.setEnabled(false);
      String empty = modeChoices != null && archiveConnection == null ? " " : archiveStatus.label;
      String local = archiveConnection == null ? "Saved on this device" : "History unavailable · local copies";
      status.setText(message != null ? message : offline.isEmpty() ? empty : local);
      return;
    }
    List<Entry> current = archiveEntries.stream().filter(entry -> entry.expiresAt() > now)
        .collect(toList());
    showRows(current.stream().map(Entry::favoriteId)
        .collect(toList()));
    for (Entry entry : current) {
      UUID id = entry.favoriteId();
      rows.get(id).showReplay(id, entry.player, entry.pk, entry.at, archiveDetail(entry),
          () -> openArchive(entry, false), () -> openArchive(entry, true));
    }
    archiveOrder.setEnabled(archiveConnection != null);
    refreshHistory.setEnabled(!archiveLoading && archiveConnection != null);
    olderHistory.setEnabled(!archiveLoading && nextArchivePage != null);
    status.setText(message != null ? message : archiveLoading || current.isEmpty() ? archiveStatus.label : " ");
  }

  private String archiveDetail(Entry entry) {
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

  final class ReplayRow extends JPanel {
    private final JLabel name = new JLabel();
    private final JLabel time = new JLabel();
    private final JButton playButton = new JButton("Play");
    final JButton starButton = new JButton("☆");
    final JButton uploadButton = new JButton();
    private Runnable uploadAction;
    private Runnable playReplay;
    private Runnable saveReplay;

    ReplayRow(boolean canSave) {
      super(new BorderLayout(6, 0));
      setBackground(ColorScheme.DARKER_GRAY_COLOR);
      setBorder(BorderFactory.createCompoundBorder(
          BorderFactory.createMatteBorder(0, 0, 1, 0, ColorScheme.DARK_GRAY_COLOR),
          BorderFactory.createEmptyBorder(5, 5, 5, 5)));
      JPanel details = transparent(new GridLayout(canSave ? 2 : 1, 1));
      name.putClientProperty("html.disable", Boolean.TRUE);
      time.setForeground(Color.LIGHT_GRAY);
      details.add(name);
      if (canSave) details.add(time);
      add(details, CENTER);

      JPanel actions = transparent(new BorderLayout(4, 0));
      playButton.setIcon(PLAY_ICON);
      playButton.setIconTextGap(4);
      playButton.setBackground(new Color(0xe8b863));
      playButton.setForeground(new Color(0x23180d));
      playButton.setOpaque(true);
      Font buttonFont = playButton.getFont();
      playButton.setFont(buttonFont.deriveFont(Font.BOLD, buttonFont.getSize2D() + 1));
      playButton.setMargin(new Insets(4, 8, 4, 8));
      starButton.setMargin(new Insets(2, 4, 2, 4));
      actions.add(playButton, CENTER);
      if (canSave) actions.add(starButton, EAST);
      add(actions, EAST);
      uploadButton.setMargin(new Insets(1, 4, 1, 4));
      uploadButton.setVisible(false);
      uploadButton.addActionListener(event -> {
        uploadButton.setEnabled(false);
        if (uploadAction != null) uploadAction.run();
      });
      add(uploadButton, SOUTH);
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

    void showDelivery(long at, Delivery delivery) {
      var date = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault());
      time.setToolTipText(REPLAY_TIME.format(date) + " · " + delivery.label);
      time.setText(SHORT_TIME.format(date) + " · " + delivery.label);
      time.setForeground(delivery == Delivery.FAILED ? new Color(0xff947f)
          : delivery == Delivery.SENT ? new Color(0x9bd59c) : Color.LIGHT_GRAY);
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

    void showDownload(DownloadedReplays.Entry entry, FavoriteReplays.Entry favorite) {
      showReplay(entry.id, entry.player, entry.pk, entry.receivedAt, "Downloaded",
          () -> openDownloaded(entry, false),
          () -> { if (favorite != null) toggleFavorite(favorite); else openDownloaded(entry, true); });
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
