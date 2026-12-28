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
import javax.swing.plaf.basic.BasicGraphicsUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;
import se.sandr.killcam.ReplayArchiveClient.Entry;
import se.sandr.killcam.ReplayArchiveClient.Order;
import se.sandr.killcam.ReplayArchiveClient.Page;
import se.sandr.killcam.ReplayHistoryPages.Range;
import static java.awt.BorderLayout.*;
import static java.util.stream.Collectors.toList;
import static javax.swing.Box.createVerticalStrut;
import static javax.swing.SwingUtilities.invokeLater;
import static se.sandr.killcam.ReplayArchiveClient.PAGE_SIZE;

@Slf4j
final class ReplayHistoryPanel extends PluginPanel {
  private static final String LOW_MEMORY = "Low memory. Try again shortly.";
  private static final Color UNSEEN = new Color(0x443923);
  private static final Color GOLD = new Color(0xe8b863);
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
  private final Range localRange = new Range(), offlineRange = new Range(), results = new Range();
  private final ReplaySearchField search = new ReplaySearchField(this::searchChanged);
  private final Timer searchTimer = new Timer(300, event -> searchOlder());
  private final JScrollPane scroller;
  private String query = "";
  private boolean searchFailed, retrySearch, newArrivals;
  private final JComboBox<Order> archiveOrder = new JComboBox<>(Order.values());
  private final JPanel archiveControls = transparent(new GridLayout(1, 2, 4, 0));
  private final JButton refreshHistory = new JButton("Refresh");
  private final JButton newerHistory = new JButton("Prev page");
  private final JButton olderHistory = new JButton("Next page");
  private final JLabel pageNumber = new JLabel();
  private final ReplayHistoryPages pages = new ReplayHistoryPages();
  private ReplayArchiveClient archiveConnection;
  private long archiveRequest;
  private static final int FIRST_RETRY_MS = 1500;
  private Timer archiveRetry;
  private enum ArchiveWork { IDLE, PAGE, SEARCH, OPEN }
  private ArchiveWork archiveWork = ArchiveWork.IDLE;
  private boolean refreshPending;
  @RequiredArgsConstructor
  private enum ArchiveStatus {
    OFFLINE("No recent downloads"), LOADING("Loading shared replays…"),
    EMPTY("No matching shared replays"), FAILED("History unavailable");

    final String label;
  }

  private ArchiveStatus archiveStatus = ArchiveStatus.OFFLINE;
  private final BooleanSupplier demosHidden;
  private final JCheckBox hideDemos = new JCheckBox("Hide demos");
  private final JPanel demosPanel = column();
  private final JPanel cards = column();
  private final JPanel rowsPanel = column();
  private final JLabel uploads = new JLabel();
  private final JLabel status = new JLabel("No deaths yet");
  private boolean active;
  private final Timer expiry = new Timer(0, event -> refresh());
  private final Timer arrivals = new Timer(75, event -> {
    if (pages.first() && query.isEmpty()) refreshArchive();
    else newArrivals = true;
  });
  private final Deque<Runnable> updates = new ArrayDeque<>();
  private boolean refreshQueued;
  private final ScheduledExecutorService files = Executors.newSingleThreadScheduledExecutor(task -> {
    Thread thread = new Thread(task, "hcw-saved-replays");
    thread.setDaemon(true);
    return thread;
  });
  private List<DownloadedReplays.Entry> cached = List.of();
  private final Map<UUID, FavoriteReplays.Entry> saved = new LinkedHashMap<>();
  private final Map<UUID, ReplayRow> demos = new LinkedHashMap<>();
  private final Set<UUID> viewed = new LinkedHashSet<>();
  private CompletableFuture<Void> viewWrites = CompletableFuture.completedFuture(null);
  private boolean readingViewed, retryViewedSave;
  private Map<UUID, ReplayRow> rows = new LinkedHashMap<>();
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
    expiry.setRepeats(false);
    arrivals.setRepeats(false);
    searchTimer.setRepeats(false);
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
      setDemosHidden.accept(hidden);
      refresh();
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
    archiveView.addActionListener(event -> showArchive());
    localView.addActionListener(event -> {
      message = null;
      localRange.reset();
      results.reset();
      scrollTop();
      startArchive(ArchiveWork.IDLE);
      refresh();
    });
    JPanel navigation = transparent(new BorderLayout(0, 5));
    uploads.setForeground(GOLD);
    uploads.setHorizontalAlignment(JLabel.CENTER);
    navigation.add(uploads, NORTH);
    navigation.add(tabBar, CENTER);
    header.add(navigation, CENTER);
    updateUploads();
    archiveOrder.getAccessibleContext().setAccessibleName("Sort shared replays");
    archiveOrder.setVisible(false);
    archiveOrder.addActionListener(event -> {
      if (archiveView.isSelected()) {
        scrollTop();
        results.reset();
        loadArchive(null);
      }
    });
    JPanel filters = transparent(new BorderLayout(0, 5));
    filters.add(search, CENTER);
    JPanel sorting = transparent(new BorderLayout(4, 0));
    sorting.add(archiveOrder, CENTER);
    refreshHistory.setMargin(new Insets(3,5,3,5));
    sorting.add(refreshHistory, EAST);
    filters.add(sorting, SOUTH);
    header.add(filters, SOUTH);
    add(header, NORTH);
    JPanel list = new JPanel(new BorderLayout()) {
      @Override public Dimension getPreferredSize() {
        return new Dimension(0, super.getPreferredSize().height);
      }
    };
    list.setBackground(ColorScheme.DARKER_GRAY_COLOR);
    for (ReplayDemo demo : ReplayDemo.values()) {
      ReplayRow row = new ReplayRow(false);
      row.showTitle(demo.id(), demo.displayName, () -> playDemo.accept(demo));
      demos.put(demo.id(), row);
      demosPanel.add(row);
    }
    updateDemoVisibility();
    cards.add(demosPanel);
    cards.add(rowsPanel);
    moreLocal.setAlignmentX(Component.CENTER_ALIGNMENT);
    moreLocal.addActionListener(e -> {
      range().extend();
      refresh();
    });
    moreLocal.setVisible(false);
    cards.add(moreLocal);
    cards.add(preview);
    list.add(cards, NORTH);
    scroller = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroller.setBorder(BorderFactory.createEmptyBorder());
    scroller.getVerticalScrollBar().setUnitIncrement(32);
    add(scroller, CENTER);
    archiveControls.add(newerHistory);
    archiveControls.add(olderHistory);
    newerHistory.addActionListener(event -> navigate(false));
    olderHistory.addActionListener(event -> navigate(true));
    refreshHistory.addActionListener(event -> {
      if (archiveConnection == null) files.execute(this::loadDownloads);
      refreshArchive();
    });
    archiveControls.setVisible(false);
    JPanel footer = transparent(new BorderLayout(0, 6));
    footer.add(archiveControls, NORTH);
    JPanel summary = transparent(new BorderLayout(4, 0));
    summary.add(status, CENTER);
    summary.add(pageNumber, EAST);
    footer.add(summary, SOUTH);
    add(footer, SOUTH);
    loadViewed();
    files.scheduleWithFixedDelay(this::loadDownloads, 0, 1, TimeUnit.MINUTES);
  }

  private void loadViewed() {
    if (readingViewed || favorites == null) return;
    readingViewed = true;
    Set<UUID> previous = viewWrites.isDone() && !retryViewedSave ? Set.copyOf(viewed) : Set.of();
    submitFile("Could not read viewed replays", () -> {
      try { return favorites.viewed(); }
      catch (IOException | UncheckedIOException first) { return favorites.viewed(); }
    }, (loaded, error) -> {
      readingViewed = false;
      if (loaded == null) return;
      viewed.removeAll(previous);
      loaded.addAll(viewed);
      viewed.clear();
      viewed.addAll(loaded);
      refreshViewed();
    });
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

  void offerModes(Runnable share, Runnable view) {
    if (closed || modeChoices != null) return;
    modeChoices = column();
    modeChoices.setBorder(BorderFactory.createEmptyBorder(15, 8, 14, 8));
    modeChoices.add(hint("Sharing and viewing are off", new Color(0xe8b863)));
    modeChoices.add(createVerticalStrut(5));
    modeChoices.add(hint("Choose how to watch replays.", Color.WHITE));
    addMode("Accept sharing", "Real View and HCW notices.", SharingNotice.Style.SHARE, share);
    addMode("Viewer only", "Watch both. No auto-sharing.", SharingNotice.Style.VIEWER, view);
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
    active = true;
    loadViewed();
    archiveView.setSelected(true);
    updateDemoVisibility();
    showArchive();
    files.execute(this::loadDownloads);
    if (!busy) updateFavorites(() -> {});
    if (onOpen != null) invokeLater(() -> {
      if (!closed && isShowing()) onOpen.run();
    });
  }

  @Override public void onDeactivate() {
    active = false;
    searchTimer.stop();
    stopRetry();
    expiry.stop();
    arrivals.stop();
    refreshPending = refreshQueued = false;
  }

  void close() {
    closed = true;
    onDeactivate();
    viewWrites.whenComplete((unused, error) -> files.shutdown());
  }

  void viewed(UUID id) {
    if (closed || id == null) return;
    markViewed(id);
    boolean archive = id.getMostSignificantBits() == 0;
    List<Death> unresolved = new ArrayList<>();
    for (Death local : replays.visibleDeaths()) {
      Death shared = local.shared;
      if (shared == null) continue;
      if (shared.verifiedArchiveId == null) {
        if (archive || id.equals(local.id)) unresolved.add(shared);
      } else if (id.equals(local.id) || id.equals(shared.verifiedArchiveId)) {
        markViewed(archive ? local.id : shared.verifiedArchiveId);
        return;
      }
    }
    if (!unresolved.isEmpty()) checkStoredCopies(unresolved, archive ? id : null);
  }

  private void markViewed(UUID id) {
    if (viewed.add(id)) refreshViewed();
    else if (!retryViewedSave) return;
    if (favorites == null) return;
    var write = favorites.markViewed(id, files);
    viewWrites = CompletableFuture.allOf(viewWrites, write);
    write.whenComplete((unused, error) -> onSidebar(() -> {
      retryViewedSave = error != null;
      if (error != null) log.debug("Could not store viewed replays", error);
    }));
  }

  private void refreshViewed() {
    while (viewed.size() > FavoriteReplays.VIEW_LIMIT) viewed.remove(viewed.iterator().next());
    rows.forEach((id, row) -> row.setViewed(viewed.contains(id)));
    demos.forEach((id, row) -> row.setViewed(viewed.contains(id)));
  }

  void updateDemoVisibility() {
    boolean hidden = demosHidden.getAsBoolean();
    hideDemos.setSelected(hidden);
    if (query.isEmpty()) demosPanel.setVisible(!hidden && !archiveView.isSelected());
    else refresh();
  }

  private void searchChanged(String text) {
    if (closed || text.equals(query)) return;
    query = text;
    results.reset();
    searchFailed = false;
    searchTimer.stop();
    searchTimer.setInitialDelay(300);
    scroller.getVerticalScrollBar().setValue(0);
    if (query.isEmpty() && newArrivals && pages.first() && archiveView.isSelected()) refreshArchive();
    refresh();
  }

  private boolean matches(String player) {
    return query.isEmpty() || player != null && RecentDeaths.playerKey(player).contains(query);
  }

  private static String resultCount(int count) {
    return count == 0 ? "No matching deaths" : count == 1 ? "1 match" : count + " matches";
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

  @FunctionalInterface
  private interface FileRead<T> {
    T run() throws IOException;
  }

  private void onSidebar(Runnable update) {
    synchronized (updates) {
      if (updates.isEmpty()) invokeLater(this::drainUpdates);
      updates.addLast(update);
    }
  }

  private void drainUpdates() {
    List<Runnable> batch;
    synchronized (updates) {
      batch = new ArrayList<>(updates);
      updates.clear();
    }
    for (Runnable update : batch) {
      if (closed) break;
      try { update.run(); }
      catch (RuntimeException error) { log.warn("Sidebar update failed", error); }
    }
  }

  private <T> T fileResult(String error, FileRead<T> read, BiConsumer<T, Throwable> complete) {
    try {
      T value = read.run();
      onSidebar(() -> complete.accept(value, null));
      return value;
    } catch (IOException | UncheckedIOException e) {
      log.debug(error, e);
      onSidebar(() -> complete.accept(null, e));
      return null;
    }
  }

  private <T> void submitFile(String error, FileRead<T> read, BiConsumer<T, Throwable> complete) {
    files.execute(() -> fileResult(error, read, complete));
  }

  private void updateFavorites(FileChange change) {
    if (busy || closed) return;
    busy = true;
    if (!reloadSaved) message = null;
    reloadSaved = false;
    refresh();
    submitFile("Could not update saved HCW replays", () -> {
      change.run();
      return favorites.load();
    }, (loaded, error) -> {
      if (error == null) {
        saved.clear();
        for (FavoriteReplays.Entry entry : loaded) saved.put(entry.id, entry);
        checkPendingCamera();
      } else message = "Could not update saved replays";
      busy = false;
      refreshAfterFileChange();
    });
  }

  @RequiredArgsConstructor
  private static final class DownloadUpdate {
    final boolean pruned;
    final List<DownloadedReplays.Entry> entries;
  }

  private void loadDownloads() {
    fileResult("Could not list downloaded replays", () -> new DownloadUpdate(
        favorites != null && favorites.prune(System.currentTimeMillis()), downloads.load()), (updated, error) -> {
      if (error != null) return;
      boolean changed = !cached.equals(updated.entries);
      cached = updated.entries;
      if (updated.pruned && !busy) updateFavorites(() -> {});
      else {
        reloadSaved |= updated.pruned;
        if (changed) downloadsChanged();
      }
    });
  }

  private void checkStoredCopies(List<Death> shared, UUID archiveId) {
    long now = System.currentTimeMillis();
    for (var entry : saved.values()) {
      if (entry.fromRelay && (archiveId == null || entry.id.equals(archiveId)) && (entry.starred || !entry.expired(now))
          && shared.stream().anyMatch(d -> ReplayViewCopies.candidate(d, entry, entry.displayName)))
        checkCopy(() -> favorites.openShared(entry));
    }
    for (var entry : cached) {
      if ((archiveId == null || entry.id.equals(archiveId)) && entry.available(now)
          && entry.kind == ReplayDetails.HCW && replays.inbox.allowed(entry.kind, entry.total, entry.player)
          && shared.stream().anyMatch(d -> entry.revision == d.revision && ReplayViewCopies.candidate(d, entry, entry.player)))
        checkCopy(() -> downloads.open(entry));
    }
  }

  private void checkCopy(FileRead<Death> read) {
    submitFile("Could not compare public replay", read, (copy, error) -> {
      if (copy != null) linkCopy(copy);
    });
  }

  private void linkCopy(Death copy) {
    if (!copy.fromRelay || copy.playbackPov() == null) return;
    Death shared = ReplayViewCopies.match(replays.visibleDeaths(), copy);
    if (shared == null || shared.verifiedArchiveId != null && !shared.verifiedArchiveId.equals(copy.id)) return;
    shared.verifiedArchiveId = copy.id;
    if (viewed.contains(shared.id)) markViewed(copy.id);
    else if (viewed.contains(copy.id)) markViewed(shared.id);
  }

  private void playOrSave(Death death, boolean save) {
    linkCopy(death);
    if (save) updateFavorites(() -> favorites.save(death));
    else play.accept(death);
  }

  private boolean possible(Death primary, FavoriteReplays.Entry entry, long now) {
    return entry.fromRelay && (entry.starred || !entry.expired(now))
        && (!entry.pk || replays.inbox.allowed(ReplayDetails.HCW, entry.publicTotal, entry.displayName))
        && ReplayPair.possible(primary, entry.id, entry.receivedAt, entry.displayName, entry.pk);
  }

  private boolean possible(Death primary, DownloadedReplays.Entry entry, long now) {
    return entry.available(now) && entry.kind == ReplayDetails.HCW && entry.revision == primary.revision
        && replays.inbox.allowed(entry.kind, entry.total, entry.player)
        && ReplayPair.possible(primary, entry.id, entry.receivedAt, entry.player, entry.pk);
  }

  private boolean possible(Death primary, Entry entry, long now) {
    return entry.expiresAt() > now && entry.kind == ReplayDetails.HCW && entry.revision == primary.revision
        && replays.inbox.allowed(entry.kind, entry.total, entry.player)
        && ReplayPair.possible(primary, entry.favoriteId(), entry.at, entry.player, entry.pk);
  }

  private void checkPendingCamera() {
    var lookup = replays.pendingArchive();
    if (lookup == null || lookup.other == null) return;
    var primary = lookup.primary;
    var id = lookup.other.favoriteId();
    long now = System.currentTimeMillis();
    if (pages.all().stream().anyMatch(e -> e.id == lookup.other.id
        ? !possible(primary, e, now) : possible(primary, e, now))
        || cached.stream().anyMatch(e -> !e.id.equals(id) && possible(primary, e, now))
        || saved.values().stream().anyMatch(e -> !e.id.equals(id) && possible(primary, e, now)))
      lookup.finish();
  }

  void findPerspective(Death primary, BooleanSupplier current, Consumer<Death> result) {
    if (closed || !current.getAsBoolean()) return;
    long now = System.currentTimeMillis();
    Map<UUID, Runnable> matches = new LinkedHashMap<>();
    Entry selected = primary.archiveSelection;
    primary.archiveSelection = null;
    ReplayArchiveClient connection = archiveConnection;
    BooleanSupplier valid = () -> current.getAsBoolean() && connection == replays.archive();
    boolean archive = selected != null && connection != null && valid.getAsBoolean();
    if (archive) archivePerspectives(primary, pages.all(), matches, connection, valid, result);
    for (var entry : saved.values()) {
      if (possible(primary, entry, now))
        matches.compute(entry.id, (id, fallback) ->
            () -> readPerspective(current, () -> favorites.openShared(entry), result, fallback));
    }
    for (var entry : cached) {
      if (possible(primary, entry, now))
        matches.compute(entry.id, (id, fallback) ->
            () -> readPerspective(current, () -> downloads.open(entry), result, fallback));
    }
    if (archive && matches.isEmpty() && pages.cursor() != null) {
      var lookup = replays.beginArchiveLookup(primary, null, valid);
      if (!lookup.getAsBoolean()) return;
      connection.nearby(selected).thenCompose(this::filterPage).whenComplete((page, error) -> onSidebar(() -> {
        boolean eligible = lookup.getAsBoolean();
        lookup.finish();
        if (error != null || !eligible) return;
        archivePerspectives(primary, page, matches, connection, valid, result);
        if (matches.size() == 1) matches.values().iterator().next().run();
      }));
    }
    if (matches.size() == 1) matches.values().iterator().next().run();
  }

  private void archivePerspectives(Death primary, Collection<Entry> page, Map<UUID, Runnable> matches,
      ReplayArchiveClient connection, BooleanSupplier valid, Consumer<Death> result) {
    long now = System.currentTimeMillis();
    for (Entry entry : page) {
      if (!possible(primary, entry, now)) continue;
      matches.putIfAbsent(entry.favoriteId(), () -> {
        var lookup = replays.beginArchiveLookup(primary, entry, valid);
        checkPendingCamera();
        if (!lookup.getAsBoolean()) return;
        downloads.getOrDownload(entry, files, true, () -> download(connection, entry, lookup, primary))
            .thenAccept(death -> {
              if (lookup.getAsBoolean()) {
                onSidebar(() -> linkCopy(death));
                result.accept(death);
                files.execute(this::loadDownloads);
              }
            }).whenComplete((death, error) -> lookup.finish());
      });
    }
  }

  private CompletableFuture<Death> download(ReplayArchiveClient connection, Entry entry,
      BooleanSupplier valid, Death primary) {
    if (!valid.getAsBoolean() || !replays.inbox.allowed(entry.kind, entry.total, entry.player))
      return CompletableFuture.failedFuture(new CancellationException());
    return connection.download(entry, replays::lowOnMemory).thenApply(death -> {
      if (!valid.getAsBoolean() || !replays.inbox.allowed(death.kind, death.filterTotal, death.player)
          || primary != null && !ReplayPair.matches(primary, death)) throw new CancellationException();
      return death;
    });
  }

  private void readPerspective(BooleanSupplier current, FileRead<Death> read, Consumer<Death> result,
      Runnable fallback) {
    submitFile("Could not read the other replay camera", () -> current.getAsBoolean() ? read.run() : null,
        (death, error) -> {
          if (!current.getAsBoolean()) return;
          if (death != null && death.playbackPov() != null) {
            linkCopy(death);
            result.accept(death);
          } else if (fallback != null) fallback.run();
        });
  }

  private void openDownload(DownloadedReplays.Entry entry, FavoriteReplays.Entry favorite, boolean save) {
    openLocal(() -> {
      Death copy = downloads.open(entry);
      if (copy == null) return null;
      if (!save && favorite != null && favorite.fromRelay) {
        Death savedCopy = archiveFavorite(favorite, entry.archiveEntry());
        Death best = DownloadedReplays.bestCopy(copy, savedCopy);
        if (best == savedCopy) return () -> playFavorite.accept(favorite);
        return () -> play.accept(best);
      }
      return () -> playOrSave(copy, save);
    });
  }

  private void openLocal(FileRead<Runnable> read) {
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
      Runnable opened = fileResult("Could not open downloaded replay", read, (action, error) -> {
        busy = false;
        if (action == null) message = "Downloaded replay expired or unavailable";
        else if (session == replays.session()) action.run();
        refreshAfterFileChange();
      });
      if (opened == null) loadDownloads();
    });
  }

  void received(Death entry) {
    if (closed || !entry.fromRelay) return;
    submitFile("Could not save an incoming replay", () -> downloads.save(entry), (stored, error) -> {
      if (error != null) {
        message = "Could not cache this replay";
        refresh();
        return;
      }
      if (stored == null) return;
      var updated = new ArrayList<DownloadedReplays.Entry>(cached.size() + 1);
      updated.add(stored);
      for (var item : cached) if (!item.id.equals(stored.id)) updated.add(item);
      cached = updated;
      downloadsChanged();
    });
    if (active && archiveView.isSelected() && pages.first() && !arrivals.isRunning()
        && cached.stream().noneMatch(item -> item.id.equals(entry.id))) arrivals.start();
  }

  private void downloadsChanged() {
    checkPendingCamera();
    if (active && (localView.isSelected() || archiveConnection == null || archiveStatus == ArchiveStatus.FAILED))
      refreshSoon();
  }

  void localChanged() {
    if (active && (localView.isSelected() || archiveConnection == null)) refreshSoon();
  }

  private void refreshSoon() {
    if (refreshQueued || closed) return;
    refreshQueued = true;
    invokeLater(() -> { if (refreshQueued) refresh(); });
  }

  void filtersChanged() {
    checkPendingCamera();
    archiveConnection = null;
    pages.clear();
    results.reset();
    offlineRange.reset();
    searchTimer.stop();
    archiveRequest++;
    arrivals.stop();
    if (!active) return;
    if (archiveView.isSelected()) loadArchive(null);
    else refresh();
  }

  void refreshArchive() {
    arrivals.stop();
    if (!active || !archiveView.isSelected()) return;
    if (archiveWork != ArchiveWork.IDLE) refreshPending = true;
    else loadArchive(null, pages.first());
  }

  private Order archiveSort() {
    return (Order) archiveOrder.getSelectedItem();
  }

  private void stopRetry() {
    if (archiveRetry != null) archiveRetry.stop();
    archiveRetry = null;
  }

  private void showArchive() {
    message = null;
    offlineRange.reset();
    results.reset();
    scroller.getVerticalScrollBar().setValue(0);
    loadArchive(null, pages.first() && !pages.all().isEmpty());
    if (!pages.all().isEmpty()) refresh();
  }

  private void scrollTop() { scroller.getVerticalScrollBar().setValue(0); }

  private Range range() {
    return !query.isEmpty() ? results : archiveView.isSelected() ? offlineRange : localRange;
  }

  private void navigate(boolean next) {
    if (closed || archiveWork == ArchiveWork.OPEN || archiveWork == ArchiveWork.PAGE) return;
    message = null;
    scrollTop();
    stopRetry();
    if (localView.isSelected() || archiveConnection == null || archiveStatus == ArchiveStatus.FAILED
        || !query.isEmpty()) {
      if (next && retrySearch) searchFailed = false;
      else range().move(next);
    } else if (next) {
      if (!pages.advance() && pages.cursor() != null) {
        loadArchive(pages.cursor(), true);
        return;
      }
    } else pages.previous();
    refresh();
  }

  private void pageControls(int number, boolean more, boolean ready) {
    newerHistory.setEnabled(ready && number > 1);
    olderHistory.setEnabled(ready && more);
    pageNumber.setText(number > 1 || more ? "Page " + number : "");
  }

  private <T> List<T> page(List<T> entries) {
    Range range = range();
    List<T> visible = range.select(entries);
    boolean more = entries.size() > range.end;
    moreLocal.setVisible(more && (localView.isSelected() || !query.isEmpty()));
    pageControls(range.start / PAGE_SIZE + 1, more, archiveWork != ArchiveWork.OPEN);
    if (localView.isSelected()) archiveControls.setVisible(more || range.start > 0);
    return visible;
  }

  private void loadArchive(Entry before) {
    loadArchive(before, false);
  }

  private void loadArchive(Entry before, boolean keepRows) {
    loadArchive(before, keepRows, FIRST_RETRY_MS);
  }

  private void loadArchive(Entry before, boolean keepRows, int retryMs) {
    ReplayArchiveClient connection = replays.archive();
    long request = startArchive(connection == null ? ArchiveWork.IDLE : ArchiveWork.PAGE);
    newArrivals = searchFailed = false;
    if (!keepRows || connection == null || connection != archiveConnection) {
      message = null;
      if (before == null || connection != archiveConnection) pages.clear();
      archiveStatus = connection == null ? ArchiveStatus.OFFLINE : ArchiveStatus.LOADING;
      archiveConnection = connection;
      refresh();
    } else if (before != null) refresh();
    if (connection == null) return;
    var task = loadPage(connection, before);
    archiveResult(task, request, connection, (page, error) -> {
      if (error == null) {
        if (before == null) pages.clear();
        pages.append(page);
        if (before != null) pages.advance();
        checkPendingCamera();
        archiveStatus = ArchiveStatus.EMPTY;
        message = null;
      } else {
        boolean again = active && !refreshPending && error.getCause() instanceof ReplayArchiveClient.TemporaryFailure;
        if (keepRows && archiveStatus != ArchiveStatus.LOADING && !pages.all().isEmpty())
          message = again ? "Retrying history..." : "Could not refresh history";
        else if (!again || retryMs > FIRST_RETRY_MS) archiveStatus = ArchiveStatus.FAILED;
        if (again) {
          int delay = Math.max(retryMs, ((ReplayArchiveClient.TemporaryFailure) error.getCause()).minimumDelay);
          archiveRetry = new Timer(delay, event -> {
            if (active && currentArchive(request, connection))
              loadArchive(before, true, Math.min(60_000, retryMs * 3));
          });
          archiveRetry.setRepeats(false);
          archiveRetry.start();
        }
      }
    });
  }

  private CompletableFuture<Page> loadPage(ReplayArchiveClient connection, Entry before) {
    return connection.listing(archiveSort(), before).thenCompose(page ->
        filterPage(page.entries).thenApply(allowed -> new Page(allowed, page.next)));
  }

  private CompletableFuture<List<Entry>> filterPage(List<Entry> page) {
    List<CompletableFuture<Boolean>> matches = page.stream().map(archiveFilter).collect(toList());
    return CompletableFuture.allOf(matches.toArray(new CompletableFuture<?>[0])).thenApply(done -> {
      List<Entry> entries = new ArrayList<>(page.size());
      for (int i = 0; i < page.size(); i++) if (matches.get(i).join()) entries.add(page.get(i));
      return entries;
    });
  }

  private void searchOlder() {
    Entry cursor = pages.cursor();
    ReplayArchiveClient connection = archiveConnection;
    if (closed || !active || !archiveView.isSelected() || query.isEmpty() || cursor == null
        || connection == null || connection != replays.archive() || archiveWork != ArchiveWork.IDLE
        || archiveRetry != null || archiveStatus != ArchiveStatus.EMPTY || searchFailed) return;
    if (arrivals.isRunning()) newArrivals = true;
    long request = startArchive(ArchiveWork.SEARCH);
    archiveResult(loadPage(connection, cursor), request, connection, (page, error) -> {
      if (error != null) searchFailed = true;
      else {
        pages.append(page);
        checkPendingCamera();
        searchTimer.setInitialDelay(100);
      }
    });
  }

  private long startArchive(ArchiveWork next) {
    searchTimer.stop();
    refreshPending = next == ArchiveWork.OPEN && (refreshPending || archiveWork == ArchiveWork.PAGE || archiveRetry != null || arrivals.isRunning());
    stopRetry();
    arrivals.stop();
    archiveWork = next;
    return ++archiveRequest;
  }

  private <T> void archiveResult(CompletableFuture<T> task, long request, ReplayArchiveClient connection,
      BiConsumer<T, Throwable> complete) {
    task.whenComplete((value, error) -> onSidebar(() -> {
      if (!currentArchive(request, connection)) return;
      archiveWork = ArchiveWork.IDLE;
      complete.accept(value, error);
      finishRequest();
    }));
  }

  private void finishRequest() {
    refresh();
    if (refreshPending) refreshArchive();
  }

  private boolean currentArchive(long request, ReplayArchiveClient connection) {
    return !closed && archiveView.isSelected() && request == archiveRequest && connection == replays.archive();
  }

  private Death archiveFavorite(FavoriteReplays.Entry favorite, Entry entry) {
    try {
      Death copy = favorites.openShared(favorite.selected(entry));
      return copy.archiveSelection == entry ? copy : null;
    } catch (IOException | UncheckedIOException e) {
      log.debug("Could not read the saved archive replay", e);
      return null;
    }
  }

  private void openArchive(Entry entry, boolean save) {
    if (archiveWork == ArchiveWork.OPEN || busy) return;
    FavoriteReplays.Entry favorite = saved.get(entry.favoriteId());
    boolean camera = !save && entry.kind == ReplayDetails.HCW && replays.wantsCamera();
    if (favorite != null && (save || !favorite.fromRelay || !camera && !entry.extended)) {
      if (save) toggleFavorite(favorite);
      else playFavorite.accept(favorite.selected(entry));
      return;
    }
    ReplayArchiveClient connection = replays.archive();
    if (connection == null || connection != archiveConnection) return;
    long request = startArchive(ArchiveWork.OPEN);
    message = "Opening replay…";
    refresh();
    long session = replays.session();
    if (replays.lowOnMemory()) {
      archiveWork = ArchiveWork.IDLE;
      message = LOW_MEMORY;
      finishRequest();
      return;
    }
    var preferred = favorite == null ? CompletableFuture.<Death>completedFuture(null)
        : CompletableFuture.supplyAsync(() -> archiveFavorite(favorite, entry), files);
    BooleanSupplier valid = () -> session == replays.session() && connection == replays.archive();
    var task = preferred.thenCompose(copy -> downloads.getOrDownload(entry, files, camera, copy,
        () -> download(connection, entry, valid, null)));
    archiveResult(task, request, connection, (death, error) -> {
      if (session != replays.session()) {
        message = null;
        return;
      }
      boolean lowMemory = error instanceof ReplayArchiveClient.LowMemoryException
          || error != null && error.getCause() instanceof ReplayArchiveClient.LowMemoryException;
      message = lowMemory ? LOW_MEMORY : error == null ? null : "Replay unavailable";
      if (error == null) {
        if (favorite != null && death == preferred.getNow(null)) {
          playFavorite.accept(favorite.selected(entry));
          return;
        }
        files.execute(this::loadDownloads);
        if (!save) entry.select(death);
        playOrSave(death, save);
      }
    });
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
    if (localView.isSelected()) refresh();
  }

  static String shareWarning(FavoriteReplays.Entry entry, boolean sharingEnabled) {
    String when = REPLAY_TIME.format(Instant.ofEpochMilli(entry.receivedAt).atZone(ZoneId.systemDefault()));
    String subject = entry.pk ? entry.ownerName + "’s PK of " + entry.displayName : entry.displayName + "’s death";
    return "Share " + subject + " from " + when + "?\n\n"
        + "Our server will receive your character name and can link it to your IP address.\n"
        + "Other plugin users may see your name and the names of other combat participants,\n"
        + "combat levels, location, your game mode, changing skill levels,\n"
        + "inventory and equipped items (including quantities) if recorded,\n"
        + "visible ground items and amounts across 59 × 59 tiles, terrain on all four planes,\n"
        + "heights, bridges, recorded total level, boss KC and rank if available,\n"
        + "and up to 14 seconds of gameplay.\n"
        + (sharingEnabled ? "Real View may include your camera, HUD, cursor, clicks, actions and game sound IDs.\n"
            + "If both players share an HCW fight, viewers can watch both recordings in Split Screen.\n"
            : "Only the 3D replay is shared. No cursor or clicks.\n")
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
    if (closed || busy) return;
    if (offer == null) {
      localChanged();
      return;
    }
    String[] choices = {entry.delivery == Delivery.FAILED ? "Try again" : "Share this replay", "Cancel"};
    int answer = JOptionPane.showOptionDialog(this, shareWarning(entry, offer.sharingEnabled), "Share this replay?",
        JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
    offer.answer(answer == 0 && !closed && saved.get(entry.id) == entry);
    if (!closed) refresh();
  }

  void deliveryChanged(Death entry) {
    if (closed) return;
    localChanged();
    if (!busy && !saved.containsKey(entry.id)) return;
    submitFile("Could not update a saved replay status", () -> favorites.updateDelivery(entry), (updated, error) -> {
      if (updated != null && saved.replace(updated.id, updated) != null) localChanged();
    });
  }

  private void updateUploads() {
    String mode = replays.uploadMode();
    uploads.setText("Uploads · " + mode);
    uploads.setToolTipText("Sharing on".equals(mode) ? "Eligible hardcore deaths and HCW kills can be shared. Demos stay local."
        : "Viewer only".equals(mode) ? "Your hardcore deaths and HCW kills are saved locally. Share requires confirmation."
        : "Your hardcore deaths stay on this device until you remove the star. No uploads.");
  }

  private void expireAfter(long delay) {
    if (active && delay <= Integer.MAX_VALUE) {
      expiry.setInitialDelay((int) Math.max(1, delay));
      expiry.restart();
    }
  }

  private void refresh() {
    refreshQueued = false;
    expiry.stop();
    if (closed) return;
    updateUploads();
    boolean archive = archiveView.isSelected();
    boolean chooseMode = modeChoices != null && archive && replays.archive() == null;
    if (modeChoices != null) modeChoices.setVisible(chooseMode);
    uploads.setVisible(!chooseMode);
    archiveControls.setVisible(archive && !chooseMode);
    archiveOrder.setVisible(archive && !chooseMode);
    refreshHistory.setVisible(archive && !chooseMode);
    retrySearch = false;
    olderHistory.setText("Next page");
    search.setVisible(!chooseMode || !cached.isEmpty() || !query.isEmpty());
    hideDemos.setVisible(localView.isSelected());
    boolean showDemos = localView.isSelected() && !hideDemos.isSelected();
    demosPanel.setVisible(showDemos);
    preview.setVisible(localView.isSelected() && query.isEmpty());
    if (archive) {
      moreLocal.setVisible(false);
      if (active && archiveConnection != replays.archive()) {
        loadArchive(null);
        return;
      }
      refreshArchiveRows();
      return;
    }
    long session = replays.session();
    int demoMatches = 0;
    for (ReplayDemo demo : ReplayDemo.values()) {
      boolean match = matches(demo.displayName);
      demos.get(demo.id()).setVisible(match);
      if (showDemos && match) demoMatches++;
    }
    long now = KillCamRuntime.now(), wallTime = System.currentTimeMillis(), delay = Long.MAX_VALUE;
    Map<UUID, LocalRow> candidates = new LinkedHashMap<>();
    for (var entry : saved.values()) if (entry.starred) localRow(candidates, entry.id);
    for (Death death : replays.visibleDeaths()) {
      var row = localRow(candidates, death.id);
      if (row.death == null) row.death = death;
      delay = Math.min(delay, death.expiresAt - now);
    }
    for (UUID id : saved.keySet()) localRow(candidates, id);
    for (var entry : cached) {
      if (entry.available(wallTime)
          && replays.inbox.allowed(entry.kind, entry.total, entry.player)) {
        localRow(candidates, entry.id).download = entry;
        delay = Math.min(delay, entry.remaining(wallTime));
      }
    }
    expireAfter(delay);
    if (!query.isEmpty()) candidates.values().removeIf(row -> !matches(localTitle(row)));
    presentRows(page(new ArrayList<>(candidates.values())), row -> row.id,
        (view, row) -> presentLocal(view, row, session));
    showStatus(!query.isEmpty() ? resultCount(candidates.size() + demoMatches) : candidates.isEmpty() ? "No deaths yet" : " ");
  }

  private String localTitle(LocalRow model) {
    var entry = saved.get(model.id);
    if (entry != null) return entry.displayName == null ? "Saved replay" : entry.displayName;
    return model.download != null ? model.download.player : model.death.displayName;
  }

  @RequiredArgsConstructor
  private static final class LocalRow {
    final UUID id;
    Death death;
    DownloadedReplays.Entry download;
  }

  private static LocalRow localRow(Map<UUID, LocalRow> rows, UUID id) {
    return rows.computeIfAbsent(id, LocalRow::new);
  }

  private void presentLocal(ReplayRow row, LocalRow model, long session) {
    UUID id = model.id;
    var entry = saved.get(id);
    Death death = model.death;
    boolean sharing = replays.sharing(id);
    Delivery delivery = sharing ? Delivery.SENDING : death != null && death.delivery != null ? death.delivery
        : entry == null ? null : entry.delivery;
    if (entry != null) {
      row.showReplay(id, localTitle(model),
          entry.pk, entry.receivedAt, null, delivery, () -> {
            if (entry.fromRelay && model.download != null)
              openLocal(() -> {
                var original = favorites.openShared(entry);
                var copy = downloads.localCopy(model.download.archiveEntry(), original);
                return copy == original ? () -> playFavorite.accept(entry) : () -> play.accept(copy);
              });
            else playFavorite.accept(entry);
          }, () -> toggleFavorite(entry));
    } else if (model.download != null) {
      row.showDownload(model.download, null);
    } else {
      row.showReplay(id, death.displayName, death.pk, death.receivedAt,
          death.kind == ReplayDetails.HCW ? null : ReplayDetails.label(death.kind), delivery,
          inSession(session, () -> playOrSave(death, false)), inSession(session, () -> playOrSave(death, true)));
    }
    if (!sharing && death != null && (entry == null || death.ownTotal < 0) && replays.canRetry(death))
      row.allowRetry(() -> replays.retry(id));
    else if (entry != null && !busy && replays.canShare(entry))
      row.allowShare(entry.delivery == Delivery.FAILED, () -> askToShare(entry));
    else row.hideUpload();
  }

  private Runnable inSession(long session, Runnable action) {
    return () -> { if (session == replays.session()) action.run(); };
  }

  private void refreshArchiveRows() {
    long now = System.currentTimeMillis();
    boolean searching = !query.isEmpty();
    Collection<Entry> known = searching ? pages.all() : pages.current().entries;
    if (archiveRetry != null && !known.isEmpty() && known.stream().noneMatch(entry -> entry.expiresAt() > now)) {
      archiveStatus = ArchiveStatus.FAILED;
      message = null;
    }
    if (archiveConnection == null || archiveStatus == ArchiveStatus.FAILED) {
      long session = replays.session(), tick = KillCamRuntime.now(), delay = Long.MAX_VALUE;
      List<LocalRow> offline = new ArrayList<>();
      for (Death d : replays.visibleDeaths()) {
        if (!d.pairedPreview || !matches(d.player) || !replays.inbox.allowed(d.kind, d.filterTotal, d.player)) continue;
        var row = new LocalRow(d.id);
        row.death = d;
        offline.add(row);
        delay = Math.min(delay, d.expiresAt - tick);
      }
      for (var item : cached) {
        if (!item.available(now) || !replays.inbox.allowed(item.kind,item.total,item.player) || !matches(item.player))
          continue;
        var row = new LocalRow(item.id);
        row.download = item;
        offline.add(row);
        delay = Math.min(delay, item.remaining(now));
      }
      expireAfter(delay);
      presentRows(page(offline), entry -> entry.id, (row, entry) -> {
        if (entry.death != null) presentLocal(row, entry, session);
        else row.showDownload(entry.download, saved.get(entry.id));
      });
      archiveOrder.setEnabled(false);
      refreshHistory.setEnabled(archiveWork == ArchiveWork.IDLE);
      String empty = modeChoices != null && archiveConnection == null ? " " : archiveStatus.label;
      String local = archiveConnection == null ? "Saved on this device" : "History unavailable · local copies";
      if (!offline.isEmpty() && offline.get(0).death != null) local = "Local HCW test";
      if (searching) empty = "No matching local copies";
      showStatus(offline.isEmpty() ? empty : local);
      return;
    }
    List<Entry> matches = archiveStatus == ArchiveStatus.LOADING ? List.of()
        : known.stream().filter(e -> e.expiresAt() > now && matches(e.player)).collect(toList());
    List<Entry> current = searching ? page(matches) : matches;
    boolean more = searching && matches.size() > results.end;
    expireAfter(current.stream().mapToLong(e -> e.expiresAt() - now).min().orElse(Long.MAX_VALUE));
    presentRows(current, Entry::favoriteId, (row, entry) -> row.showReplay(entry.favoriteId(),
        entry.player, entry.pk, entry.at, archiveDetail(entry), null,
        () -> openArchive(entry, false), () -> openArchive(entry, true)));
    archiveOrder.setEnabled(true);
    boolean ready = archiveWork != ArchiveWork.OPEN && archiveWork != ArchiveWork.PAGE
        && archiveStatus != ArchiveStatus.LOADING;
    refreshHistory.setEnabled(ready);
    if (!searching || archiveStatus == ArchiveStatus.LOADING) {
      pageControls(pages.number(), pages.hasNext(), ready);
      showStatus(current.isEmpty() ? archiveStatus.label : " ");
      return;
    }
    boolean pending = !more && pages.cursor() != null;
    if (pending && !searchFailed && active && archiveWork == ArchiveWork.IDLE && archiveRetry == null
        && !searchTimer.isRunning()) searchTimer.start();
    retrySearch = pending && searchFailed;
    if (retrySearch) olderHistory.setText("Retry");
    olderHistory.setEnabled(ready && (more || pending && searchFailed));
    showStatus(!pending ? more ? results.end + "+ matches" : resultCount(matches.size())
        : searchFailed ? "Search incomplete" : "Searching older deaths…");
  }

  private void showStatus(String fallback) { status.setText(message != null ? message : fallback); }

  private String archiveDetail(Entry entry) {
    switch (archiveSort()) {
      case TOTAL: return entry.total == 0 ? "Total unknown" : "Total " + entry.total;
      case BANK: return entry.bank < 0 ? "Bank unknown" : NumberFormat.getIntegerInstance().format(entry.bank) + " gp";
      default: return entry.kind == ReplayDetails.HCW ? null : ReplayDetails.label(entry.kind);
    }
  }

  private <T> void presentRows(List<T> page, Function<T, UUID> key, BiConsumer<ReplayRow, T> present) {
    Map<UUID, ReplayRow> next = new LinkedHashMap<>();
    boolean changed = false;
    for (T entry : page) {
      UUID id = key.apply(entry);
      if (next.containsKey(id)) continue;
      int i = next.size();
      ReplayRow row = rows.remove(id);
      if (row == null) {
        row = new ReplayRow(true);
        rowsPanel.add(row, i);
        changed = true;
      } else if (rowsPanel.getComponent(i) != row) {
        rowsPanel.setComponentZOrder(row, i);
        changed = true;
      }
      next.put(id, row);
      present.accept(row, entry);
    }
    if (!rows.isEmpty()) {
      for (ReplayRow stale : rows.values()) rowsPanel.remove(stale);
      changed = true;
    }
    rows = next;
    if (changed) {
      rowsPanel.revalidate();
      rowsPanel.repaint();
    }
  }

  final class ReplayRow extends JPanel {
    private static final String PK_SUFFIX = " · PK";
    private String fullTitle;
    private String timestamp, clockTime;
    private final JLabel name = new JLabel();
    private final JLabel time = new JLabel();
    private final JButton playButton = new JButton("Play") {
      @Override public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        FontMetrics fm = getFontMetrics(getFont());
        int playWidth = fm.stringWidth("Play") + PLAY_ICON.getIconWidth() + getIconTextGap();
        Insets insets = getInsets();
        size.width = Math.max(size.width, insets.left + Math.max(playWidth, fm.stringWidth("Replay")) + insets.right);
        return size;
      }
    };
    final JButton starButton = new JButton("☆");
    final JButton uploadButton = new JButton();
    private long shownAt = Long.MIN_VALUE;
    private Delivery shownDelivery;
    private String shownDetail;
    private Runnable uploadAction;
    private Runnable playReplay;
    private Runnable saveReplay;
    private Boolean seen;

    ReplayRow(boolean canSave) {
      super(new BorderLayout(6, 0));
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
      playButton.setIconTextGap(4);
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
        if (message != null) {
          message = null;
          refresh();
        }
        playReplay.run();
      });
      if (canSave) starButton.addActionListener(event -> saveReplay.run());
    }

    void showTitle(String title, Runnable play) { showTitle(null, title, play); }

    @Override public void doLayout() {
      super.doLayout();
      if (timestamp != null && time.getParent() != null) {
        int width = time.getParent().getWidth();
        String visible = time.getFontMetrics(time.getFont()).stringWidth(timestamp) <= width ? timestamp : clockTime;
        if (!visible.equals(time.getText())) time.setText(visible);
      }
      if (fullTitle == null || !fullTitle.endsWith(PK_SUFFIX)) return;
      FontMetrics metrics = name.getFontMetrics(name.getFont());
      int room = name.getParent().getWidth() - metrics.stringWidth(PK_SUFFIX);
      String player = fullTitle.substring(0, fullTitle.length() - PK_SUFFIX.length());
      String display = BasicGraphicsUtils.getClippedString(name, metrics, player, Math.max(0, room)) + PK_SUFFIX;
      if (!display.equals(name.getText())) name.setText(display);
    }

    private void showTitle(UUID id, String title, Runnable play) {
      playReplay = play;
      if (!Objects.equals(title, fullTitle)) {
        fullTitle = title;
        name.setText(title);
        name.setToolTipText(title);
        name.getAccessibleContext().setAccessibleName(title);
        seen = null;
      }
      setViewed(viewed.contains(id));
    }

    private void setViewed(boolean value) {
      if (seen != null && seen == value) return;
      seen = value;
      setBackground(value ? ColorScheme.DARKER_GRAY_COLOR : UNSEEN);
      name.setForeground(value ? Color.WHITE : new Color(0xffe6af));
      playButton.setText(value ? "Replay" : "Play");
      playButton.setIcon(value ? null : PLAY_ICON);
      playButton.setBackground(value ? new Color(0x515151) : GOLD);
      playButton.setForeground(value ? Color.WHITE : new Color(0x23180d));
      playButton.getAccessibleContext().setAccessibleName(playButton.getText() + " " + fullTitle);
    }

    void showDelivery(long at, Delivery delivery) { showDetail(at, null, delivery); }

    private void showDetail(long at, String detail, Delivery delivery) {
      var date = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault());
      String timestamp = REPLAY_TIME.format(date);
      this.timestamp = delivery == null && detail == null ? timestamp : null;
      clockTime = SHORT_TIME.format(date);
      if (delivery != null) {
        time.setToolTipText(timestamp + " · " + delivery.label);
        time.setText(clockTime + " · " + delivery.label);
      } else {
        time.setText(detail == null ? timestamp : detail);
        time.setToolTipText(detail == null ? timestamp : detail + " · " + timestamp);
      }
      time.getAccessibleContext().setAccessibleName(time.getToolTipText());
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
      uploadAction = action;
      if (!hint.equals(uploadButton.getToolTipText())) uploadButton.setToolTipText(hint);
      if (!title.equals(uploadButton.getText())) uploadButton.setText(title);
      uploadButton.setEnabled(true);
      uploadButton.setVisible(true);
    }

    private void hideUpload() {
      if (uploadAction == null) return;
      uploadAction = null;
      uploadButton.setVisible(false);
    }

    void showDownload(DownloadedReplays.Entry entry, FavoriteReplays.Entry favorite) {
      showReplay(entry.id, entry.player, entry.pk, entry.receivedAt, "Downloaded", null,
          () -> openDownload(entry, favorite, false),
          () -> { if (favorite != null) toggleFavorite(favorite); else openDownload(entry, null, true); });
    }

    void showReplay(UUID id, String player, boolean pk, long at, String detail, Delivery delivery,
        Runnable play, Runnable save) {
      if (archiveView.isSelected()) hideUpload();
      saveReplay = save;
      var entry = saved.get(id);
      boolean favorite = entry != null && entry.starred;
      String title = player + (pk ? PK_SUFFIX : "");
      showTitle(id, title, play);
      if (shownAt != at || shownDelivery != delivery || !Objects.equals(shownDetail, detail)) {
        shownAt = at;
        shownDelivery = delivery;
        shownDetail = detail;
        showDetail(at, detail, delivery);
      }
      playButton.setEnabled(archiveWork != ArchiveWork.OPEN && !busy);
      starButton.setEnabled(!busy && archiveWork != ArchiveWork.OPEN && (archiveView.isSelected() || !replays.sharing(id)));
      String action = favorite ? (entry.fromRelay ? "Remove permanent copy" : "Remove saved replay")
          : "Save replay permanently";
      if (!action.equals(starButton.getToolTipText())) {
        starButton.setText(favorite ? "★" : "☆");
        starButton.setForeground(favorite ? Color.ORANGE : Color.LIGHT_GRAY);
        starButton.setToolTipText(action);
      }
      starButton.getAccessibleContext().setAccessibleName(action + " for " + title);
    }
  }
}
