package se.sandr.killcam;

import static javax.swing.SwingUtilities.invokeLater;
import static net.runelite.api.GameState.*;
import static se.sandr.killcam.KillCamConfig.*;

import java.awt.Dimension;
import java.awt.Point;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import javax.inject.Inject;
import javax.swing.JOptionPane;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID;
import se.sandr.killcam.SharingNotice.Prompt;
import se.sandr.killcam.cache.IndexType;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.*;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.input.*;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.ImageUtil;
import net.runelite.api.widgets.Widget;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

final class KillCamRuntime {
  static final String CONFIG_GROUP = "hcwkillcam";
  private static final boolean DEVELOPMENT_CAPTURE = KillCamRuntime.class.getResource("/hcw-dev-bundle") != null;
  private static final HttpUrl LIVE_RELAY = DEVELOPMENT_CAPTURE
      || KillCamRuntime.class.getResource("/hcw-live-relay") == null
      ? null : HttpUrl.get("https://hcw.sandr.se/api/killcam/events");
  private static final String MODE_PROMPT_SEEN_KEY = LIVE_RELAY == null
      ? "localModePromptSeen" : "replayModePromptSeen";
  private static final String SHARING_ACCEPTED_KEY = SharingNotice.acceptanceKey(LIVE_RELAY != null);
  private static final String SHARING_TITLE = LIVE_RELAY == null ? "Local replay test" : "HC Kill Cam";
  private static final String POSITION_KEY = "replayLocation";
  private static final String CAMERA_POSITION_KEY = "cameraIconLocation";
  private static final String HIDE_DEMOS_KEY = "hideDemos";
  private static final String CUSTOM_SOUND_FILE_KEY = "customReplaySoundFile";
  @Inject private Client client;
  @Inject private ClientThread game;
  @Inject private KillCamConfig config;
  @Inject private ConfigManager settings;
  @Inject private EventBus events;
  @Inject private OkHttpClient http;
  @Inject private AudioPlayer audioPlayer;
  @Inject private SpriteManager sprites;
  @Inject private ItemManager items;
  @Inject private LocalBankValue bankValue;
  @Inject private ReplayHiscores hiscores;
  @Inject private ClientToolbar toolbar;
  @Inject private OverlayManager overlays;
  @Inject private KeyManager keys;
  @Inject private MouseManager mouse;
  private volatile ReplayEngine engine;
  private volatile ReplayWindow window;
  private volatile CustomReplaySound customSound;
  private NavigationButton historyButton;
  private volatile ReplayHistoryPanel history;
  private FavoriteReplays favorites;
  enum ReplayMode {
    LOCAL, SHARE, VIEWER_ONLY;

    static ReplayMode restore(boolean sharing, boolean viewing, boolean accepted) {
      if (viewing) return VIEWER_ONLY;
      return sharing && accepted ? SHARE : LOCAL;
    }

    boolean recordsRealView() {
      return this == SHARE;
    }

    boolean needsConfirmationFrom(ReplayMode previous, boolean online) {
      return this != previous && (this == SHARE || (this == VIEWER_ONLY && previous == LOCAL && online));
    }
  }
  private volatile ReplayMode replayMode = ReplayMode.LOCAL;
  private volatile ReplayChat replayChat = new ReplayChat();
  private boolean writingReplayMode;
  private volatile Audience audience = Audience.ALL;
  private long nextAudienceRefresh;
  private long modeChange;
  private NPC opponent;
  private ActorData lastPlayer, lastOpponent;
  private CacheRequest.Look lastLook;
  private ReplayInstance lastInstance;
  private OverheadData lastOverheads;
  private int lastOpponentId = -1;
  private final ReplayCrowdCapture crowd = new ReplayCrowdCapture();
  private final ProjectileCapture projectiles = new ProjectileCapture(crowd, this::recordProjectile);
  private final ReplayLootCapture loot = new ReplayLootCapture();
  private final ReplayArenaCapture arena = new ReplayArenaCapture();
  private final IronLoss iron = new IronLoss();
  private ReplayCamera camera;
  private ReplayLevels.State skills;
  private boolean skillUpdate = true;
  abstract static class Preview {
    ReplayEngine.LocalPair localPair() { return null; }
    int lastHp = -1;
    boolean itemsChanged = true;
    abstract void panel(ReplayHistoryPanel history, Runnable play);
    abstract int command(String[] args, Client client, ReplayEngine worker, int sources);
    abstract ReplayItems items(Client client, boolean death);
    abstract void death(Client client, ReplayEngine worker, IronLoss iron, Runnable mark);
  }
  private Preview preview;
  private final PovCapture pov = new PovCapture(crowd, projectiles);
  private final ReplayEffects.Output gameEffects = new ReplayEffects.Output();

  void preview(Preview tools) {
    if (!DEVELOPMENT_CAPTURE || engine != null) throw new IllegalStateException("Expected offline dev bundle");
    preview = tools;
  }

  private final DeathConfirmation loss = new DeathConfirmation();
  private final Queue<Runnable> captureAcks = new ConcurrentLinkedQueue<>();
  private long nextCaptureWarning;
  private volatile long captureModeReady;
  private String lastHcwName;
  private int lastHcwWorld, lastHcwRevision;
  private long lastHcwAt, lastHcwZeroAt = -1;
  private boolean loadDeath;
  private String recordingDeathPlayer;
  private long recordingDeathUntil;
  private long lastPulse, nextMotion, nextArena, nextOpponentSearch;

  static long now() {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
  }

  private boolean onHcw() {
    return client.getWorldType().contains(WorldType.HARDCORE_MAIN);
  }

  private boolean loggedIn() {
    return client.getGameState() == LOGGED_IN;
  }

  private String setting(String key) {
    return settings.getConfiguration(CONFIG_GROUP, key);
  }

  private void save(String key, Object value) {
    settings.setConfiguration(CONFIG_GROUP, key, value);
  }

  private Point position(String key) {
    return settings.getConfiguration(CONFIG_GROUP, key, Point.class);
  }

  private void savePosition(String key, Point value) {
    if (value == null) settings.unsetConfiguration(CONFIG_GROUP, key);
    else save(key, value);
  }

  public void start(PluginDirectory pluginDirectory) {
    migratePreferences();
    String savedSound = setting(REPLAY_SOUND_KEY);
    boolean hasCustomSound = setting(CUSTOM_SOUND_FILE_KEY) != null;
    if ("CHOOSE_FILE".equals(savedSound)
        || (ReplaySound.CUSTOM_FILE.name().equals(savedSound) && !hasCustomSound)) {
      save(REPLAY_SOUND_KEY,
          hasCustomSound ? ReplaySound.CUSTOM_FILE : ReplaySound.ICE_BARRAGE);
    }
    ReplayFiles replayFiles = new ReplayFiles(pluginDirectory);
    favorites = new FavoriteReplays(replayFiles);
    customSound = new CustomReplaySound(pluginDirectory, audioPlayer);
    window =
        new ReplayWindow(
            () -> client.isStretchedEnabled() ? client.getRealDimensions()
                : new Dimension(client.getCanvasWidth(), client.getCanvasHeight()),
            position(POSITION_KEY),
            position -> savePosition(POSITION_KEY, position),
            area -> save(REPLAY_AREA_KEY, area),
            (id, op, a, b) -> {
              ReplayEngine worker = engine;
              if (worker != null) worker.control(id, op, a, b);
            });
    ReplayWindow viewer = window;
    viewer.setReplayVolume(config.replayGameSounds(), config.replayVolume());
    viewer.onVolume(level -> {
      if (window != viewer) return;
      if (level > 0 && level != config.replayVolume()) save(REPLAY_VOLUME_KEY, level);
      if ((level > 0) != config.replayGameSounds()) save(REPLAY_GAME_SOUNDS_KEY, level > 0);
    });
    viewer.onViewed(id -> {
      ReplayHistoryPanel target = history;
      if (target != null) invokeLater(() -> target.viewed(id));
      else withHistory(viewer, panel -> panel.viewed(id));
    });
    overlays.add(viewer);
    keys.registerKeyListener(viewer);
    mouse.registerMouseListener(viewer);
    mouse.registerMouseWheelListener(viewer);
    mouse.registerMouseListener(pov);
    mouse.registerMouseWheelListener(pov);
    viewer.setReplayArea(config.replayArea());
    viewer.setReplayStyle(config.replayStyle());
    game.invokeLater(() -> viewer.setFixed(!client.isResized()));
    engine = new ReplayEngine(new ReplayEngine.Listener() {
      @Override public ReplayStyle replayStyle() { return viewer.replayStyle(); }

      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        AssetJob job = new AssetJob(client, assets, request);
        game.invokeLater(() -> window != viewer || !assets.active() || job.getAsBoolean());
      }

      @Override public void open(int id, ReplayClip clip, boolean cached) {
        prepare(viewer.open(id, clip));
      }

      @Override public void perspective(int id, ReplayClip clip) {
        prepare(viewer.perspective(id, clip));
      }

      @Override public void findPerspective(RecentDeaths.Death primary, BooleanSupplier current,
          Consumer<RecentDeaths.Death> result) {
        withEpochHistory(viewer, panel -> panel.findPerspective(primary, current, result));
      }

      private void prepare(ReplayWindow.Track view) {
        if (view == null) return;
        withGame(viewer, false, () -> {
          ReplayStats stats = view.clip.stats;
          if (stats != null) viewer.setProfile(view, ReplayStats.icon(sprites, stats.skill), ReplayStats.icon(sprites, stats.boss));
          viewer.loadMenuFont(client);
          var coins = items.getImage(ItemID.COINS, 10_000, false);
          coins.onLoaded(() -> viewer.setCoinIcon(view, coins));
          viewer.configureItems(view, sprites, () -> game.invokeLater(() ->
              window != viewer || viewer.loadItems(view, sprites, items, client)));
        });
      }

      @Override public void frame(ReplayRaster source) { viewer.frame(source.header.array(), source); }
      @Override public int replayWidth() { return viewer.replayWidth(); }
      @Override public void end() { viewer.end(); }
      @Override public void death() {
        if (window == viewer && soundEnabled(config)) queueDeathSound(viewer);
      }

      @Override public void historyChanged() {
        withHistory(viewer, ReplayHistoryPanel::localChanged);
      }

      @Override public void received(RecentDeaths.Death entry) {
        withEpochHistory(viewer, panel -> panel.received(entry));
      }

      @Override public void newDeath(RecentDeaths.Death entry) {
        withEpochGame(viewer, () -> replayChat.ready(client, entry));
      }

      @Override public void announcement(HcwNotice notice) {
        withEpochGame(viewer, () -> {
          if (config.hcwAnnouncements() && !onHcw())
            replayChat.announcement(client, notice, now());
        });
      }

      @Override public CompletableFuture<ReplayStats> atDeath(String name) {
        return hiscores.atDeath(name, window == viewer && LIVE_RELAY != null && replayMode == ReplayMode.SHARE);
      }

      @Override public CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death) {
        return showIncomingDeath(viewer, death);
      }

      @Override public void ownDeathSaved(FavoriteReplays.Entry entry) {
        withEpochHistory(viewer, panel -> panel.ownDeathSaved(entry));
      }

      @Override public void deliveryChanged(RecentDeaths.Death entry) {
        withEpochHistory(viewer, panel -> panel.deliveryChanged(entry));
      }

      @Override public void notice(String notice) {
        withEpochGame(viewer, () -> client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", notice, null));
      }
    }, DEVELOPMENT_CAPTURE, KillCamRuntime::now, preview == null ? null : preview.localPair());
    ReplayEngine started = engine;
    camera = new ReplayCamera(started.inbox, started::playRecentDeath,
        position(CAMERA_POSITION_KEY),
        position -> savePosition(CAMERA_POSITION_KEY, position));
    updateDisplay(viewer, started);
    audience = Audience.ALL;
    updateFilters(started);
    started.notices(config.hcwAnnouncements());
    started.setClientRevision(0);
    game.invokeLater(() -> {
      if (engine == started && loggedIn()) {
        started.regularWorld(!onHcw());
        started.setClientRevision(client.getRevision());
      }
    });
    createHistory(engine, favorites, new DownloadedReplays(replayFiles, System::currentTimeMillis));
    restoreReplayMode(true);
    if (DEVELOPMENT_CAPTURE)
      org.slf4j.LoggerFactory.getLogger(KillCamRuntime.class).info("HC Kill Cam development capture ready");
  }

  private BooleanSupplier replayEpoch() {
    ReplayEngine worker = engine;
    if (worker == null) return () -> false;
    long session = worker.session(), generation = worker.captureGeneration();
    return () -> engine == worker && session == worker.session() && generation == worker.captureGeneration();
  }

  private void withEpochGame(ReplayWindow viewer, Runnable action) {
    BooleanSupplier epoch = replayEpoch();
    withGame(viewer, true, () -> { if (epoch.getAsBoolean()) action.run(); });
  }

  private void withEpochHistory(ReplayWindow viewer, Consumer<ReplayHistoryPanel> action) {
    BooleanSupplier epoch = replayEpoch();
    withHistory(viewer, panel -> { if (epoch.getAsBoolean()) action.accept(panel); });
  }

  private void withGame(ReplayWindow viewer, boolean online, Runnable action) {
    game.invokeLater(() -> {
      if (window == viewer && (!online || loggedIn())) action.run();
    });
  }

  private void withHistory(ReplayWindow viewer, Consumer<ReplayHistoryPanel> action) {
    invokeLater(() -> {
      if (viewer != null && window == viewer && history != null) action.accept(history);
    });
  }

  private void createHistory(ReplayEngine worker, FavoriteReplays favorites, DownloadedReplays downloads) {
    invokeLater(() -> {
      if (engine != worker) return;
      history = new ReplayHistoryPanel(worker, favorites, downloads,
          entry -> showIncomingDeath(window, new DeathBroadcast.Death(entry.player, null, Integer.toString(entry.total))),
          death -> playFromHistory(worker, revision -> worker.playHistoryDeath(death, revision)),
          entry -> playFromHistory(worker, revision -> worker.playFavorite(favorites, entry, revision)),
          demo -> playFromHistory(worker, revision -> worker.playDemo(demo, revision)),
          () -> flag(HIDE_DEMOS_KEY),
          hidden -> save(HIDE_DEMOS_KEY, hidden));
      if (LIVE_RELAY != null) {
        history.offerModes(() -> chooseFromHistory(worker, ReplayMode.SHARE),
            () -> chooseFromHistory(worker, ReplayMode.VIEWER_ONLY));
        history.onOpen(() -> {
          if (worker == engine && claimHighlights())
            Prompt.withHighlights(false).show(client.getCanvas(), KillCamPlugin.NAME);
        });
      }
      if (preview != null)
        preview.panel(history, () -> playFromHistory(worker, revision -> worker.playDemo(ReplayDemo.first(), revision)));
      historyButton = NavigationButton.builder()
          .tooltip(KillCamPlugin.NAME)
          .icon(ImageUtil.resizeImage(ImageUtil.loadImageResource(KillCamRuntime.class, "history-icon.png"), 24, 24))
          .panel(history)
          .priority(8)
          .build();
      toolbar.addNavigation(historyButton);
    });
  }

  private void playFromHistory(ReplayEngine worker, IntConsumer play) {
    long session = worker.session();
    game.invokeLater(() -> {
      if (engine != worker || worker.session() != session) return;
      if (loggedIn()) {
        play.accept(client.getRevision());
      } else {
        invokeLater(() -> {
          if (engine == worker && history != null) history.playbackUnavailable();
        });
      }
    });
  }

  private CompletableFuture<Boolean> showIncomingDeath(ReplayWindow viewer, DeathBroadcast.Death death) {
    CompletableFuture<Boolean> result = new CompletableFuture<>();
    game.invokeLater(() -> {
      if (window != viewer || !loggedIn() || !matchesDeathAudience(death.player)) {
        result.complete(false);
        return;
      }
      int minimum = config.minimumTotalLevel();
      result.complete(minimum <= 0 || death.totalLevel >= minimum);
    });
    return result.completeOnTimeout(false, 12, TimeUnit.SECONDS);
  }

  private boolean matchesDeathAudience(String player) {
    Audience current = audience;
    if (current == Audience.ALL) return true;
    if (current.friends && client.isFriended(player, false)) return true;
    ClanSettings clan = current.clan ? client.getClanSettings() : null;
    return clan != null && clan.findMember(player) != null;
  }

  private boolean flag(String key) {
    return Boolean.parseBoolean(setting(key));
  }

  private void migratePreferences() {
    NormalWorlds.migrate(config, this::flag, this::save);
    if (flag("displayMigrated")) return;
    if (config.display() == Display.CAMERA) {
      Display mode = Display.migrate(flag("autoPlayDeathsOptIn"),
          flag("pauseAutomaticReplays"), !"false".equals(setting("cameraNotifications")));
      save(DISPLAY_KEY, mode);
    }
    if (config.audience() == Audience.ALL)
      save(AUDIENCE_KEY,
          Audience.from(flag("friendsDeaths"), flag("clanDeaths")));
    save("displayMigrated", true);
  }

  private void updateDisplay(ReplayWindow viewer, ReplayEngine worker) {
    Display mode = config.display();
    worker.display(mode);
    if (camera != null) viewer.camera(camera, mode == Display.CAMERA);
    stopSound();
  }

  private void stopSound() {
    CustomReplaySound sound = customSound;
    if (sound != null) sound.stop();
  }

  private void updateFilters(ReplayEngine worker) {
    Audience previous = audience;
    audience = config.audience();
    if (audience != previous) {
      worker.audience(audience == Audience.ALL ? null : Set.of());
    }
    worker.filters(deathSources(), config.minimumTotalLevel());
    game.invokeLater(() -> {
      if (worker == engine) refreshAudience(worker);
    });
  }

  private void refreshAudience(ReplayEngine worker) {
    Audience selected = audience;
    if (selected == Audience.ALL) {
      worker.audience(null);
      return;
    }
    nextAudienceRefresh = now() + 15000;
    Set<String> players = new HashSet<>();
    if (loggedIn()) {
      FriendContainer friends = selected.friends ? client.getFriendContainer() : null;
      if (friends != null) for (Friend friend : friends.getMembers())
        if (friend != null && friend.getName() != null) players.add(RecentDeaths.playerKey(friend.getName()));
      ClanSettings clan = selected.clan ? client.getClanSettings() : null;
      if (clan != null) for (var member : clan.getMembers())
        if (member.getName() != null) players.add(RecentDeaths.playerKey(member.getName()));
    }
    if (selected == audience && worker == engine && worker.audience(players)) filtersChanged();
  }

  private synchronized void restoreReplayMode(boolean startup) {
    if (window == null) return;
    long change = ++modeChange;
    ReplayMode saved = ReplayMode.restore(config.shareDeathReplays(), config.viewerOnly(), flag(SHARING_ACCEPTED_KEY));
    boolean renewConsent = config.shareDeathReplays() && saved == ReplayMode.LOCAL;
    applyReplayMode(saved);
    if ((LIVE_RELAY != null || DEVELOPMENT_CAPTURE) && saved == ReplayMode.LOCAL
        && (renewConsent || startup && LIVE_RELAY != null || !flag(MODE_PROMPT_SEEN_KEY))) {
      ReplayWindow viewer = window;
      invokeLater(() -> askInitialSharingConsent(viewer, change));
    }
  }

  private synchronized void chooseFromHistory(ReplayEngine worker, ReplayMode choice) {
    if (worker != engine || window == null || LIVE_RELAY == null || replayMode != ReplayMode.LOCAL) return;
    ReplayWindow viewer = window;
    long change = ++modeChange;
    if (choice == ReplayMode.VIEWER_ONLY) completeModeChange(viewer, change, choice);
    else invokeLater(() -> askModeConsent(viewer, change, choice));
  }

  private boolean claimHighlights() {
    if (LIVE_RELAY == null || flag(ReleaseHighlights.SEEN_KEY)) return false;
    save(ReleaseHighlights.SEEN_KEY, true);
    return true;
  }

  private void askInitialSharingConsent(ReplayWindow viewer, long change) {
    if (!currentModeChange(viewer, change)) return;
    Prompt prompt = claimHighlights() ? Prompt.withHighlights(true)
        : new Prompt(true, LIVE_RELAY != null);
    boolean accepted = prompt.show(client.getCanvas(), SHARING_TITLE);
    completeModeChange(viewer, change, accepted ? ReplayMode.SHARE : ReplayMode.LOCAL);
  }

  private void askModeConsent(ReplayWindow viewer, long change, ReplayMode requested) {
    if (!currentModeChange(viewer, change)) return;
    boolean watching = requested == ReplayMode.VIEWER_ONLY;
    Prompt prompt = watching ? Prompt.viewerOnly()
        : new Prompt(false, LIVE_RELAY != null);
    if (prompt.show(client.getCanvas(), watching ? "Viewer only" : SHARING_TITLE))
      completeModeChange(viewer, change, requested);
  }

  private synchronized boolean currentModeChange(ReplayWindow viewer, long change) {
    return window == viewer && change == modeChange;
  }

  private synchronized void completeModeChange(ReplayWindow viewer, long change, ReplayMode mode) {
    if (!currentModeChange(viewer, change)) return;
    ++modeChange;
    SharingNotice.recordChoice(LIVE_RELAY != null, mode == ReplayMode.SHARE, this::save);
    save(MODE_PROMPT_SEEN_KEY, true);
    applyReplayMode(mode);
  }

  private void applyReplayMode(ReplayMode mode) {
    boolean share = mode == ReplayMode.SHARE;
    boolean watch = mode == ReplayMode.VIEWER_ONLY;
    replayMode = mode;
    hiscores.cancel();
    ReplayEngine worker = engine;
    if (worker != null) {
      captureModeReady = -1;
      worker.setRelayMode(http, mode == ReplayMode.LOCAL ? null : LIVE_RELAY, share, favorites);
      long generation = worker.captureGeneration();
      filtersChanged();
      game.invokeLater(() -> {
        if (engine == worker && replayMode == mode && generation == worker.captureGeneration()) {
          clearCapture(false);
          loss.reset();
          iron.reset();
          recordingDeathPlayer = null;
          if (watch) bankValue.stop();
          else if (share && LIVE_RELAY != null) bankValue.refreshIfNeeded();
          else bankValue.cancelRefresh();
          captureModeReady = generation;
        }
      });
    }
    syncModeSettings();
  }

  private void syncModeSettings() {
    boolean share = replayMode == ReplayMode.SHARE;
    boolean watch = replayMode == ReplayMode.VIEWER_ONLY;
    writingReplayMode = true;
    boolean refresh = false;
    try {
      if (config.shareDeathReplays() != share) {
        save(SHARING_KEY, share);
        refresh = true;
      }
      if (config.viewerOnly() != watch) {
        save(VIEWER_ONLY_KEY, watch);
        refresh = true;
      }
    } finally {
      writingReplayMode = false;
    }
    if (refresh) invokeLater(() -> events.post(new ExternalPluginsChanged()));
  }

  private synchronized void onReplayModeToggle(String key, String value) {
    if (writingReplayMode || engine == null) return;
    ReplayMode changed = SHARING_KEY.equals(key) ? ReplayMode.SHARE : ReplayMode.VIEWER_ONLY;
    boolean enabled = Boolean.parseBoolean(value);
    if (enabled == (changed == replayMode)) return;
    ReplayMode requested = enabled ? changed : ReplayMode.LOCAL;
    long change = ++modeChange;
    if (requested.needsConfirmationFrom(replayMode, LIVE_RELAY != null)) {
      ReplayWindow viewer = window;
      syncModeSettings();
      invokeLater(() -> askModeConsent(viewer, change, requested));
      return;
    }
    if (replayMode == ReplayMode.SHARE) SharingNotice.recordChoice(LIVE_RELAY != null, false, this::save);
    applyReplayMode(requested);
    save(MODE_PROMPT_SEEN_KEY, true);
  }

  @Subscribe
  public void onProfileChanged(ProfileChanged e) {
    game.invokeLater(bankValue::stop);
    ReplayWindow viewer = window;
    migratePreferences();
    if (viewer != null) {
      viewer.setReplayArea(config.replayArea());
      viewer.setReplayStyle(config.replayStyle());
      viewer.setReplayVolume(config.replayGameSounds(), config.replayVolume());
      viewer.restoreCameraLocation(position(CAMERA_POSITION_KEY));
    }
    withHistory(viewer, ReplayHistoryPanel::updateDemoVisibility);
    ReplayEngine worker = engine;
    if (worker != null && viewer != null) {
      updateDisplay(viewer, worker);
      updateFilters(worker);
      worker.notices(config.hcwAnnouncements());
      game.invokeLater(replayChat::stopAnnouncements);
    }
    restoreReplayMode(false);
  }

  @FunctionalInterface
  interface PluginDirectory {
    Filepath get() throws java.io.IOException;
  }

  synchronized void stop() {
    ReplayWindow viewer = window;
    window = null;
    replayChat = new ReplayChat();
    hiscores.cancel();
    ReplayEngine previous = engine;
    engine = null;
    if (previous != null) previous.close();
    CustomReplaySound sound = customSound;
    customSound = null;
    if (sound != null) sound.close();
    if (viewer != null) {
      viewer.close();
      keys.unregisterKeyListener(viewer);
      mouse.unregisterMouseListener(viewer);
      mouse.unregisterMouseWheelListener(viewer);
      mouse.unregisterMouseListener(pov);
      mouse.unregisterMouseWheelListener(pov);
      pov.reset();
      overlays.remove(viewer);
    }
    NavigationButton button = historyButton;
    ReplayHistoryPanel panel = history;
    historyButton = null;
    history = null;
    invokeLater(() -> {
      if (button != null) toolbar.removeNavigation(button);
      if (panel != null) panel.close();
    });
    game.invokeLater(() -> {
      if (engine == null) {
        bankValue.stop();
        clearCapture(false);
        loss.reset();
        recordingDeathPlayer = null;
      }
    });
  }

  private void filtersChanged() {
    withHistory(window, ReplayHistoryPanel::filtersChanged);
  }

  private void resetScene() {
    crowd.reset();
    arena.reset();
    loot.reset();
  }

  private void clearCapture(boolean loading) {
    if (!loading) {
      captureAcks.clear();
      nextCaptureWarning = 0;
      pov.reset();
      lastHcwName = null;
      lastHcwZeroAt = -1;
      loadDeath = false;
    }
    if (preview != null) {
      preview.lastHp = -1;
      preview.itemsChanged = true;
    }
    skills = null;
    skillUpdate = true;
    projectiles.reset();
    resetScene();
    opponent = null;
    lastPlayer = lastOpponent = null;
    lastLook = null;
    lastInstance = null;
    lastOverheads = null;
    lastOpponentId = -1;
  }

  static boolean soundEnabled(KillCamConfig config) {
    return config.display() != Display.NONE && config.soundVolume() > 0
        && config.replaySound() != ReplaySound.OFF;
  }

  private void queueDeathSound(ReplayWindow target) {
    BooleanSupplier epoch = replayEpoch();
    int volume = Math.max(0, Math.min(100, config.soundVolume()));
    if (volume == 0) return;
    ReplaySound selection = config.replaySound();
    if (selection == ReplaySound.CUSTOM_FILE) {
      CustomReplaySound custom = customSound;
      if (window == target && custom != null && epoch.getAsBoolean()) {
        custom.play(setting(CUSTOM_SOUND_FILE_KEY), volume);
      }
      return;
    }
    int sound = selection.id;
    if (sound < 0) return;
    int gameVolume = Math.max(1, Math.round(SoundEffectVolume.HIGH * volume / 100f));
    long deadline = now() + 3000;
    game.invokeLater(() -> {
      if (window != target || !epoch.getAsBoolean() || now() >= deadline || !soundEnabled(config)
          || selection != config.replaySound()) return true;
      IndexDataBase archive = client.getIndex(IndexType.SOUNDEFFECTS.getNumber());
      if (archive == null || archive.loadData(sound, 0) == null) {
        return false;
      }
      gameEffects.alert(client, sound, gameVolume);
      return true;
    });
  }

  private void chooseSoundFile(ReplayWindow target, String previous) {
    invokeLater(() -> {
      CustomReplaySound sound = customSound;
      if (window != target || sound == null || config.replaySound() != ReplaySound.CUSTOM_FILE) return;
      String fallback = previous == null || "CHOOSE_FILE".equals(previous)
          ? ReplaySound.ICE_BARRAGE.name() : previous;
      List<Filepath> files = new Filepath.Chooser()
          .setIsOpen().setAcceptsFiles().setDialogTitle("Choose replay sound")
          .addExtensionFilter("Audio files (WAV, AIFF, AU)", "wav", "wave", "aiff", "aif", "au")
          .showDialog(client.getCanvas());
      if (window != target || config.replaySound() != ReplaySound.CUSTOM_FILE) return;
      if (files == null || files.isEmpty()) {
        save(REPLAY_SOUND_KEY, fallback);
        return;
      }
      sound.importFile(files.get(0)).whenComplete((saved, error) -> invokeLater(() -> {
        if (window != target || config.replaySound() != ReplaySound.CUSTOM_FILE) return;
        if (error == null) {
          save(CUSTOM_SOUND_FILE_KEY, saved);
        } else {
          save(REPLAY_SOUND_KEY, fallback);
          JOptionPane.showMessageDialog(client.getCanvas(), "Choose a readable WAV, AIFF or AU sound file up to 2 MB.",
              KillCamPlugin.NAME, JOptionPane.WARNING_MESSAGE);
        }
      }));
    });
  }

  private int deathSources() {
    return (config.watchHcw() ? ReplayDetails.HCW : 0) | config.normalWorlds().sources;
  }

  @Subscribe
  public void onConfigChanged(ConfigChanged e) {
    if (!CONFIG_GROUP.equals(e.getGroup())) return;
    ReplayWindow viewer = window;
    if (viewer == null) return;
    String key = e.getKey();
    if (ANNOUNCEMENTS_KEY.equals(key)) {
      boolean enabled = config.hcwAnnouncements();
      if (engine != null) engine.notices(enabled);
      if (!enabled) game.invokeLater(replayChat::stopAnnouncements);
      return;
    }
    if ("watchHcw".equals(key) || NORMAL_WORLDS_KEY.equals(key) || MINIMUM_TOTAL_LEVEL_KEY.equals(key)
        || AUDIENCE_KEY.equals(key)) {
      if (engine != null) updateFilters(engine);
      filtersChanged();
      return;
    }
    if (REPLAY_AREA_KEY.equals(key)) {
      viewer.setReplayArea(config.replayArea());
    } else if (REPLAY_STYLE_KEY.equals(key)) {
      viewer.setReplayStyle(config.replayStyle());
    } else if (REPLAY_GAME_SOUNDS_KEY.equals(key) || REPLAY_VOLUME_KEY.equals(key)) {
      viewer.setReplayVolume(config.replayGameSounds(), config.replayVolume());
    } else if (CAMERA_POSITION_KEY.equals(key)) {
      viewer.restoreCameraLocation(position(CAMERA_POSITION_KEY));
    } else if (DISPLAY_KEY.equals(key)) {
      if (engine != null) updateDisplay(viewer, engine);
    } else if (REPLAY_SOUND_KEY.equals(key)) {
      stopSound();
      if (ReplaySound.CUSTOM_FILE.name().equals(e.getNewValue())) {
        chooseSoundFile(viewer, e.getOldValue());
      }
    } else if (SOUND_VOLUME_KEY.equals(key) && config.soundVolume() == 0) {
      stopSound();
    } else if (SHARING_KEY.equals(key) || VIEWER_ONLY_KEY.equals(key)) {
      onReplayModeToggle(key, e.getNewValue());
    }
  }

  @Subscribe
  public void onResizeableChanged(ResizeableChanged event) {
    if (window != null) window.setFixed(!event.isResized());
  }

  @Subscribe
  public void onItemContainerChanged(ItemContainerChanged event) {
    if (event.getContainerId() == InventoryID.INV || event.getContainerId() == InventoryID.WORN) {
      pov.itemsChanged();
      if (preview != null) preview.itemsChanged = true;
    }
    if (event.getContainerId() != InventoryID.BANK || replayMode == ReplayMode.VIEWER_ONLY
        || !loggedIn()) return;
    boolean hcw = onHcw();
    if (!hcw && !DEVELOPMENT_CAPTURE) return;
    Player player = client.getLocalPlayer();
    if (player != null && player.getName() != null) {
      bankValue.remember(player.getName(), event.getItemContainer(), hcw, replayMode == ReplayMode.SHARE && LIVE_RELAY != null);
    }
  }

  @Subscribe
  public void onPostMenuSort(PostMenuSort event) {
    ReplayEngine worker = engine;
    if (worker == null || !worker.hasRecentDeaths()) return;
    Widget chat = client.getWidget(InterfaceID.Chatbox.SCROLLAREA);
    if (chat == null || chat.isHidden()) return;
    net.runelite.api.Point mouse = client.getMouseCanvasPosition();
    int x = mouse.getX(), y = mouse.getY();
    if (!chat.getBounds().contains(x, y)) return;
    // ChatBuilder: four dynamic children/row; system text first (199), player sender/body (203).
    Widget[] parts = chat.getChildren();
    if (parts == null) return;
    for (int i = 0; i < parts.length; i += 4) {
      Widget first = parts[i], second = i + 1 < parts.length ? parts[i + 1] : null;
      boolean hasBody = second != null && !second.isHidden();
      Widget line = hasBody ? second : first;
      if (line == null || (!hasBody && line.isHidden()) || !line.getBounds().contains(x, y)) continue;
      if (hasBody && first != null && !first.isHidden() && !DeathBroadcast.plain(first.getText()).isBlank()) return;
      String text = line.getText();
      if (text == null || (!text.contains("Click") && !text.contains("killed"))) return;
      var linked = replayChat.match(text, now());
      if (linked != null) {
        playAction(worker, linked, true);
        return;
      }
      var messages = client.getChatLineMap();
      int revision = client.getRevision();
      RecentDeaths.Death death = DeathBroadcast.matching(text,
          messages.get(ChatMessageType.BROADCAST.getType()), worker, revision);
      if (death == null) death = DeathBroadcast.matching(text,
          messages.get(ChatMessageType.GAMEMESSAGE.getType()), worker, revision);
      if (death != null) playAction(worker, death.id, config.display() == Display.CAMERA);
      return;
    }
  }

  private void playAction(ReplayEngine worker, UUID id, boolean manual) {
    Menu menu = client.getMenu();
    int index = -1;
    if (!manual) {
      MenuEntry[] entries = menu.getMenuEntries();
      if (Arrays.stream(entries).anyMatch(entry -> entry.getType() != MenuAction.CANCEL))
        index = Math.min(1, entries.length - 1);
    }
    menu.createMenuEntry(index)
        .setOption("Play Kill Cam")
        .setType(MenuAction.RUNELITE)
        .setForceLeftClick(manual)
        .onClick(entry -> {
          if (engine == worker) worker.playRecentDeath(id);
        });
  }

  private boolean eligible() {
    Player player = client.getLocalPlayer();
    ReplayEngine worker = engine;
    return worker != null && captureModeReady == worker.captureGeneration()
        && loggedIn() && player != null
        && (preview != null || onHcw()
            || iron.source(player.getName(),client.getWorld(),now()) != 0
            || (now() <= recordingDeathUntil && recordingDeathPlayer != null
                && recordingDeathPlayer.equals(player.getName())));
  }

  @Subscribe
  public void onCommandExecuted(CommandExecuted event) {
    ReplayEngine worker = engine;
    if (worker == null || !loggedIn()) return;
    if (preview != null && "killcamtest".equalsIgnoreCase(event.getCommand())) {
      int kind = preview.command(event.getArguments(), client, worker, deathSources());
      if (kind != 0) {
        Sample sample = new Sample();
        sample.test = true;
        sample.kind = kind;
        observe(sample, null, null, false);
      }
      return;
    }
    if ("killcamdemo".equalsIgnoreCase(event.getCommand())) {
      String[] args = event.getArguments();
      ReplayDemo demo = args.length == 1 ? ReplayDemo.named(args[0]) : null;
      if (args.length == 0 || demo != null) worker.playDemo(demo, client.getRevision());
      else client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
          "Usage: ::killcamdemo [cg|doom|obor|entrana]", null);
      return;
    }
    Player player = client.getLocalPlayer();
    if (player != null && player.getName() != null && "deathreplay".equalsIgnoreCase(event.getCommand())) {
      worker.playLatestDeath(replayMode == ReplayMode.LOCAL ? player.getName() : null, client.getRevision());
    }
  }

  static class ActorData {
    int x, y, yaw, seq, frame;
    int playerBar = -1;
    int barDelay, previousBar;
    MotionData motion;
    ReplayPrecision.Spot[] spots;

    int barAt(int elapsed) { return elapsed < barDelay ? previousBar : playerBar; }

    private ActorData copy() {
      ActorData a = new ActorData();
      a.x = x; a.y = y; a.yaw = yaw; a.seq = seq; a.frame = frame;
      a.motion = motion; a.spots = spots;
      return a;
    }

    ActorData coarse() {
      ActorData a = copy();
      a.motion = null;
      return a;
    }

    ActorData withBar(int fill, int delay, int before) {
      ActorData a = copy();
      a.playerBar = fill;
      a.barDelay = delay;
      a.previousBar = before;
      return a;
    }

    static ActorData from(Actor a, boolean precise) {
      ActorData d = new ActorData();
      LocalPoint point = a.getLocalLocation();
      WorldView view = a.getWorldView();
      WorldPoint p = renderedTile(a.getWorldLocation(), point, view);
      d.x = p.getX();
      d.y = p.getY();
      d.yaw = a.getCurrentOrientation() & 2047;
      int seq = a.getAnimation();
      d.seq = seq >= 0 ? seq : a.getPoseAnimation();
      d.frame = Math.max(0, seq >= 0 ? a.getAnimationFrame() : a.getPoseAnimationFrame());
      if (precise && point != null && view != null) {
        int movement = seq >= 0 ? a.getPoseAnimation() : d.seq;
        int mask = Perspective.LOCAL_TILE_SIZE - 1;
        d.motion = new MotionData(point.getX() & mask, point.getY() & mask,
            seq >= 0 && movement != a.getIdlePoseAnimation() ? movement : -1,
            seq >= 0 ? Math.max(0, a.getPoseAnimationFrame()) : d.frame, seq >= 0);
      }
      return d;
    }

    boolean changedFrom(ActorData previous) {
      if (previous == null || x != previous.x || y != previous.y || seq != previous.seq) return true;
      if (motion == null) return previous.motion != null;
      return yaw != previous.yaw || frame != previous.frame || !motion.sameAs(previous.motion);
    }

    float preciseX() { return x + motion.x / (float) Perspective.LOCAL_TILE_SIZE; }
    float preciseY() { return y + motion.y / (float) Perspective.LOCAL_TILE_SIZE; }
  }

  static final class MotionData {
    final int x, y, movement, frame;
    final boolean action;

    MotionData(int x, int y, int movement, int frame, boolean action) {
      this.x = x;
      this.y = y;
      this.movement = movement;
      this.frame = movement < 0 ? 0 : frame;
      this.action = action;
    }

    boolean sameAs(MotionData other) {
      return other != null && x == other.x && y == other.y && movement == other.movement
          && frame == other.frame && action == other.action;
    }
  }

  static WorldPoint renderedTile(Actor actor) {
    return renderedTile(actor.getWorldLocation(), actor.getLocalLocation(), actor.getWorldView());
  }

  private static WorldPoint renderedTile(WorldPoint server, LocalPoint point, WorldView view) {
    return point == null || view == null
        ? server
        : WorldPoint.fromLocal(view, point.getX(), point.getY(), server.getPlane());
  }

  static int resolvedNpcModel(NPC npc) {
    NPCComposition base = npc.getComposition();
    if (base == null || base.getConfigs() == null) return npc.getId();
    NPCComposition current = npc.getTransformedComposition();
    return current == null ? -1 : current.getId();
  }

  static class NpcData {
    int id, hp, scale;
    int index = -1, crowdKey = -1;
    ActorData actor;
  }

  static class ShotData {
    int id, dx, dy, delay, duration;
    boolean outgoing;
  }

  static class State {
    int hitPlayer = -1;
    ActorData actor;
    NpcData npc;
    int[] camera;
    int hp, max_hp;
    int[] hit;
    ShotData shot;
    boolean visible = true;
  }

  static class Sample implements Cloneable {
    long time = Long.MIN_VALUE;
    boolean sceneCut;

    Sample at(long time) { return project(time, state, false); }

    Sample project(long time, State state, boolean cut) {
      if (this.time == time && this.state == state && sceneCut == cut) return this;
      try {
        Sample copy = (Sample) super.clone();
        copy.time = time;
        copy.state = state;
        copy.sceneCut = cut;
        return copy;
      } catch (CloneNotSupportedException impossible) {
        throw new AssertionError(impossible);
      }
    }

    boolean sameSession(Sample other) {
      return other.world == world && other.revision == revision && other.name.equals(name);
    }

    boolean sameMap(Sample other) {
      ActorData a = state.actor, b = other.state.actor;
      if (plane != other.plane || Math.abs(a.x - b.x) > 24 || Math.abs(a.y - b.y) > 24) return false;
      return ReplayInstance.sameWindow(a.x, a.y, chunks, instance, b.x, b.y, other.chunks, other.instance);
    }

    void captureInstance(WorldView view, ReplayInstance previous) {
      instance = ReplayInstance.capture(view, plane, state.actor.x, state.actor.y, previous);
      chunks = instance == null ? null : instance.legacy;
    }

    ReplayClip.Location location(int offset) {
      return new ReplayClip.Location(offset, plane, state.actor.x, state.actor.y, chunks, instance);
    }

    PovTrack.Buffer pov;
    int world, plane, revision;
    int[] chunks;
    ReplayInstance instance;
    String name;
    CacheRequest.Look look;
    ReplayCrowd.Observation[] crowd;
    ReplayCrowd.Shot crowdShot;
    List<ReplayLoot.Stack> loot = List.of();
    ReplayArena.Snapshot arena = ReplayArena.Snapshot.EMPTY;
    boolean devCapture, test, rich, devChatDeath;

    boolean ordinaryDev() {
      return devCapture && !hcw && kind == ReplayDetails.HCW && !test;
    }
    State state = new State();
    OverheadData overheads;
    ReplayStats stats;
    ReplayItems items;
    int pkVictimTotalLevel;
    String fallenOpponent;
    LocalBankValue.Report bank;
    boolean hcw, death, deathDuringLoad;
    int kind = ReplayDetails.HCW;
    ReplayLevels.State levels;
  }

  static class OverheadData {
    private static final int[][] EMPTY = new int[0][];
    int[][] player, npc;
    boolean player_bar;

    static OverheadData capture(Player player, NPC opponent) {
      OverheadData data = new OverheadData();
      HeadIcon prayer = player.getOverheadIcon();
      int skull = player.getSkullIcon();
      List<int[]> head = new ArrayList<>(2);
      if (prayer != null) head.add(new int[] {SpriteID.HEADICONS_PRAYER, prayer.ordinal()});
      if (skull >= 0 && skull <= 255) head.add(new int[] {SpriteID.HEADICONS_PK, skull});
      data.player = head.isEmpty() ? EMPTY : head.toArray(EMPTY);
      data.player_bar = player.getHealthRatio() >= 0;
      data.npc = EMPTY;
      if (opponent != null) {
        int[] archives = opponent.getOverheadArchiveIds();
        short[] frames = opponent.getOverheadSpriteIds();
        if (archives != null && frames != null) {
          List<int[]> icons = new ArrayList<>();
          for (int i = 0; i < Math.min(archives.length, frames.length) && icons.size() < 8; i++) {
            if (archives[i] >= 0 && archives[i] <= 65535 && frames[i] >= 0 && frames[i] <= 255)
              icons.add(new int[] {archives[i], frames[i]});
          }
          if (!icons.isEmpty()) data.npc = icons.toArray(EMPTY);
        }
      }
      return data;
    }

    boolean changedFrom(OverheadData previous) {
      return previous == null
          || player_bar != previous.player_bar
          || !Arrays.deepEquals(player, previous.player)
          || !Arrays.deepEquals(npc, previous.npc);
    }
  }

  private void observe(boolean death) {
    Sample sample = new Sample();
    sample.death = death;
    observe(sample, null, null, false);
  }

  private void observe(Sample s, DeathBroadcast.Death pk, Player hitPlayer, boolean ownHit) {
    ReplayEngine worker = engine;
    if (worker == null) return;
    long generation = worker.captureGeneration(), session = worker.session();
    if (!eligible() || generation != captureModeReady) return;
    long t = now();
    boolean pkSnapshot = pk != null || s.fallenOpponent != null;
    boolean death = s.death;
    State d = s.state;
    if (worker == null || !worker.captureDue(t, death || s.test || pkSnapshot
        || d.hit != null || d.shot != null || s.crowdShot != null)) return;
    Player p = client.getLocalPlayer();
    if (p.getPlayerComposition() == null) return;
    boolean npcHit = d.hit != null && ReplayClip.npcHit(d.hit);
    if (!npcHit && d.shot == null && p.getInteracting() instanceof NPC) opponent = (NPC) p.getInteracting();
    if (opponent != null && p.getWorldLocation().distanceTo(opponent.getWorldLocation()) > 24)
      opponent = null;
    if (npcHit && opponent == null) return;
    if (opponent == null && p.getWorldView() != null && t >= nextOpponentSearch) {
      nextOpponentSearch = t + 200;
      for (NPC n : p.getWorldView().npcs())
        if (n.getInteracting() == p) {
          opponent = n;
          break;
        }
    }
    s.name = p.getName();
    if (s.name == null) return;
    s.world = client.getWorld();
    s.revision = client.getRevision();
    s.plane = p.getWorldLocation().getPlane();
    s.hcw = onHcw();
    s.deathDuringLoad = loadDeath && s.hcw && loss.matches(s.name, s.world) && loss.needsMarker(t);
    s.devCapture = preview != null;
    if (captureRealView() && pov.matches(p, client.getWorld())) s.pov = pov.recording();
    s.rich = true;
    int ironKind = iron.source(s.name,s.world,t);
    if (!s.test && !s.hcw && ironKind != 0) s.kind = ironKind;
    int hp = Math.max(0, client.getBoostedSkillLevel(Skill.HITPOINTS));
    if (s.ordinaryDev() && hp == 0 && preview.lastHp > 0) death = true;
    s.death = death && (s.hcw || ironKind != 0 || s.ordinaryDev());
    if (skills == null || skillUpdate || death || s.test || pkSnapshot) {
      skills = SkillTab.capture(client,skills,s.death && !s.hcw);
      skillUpdate = false;
    }
    s.levels = skills;
    if (s.death || s.test || pkSnapshot) s.stats = ReplayStats.capture(client);
    if (s.ordinaryDev()) s.items = preview.items(client, s.death);
    else if (s.death || s.test || pkSnapshot) s.items = captureItems(client);
    if (pk != null) s.pkVictimTotalLevel = pk.totalLevel;
    if ((s.death || s.test) && replayMode != ReplayMode.VIEWER_ONLY)
      s.bank = bankValue.reportFor(s.name, s.hcw);
    s.look = ReplayCrowdCapture.reuseLook(p.getPlayerComposition(), lastLook);
    if (d.actor == null) d.actor = ActorData.from(p, true);
    s.captureInstance(p.getWorldView(), s.death || s.test || pkSnapshot ? null : lastInstance);
    d.hp = hp;
    d.max_hp = client.getRealSkillLevel(Skill.HITPOINTS);
    d.camera = ReplayClip.standardCamera();
    s.overheads = OverheadData.capture(p, opponent);
    if (!s.overheads.changedFrom(lastOverheads)) s.overheads = lastOverheads;
    int opponentModel = opponent == null ? -1 : resolvedNpcModel(opponent);
    if (opponentModel >= 0) {
      NpcData n = new NpcData();
      n.id = opponentModel;
      n.hp = opponent.getHealthRatio();
      n.scale = opponent.getHealthScale();
      n.actor = ActorData.from(opponent, true);
      if (n.actor.motion != null) n.index = opponent.getIndex();
      d.npc = n;
    }
    if (opponent != null && opponentModel != lastOpponentId || hitPlayer != null && !ownHit)
      crowd.sampleChanged();
    s.crowd = crowd.sample(p, opponent, d.npc, t, client.getGameCycle(), ownHit ? hitPlayer : null);
    if (hitPlayer != null) {
      d.hitPlayer = crowd.playerTarget(hitPlayer, s.crowd);
      if (d.hitPlayer < 0) return;
    }
    if (d.npc != null) d.npc.crowdKey = crowd.key(opponent);
    s.arena = arena.current();
    s.loot = loot.sample(p.getWorldView(), s.plane, d.actor.x, d.actor.y);
    s.time = t;
    boolean lossMarker = s.death && !s.ordinaryDev();
    Consumer<Boolean> acknowledgement = lossMarker ? captureAck(worker, ok -> {
      if (s.hcw) loss.markerResult(t, ok);
      else iron.markerResult(t, ok);
    }) : null;
    if (engine == worker && worker.observe(t, s, pk == null ? null : pk.player, acknowledgement, generation, session)) {
      acceptedHcwSample(t, s);
      if (preview != null) preview.lastHp = s.ordinaryDev() ? hp : -1;
      if (lossMarker) {
        recordingDeathPlayer = s.name;
        recordingDeathUntil = t + ReplayClip.AFTER;
        if (s.hcw) loss.markerQueued(t);
        else {
          iron.marked(t);
          iron.markerQueued(t);
        }
      }
      if (!s.hcw && iron.marked()) iron.health(s.name, s.world, hp);
      lastPlayer = d.actor;
      lastLook = s.look;
      lastInstance = s.instance;
      lastOverheads = s.overheads;
      lastOpponent = d.npc == null ? null : d.npc.actor;
      lastOpponentId = d.npc == null ? -1 : d.npc.id;
    }
  }

  private Consumer<Boolean> captureAck(ReplayEngine worker, Consumer<Boolean> result) {
    long session = worker.session(), generation = worker.captureGeneration();
    return ok -> captureAcks.add(() -> {
      if (engine == worker && session == worker.session() && generation == worker.captureGeneration()) result.accept(ok);
    });
  }

  private void applyCaptureAcks() {
    Runnable ack;
    while ((ack = captureAcks.poll()) != null) ack.run();
  }

  void acceptedHcwSample(long t, Sample s) {
    if (s.death || !s.deathDuringLoad) loadDeath = false;
    if (!s.hcw || !s.name.equals(lastHcwName) || s.world != lastHcwWorld || s.revision != lastHcwRevision)
      lastHcwZeroAt = -1;
    lastHcwName = s.hcw ? s.name : null;
    if (!s.hcw) return;
    lastHcwWorld = s.world;
    lastHcwRevision = s.revision;
    lastHcwAt = t;
    if (s.state.hp == 0) lastHcwZeroAt = t;
    if (s.death) loss.marked(t, lastHcwZeroAt >= 0 && t >= lastHcwZeroAt
        && t - lastHcwZeroAt <= ReplayRecorder.LOAD_GRACE_MS);
    loss.health(s.name, s.world, s.state.hp);
  }

  static ReplayItems captureItems(Client client) {
    var inventory = container(client.getItemContainer(InventoryID.INV), null);
    var equipment = container(client.getItemContainer(InventoryID.WORN), ReplayItems.WORN);
    return inventory == null && equipment == null ? null : new ReplayItems(inventory, equipment);
  }

  private static ReplayItems.Stack[] container(ItemContainer container, int[] slots) {
    if (container == null) return null;
    var stacks = new ReplayItems.Stack[slots == null ? ReplayItems.CAPACITY : slots.length];
    for (int i = 0; i < stacks.length; i++) {
      int slot = slots == null ? i : slots[i];
      if (slot >= container.size()) continue;
      Item item = container.getItem(slot);
      if (item != null && item.getId() >= 0 && item.getId() <= ReplayItems.MAX_ID && item.getQuantity() > 0)
        stacks[i] = new ReplayItems.Stack(item.getId(), item.getQuantity());
    }
    return stacks;
  }

  @Subscribe
  public void onStatChanged(StatChanged event) {
    skillUpdate = true;
    if (preview != null && (preview.lastHp > 0 || client.getGameState() == LOADING)
        && event.getSkill() == Skill.HITPOINTS
        && event.getBoostedLevel() == 0) localDeathSignal(false);
  }

  private void updateIron(boolean deathCallback) {
    Player p = client.getLocalPlayer();
    if (p == null || !loggedIn()) return;
    if (onHcw()) { iron.reset(); return; }
    long t = now();
    String name = p.getName();
    int world = client.getWorld();
    boolean nextDeath = iron.marked() && iron.nextDeath(name, world, client.getBoostedSkillLevel(Skill.HITPOINTS), t);
    iron.update(name, world, client.getAccountType(),
        client.getVarbitValue(net.runelite.api.gameval.VarbitID.GIM_HARDCORE_DEATHS), t);
    if (nextDeath && !deathCallback) observe(true);
    t = now();
    long marker = iron.ready(t);
    ReplayEngine worker = engine;
    if (worker != null && marker >= 0 && worker.confirm(t, marker,
        captureAck(worker, ok -> iron.confirmResult(marker, ok)))) iron.confirmQueued(marker);
  }

  @Subscribe
  public void onGameTick(GameTick e) {
    applyCaptureAcks();
    replayChat.expire(now());
    skillUpdate = true;
    updateIron(false);
    ReplayEngine worker = engine;
    if (worker != null && audience != Audience.ALL && now() >= nextAudienceRefresh)
      refreshAudience(worker);
    if (worker != null) {
      Player player = client.getLocalPlayer();
      if (preview != null || replayMode != ReplayMode.LOCAL)
        worker.localPlayerName(player == null ? null : player.getName());
      if (loss.active(now()) && player != null && loss.matches(player.getName(), client.getWorld()))
        advanceLoss(worker);
    }
    projectiles.retire(client.getGameCycle());
    observe(false);
  }

  static int motionInterval(Player player, NPC opponent) {
    if (player.getInteracting() != null || player.getHealthRatio() >= 0
        || opponent != null && opponent.getInteracting() == player) return 0;
    return 40;
  }

  private boolean captureRealView() {
    return DEVELOPMENT_CAPTURE && preview != null || replayMode.recordsRealView();
  }

  @Subscribe(priority = -10000)
  public void onSoundEffectPlayed(SoundEffectPlayed e) {
    if (captureRealView() && pov.ready() && !gameEffects.emitting()) pov.effects.sound(e, now());
  }

  @Subscribe(priority = -10000)
  public void onAreaSoundEffectPlayed(AreaSoundEffectPlayed e) {
    if (captureRealView() && pov.ready() && !gameEffects.emitting()) pov.effects.area(e, now());
  }

  @Subscribe
  public void onClientTick(ClientTick e) {
    applyCaptureAcks();
    long t = now();
    ReplayEngine worker = engine;
    if (worker == null) return;
    if (t >= nextCaptureWarning && loggedIn()) {
      String warning = worker.takeCaptureWarning();
      if (warning != null) {
        nextCaptureWarning = t + 5000;
        client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", warning, null);
      }
    }
    projectiles.beginTick();
    ReplayWindow viewer = window;
    if (captureRealView() && !worker.lowOnMemory() && eligible()) {
      pov.tick(client,t,viewer!=null && viewer.pointerOverReplay());
    } else if (pov.ready()) pov.suspend(t);
    ReplayEffects.Timeline track = viewer == null ? null : viewer.effects();
    if (track != null && loggedIn()) gameEffects.tick(client, track, viewer.replayVolume(), t);
    if (projectiles.pending() != 0) projectiles.retry(eligible() ? client.getLocalPlayer() : null, client.getGameCycle());
    boolean detailed = !worker.lowOnMemory();
    if (detailed && t >= nextMotion && eligible()) {
      Player player = client.getLocalPlayer();
      nextMotion = t + motionInterval(player, opponent);
      int opponentModel = opponent == null ? -1 : resolvedNpcModel(opponent);
      boolean arenaChanged = false;
      if (t >= nextArena) {
        nextArena = t + 100;
        arenaChanged = arena.sample(client, player, opponent);
        boolean zulrah = ReplayCrowdCapture.zulrah(opponent) || ReplayCrowdCapture.zulrah(player.getInteracting());
        if (zulrah || player.getInteracting() != null) projectiles.fallback(client, player, zulrah);
      }
      ActorData motion = ActorData.from(player, true);
      if (arenaChanged || loot.dirty() || crowd.needsSample(t) || motion.changedFrom(lastPlayer)
          || OverheadData.capture(player, opponent).changedFrom(lastOverheads)
          || opponentModel != lastOpponentId
          || (opponentModel >= 0 && ActorData.from(opponent, true).changedFrom(lastOpponent))) {
        Sample sample = new Sample();
        sample.state.actor = motion;
        observe(sample, null, null, false);
      }
    }
    if (t - lastPulse < 80) return;
    lastPulse = t;
    worker.pulse(t);
  }

  @Subscribe
  public void onItemSpawned(ItemSpawned event) { loot.changed(event.getTile()); }

  @Subscribe
  public void onItemDespawned(ItemDespawned event) { loot.changed(event.getTile()); }

  @Subscribe
  public void onItemQuantityChanged(ItemQuantityChanged event) { loot.changed(event.getTile()); }

  private void changedObject(TileObject object) {
    if (eligible()) arena.sceneObjectChanged(object);
  }

  @Subscribe
  public void onGameObjectSpawned(GameObjectSpawned e) {
    changedObject(e.getGameObject());
  }

  @Subscribe
  public void onGameObjectDespawned(GameObjectDespawned e) {
    changedObject(e.getGameObject());
  }

  @Subscribe
  public void onGroundObjectSpawned(GroundObjectSpawned e) {
    changedObject(e.getGroundObject());
  }

  @Subscribe
  public void onGroundObjectDespawned(GroundObjectDespawned e) {
    changedObject(e.getGroundObject());
  }

  @Subscribe
  public void onWallObjectSpawned(WallObjectSpawned e) {
    changedObject(e.getWallObject());
  }

  @Subscribe
  public void onWallObjectDespawned(WallObjectDespawned e) {
    changedObject(e.getWallObject());
  }

  @Subscribe
  public void onDecorativeObjectSpawned(DecorativeObjectSpawned e) {
    changedObject(e.getDecorativeObject());
  }

  @Subscribe
  public void onDecorativeObjectDespawned(DecorativeObjectDespawned e) {
    changedObject(e.getDecorativeObject());
  }

  @Subscribe
  public void onAnimationChanged(AnimationChanged e) {
    Player local = client.getLocalPlayer();
    if (local == null || !eligible()) return;
    Actor actor = e.getActor();
    if (actor instanceof Player && actor != local
        && (actor.getInteracting() == local || local.getInteracting() == actor)) crowd.sampleChanged();
    else if (actor == local || actor == opponent) {
      if (actor == local && local.getInteracting() instanceof Player) crowd.sampleChanged();
    } else return;
    observe(false);
  }

  @Subscribe
  public void onInteractingChanged(InteractingChanged e) {
    Player local = client.getLocalPlayer();
    if (local != null && ((e.getSource() == local && e.getTarget() instanceof Player)
        || (e.getTarget() == local && e.getSource() instanceof Player))) {
      crowd.rosterChanged();
      crowd.sampleChanged();
      observe(false);
    }
  }

  @Subscribe
  public void onHitsplatApplied(HitsplatApplied e) {
    if (!eligible()) return;
    Actor a = e.getActor();
    Player p = client.getLocalPlayer();
    Hitsplat splat = e.getHitsplat();
    Player target = null;
    if (a instanceof NPC && (a == opponent || a == p.getInteracting()
        || splat.isMine() && crowd.key(a) >= 0 && a.getWorldView() == p.getWorldView())) {
      opponent = (NPC) a;
    } else if (a != p) {
      if (!(a instanceof Player)) return;
      target = (Player) a;
      if (!ReplayCrowdCapture.relevantHit(p, target, splat.isMine()) && !crowd.recentlyFought(target, now())) return;
    }
    Sample sample = new Sample();
    sample.state.hit = hit(a instanceof NPC ? 1 : 0, splat);
    observe(sample, null, target, splat.isMine());
  }

  private static int[] hit(int target, Hitsplat hit) {
    int amount = hit.getAmount(), type = hit.getHitsplatType();
    int standard = amount == 0 ? ReplaySprites.BLOCK_ME : ReplaySprites.DAMAGE_ME;
    if (type == standard || type < 0 || type > 32765) return new int[] {target, amount};
    return new int[] {target == 0 ? type + 2 : -type - 1, amount};
  }

  @Subscribe
  public void onProjectileMoved(ProjectileMoved e) {
    if (eligible()) projectiles.moved(e.getProjectile(), client.getLocalPlayer(), client.getGameCycle());
  }

  private void recordProjectile(ShotData shot, ReplayCrowd.Shot crowded, NPC target) {
    if (target != null) opponent = target;
    Sample sample = new Sample();
    sample.state.shot = shot;
    sample.crowdShot = crowded;
    observe(sample, null, null, false);
  }

  static ShotData playerShot(Projectile proj, Player player, int cycle, ReplayCrowd.Shot observed, Actor source) {
    var flight = new ProjectileCapture.Launch(proj, cycle);
    flight.source = source;
    return ProjectileCapture.primary(flight, player, observed);
  }

  @Subscribe
  public void onNpcSpawned(NpcSpawned e) { crowd.rosterChanged(); }

  @Subscribe
  public void onPlayerSpawned(PlayerSpawned e) { crowd.rosterChanged(); }

  @Subscribe
  public void onPlayerDespawned(PlayerDespawned e) { crowd.rosterChanged(); }

  @Subscribe
  public void onNpcDespawned(NpcDespawned e) {
    crowd.rosterChanged();
    if (e.getNpc() == opponent) opponent = null;
  }

  private void observeLoss(DeathConfirmation.Signal signal) {
    observeLoss(signal, null);
  }

  private void observeLoss(DeathConfirmation.Signal signal, String announcedPlayer) {
    observeLoss(signal, announcedPlayer, true);
  }

  private void observeLoss(DeathConfirmation.Signal signal, String announcedPlayer, boolean canStartNextLife) {
    ReplayEngine worker = engine;
    if (worker == null) return;
    long time = now();
    int world = client.getWorld();
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    boolean loading = client.getGameState() == LOADING;
    if (loading && (name == null || name.isBlank()) && lastHcwName != null
        && lastHcwWorld == world && lastHcwRevision == client.getRevision()
        && time - lastHcwAt <= ReplayRecorder.LOAD_GRACE_MS) name = lastHcwName;
    if (name == null || name.isBlank()) {
      if (!loss.duringLoad(world, signal, announcedPlayer, time)) return;
    } else {
      if (signal == DeathConfirmation.Signal.ANNOUNCEMENT
          && !RecentDeaths.playerKey(name).equals(RecentDeaths.playerKey(announcedPlayer))) return;
      if (!onHcw()
          && !(loss.matches(name, world) && loss.pending(world, time))) return;
      loss.signal(name, world, signal, time, canStartNextLife);
    }
    if (loading && loss.needsMarker(time)) loadDeath = true;
    advanceLoss(worker);
  }

  private void advanceLoss(ReplayEngine worker) {
    if (loss.needsMarker(now())) observe(true);
    long time = now();
    long marker = loss.ready(time);
    if (marker >= 0 && worker.confirm(time, marker,
        captureAck(worker, ok -> loss.confirmResult(marker, ok)))) loss.confirmQueued(marker);
  }

  @Subscribe
  public void onActorDeath(ActorDeath e) {
    applyCaptureAcks();
    if (!(e.getActor() instanceof Player)) return;
    if (e.getActor() != client.getLocalPlayer()) {
      Player target = (Player) e.getActor();
      if (onHcw() && crowd.recentlyFought(target, now())
          && replayMode != ReplayMode.LOCAL && target.getName() != null) {
        Sample sample = new Sample();
        sample.fallenOpponent = RecentDeaths.playerKey(target.getName());
        crowd.sampleChanged();
        observe(sample, null, null, false);
      }
      return;
    }
    updateIron(true);
    captureLocalLoss(false);
  }

  private void captureLocalLoss(boolean chat) {
    Player local = client.getLocalPlayer();
    if (!onHcw()) {
      if (local != null && iron.source(local.getName(), client.getWorld(), now()) != 0) {
        if (!iron.marked() || iron.nextDeath(local.getName(), client.getWorld(),
            client.getBoostedSkillLevel(Skill.HITPOINTS), now())) observe(true);
        return;
      }
      if (DEVELOPMENT_CAPTURE) {
        localDeathSignal(chat);
        return;
      }
      if (!chat) return;
    }
    observeLoss(DeathConfirmation.Signal.DEATH, null,
        client.getBoostedSkillLevel(Skill.HITPOINTS) == 0);
  }

  private void localDeathSignal(boolean chat) {
    ReplayEngine worker = engine;
    if (preview != null && worker != null && !onHcw())
      preview.death(client, worker, iron, () -> {
        Sample marker=new Sample();
        marker.death=true;
        marker.devChatDeath=chat;
        observe(marker,null,null,false);
      });
  }

  @Subscribe
  public void onMenuOptionClicked(net.runelite.api.events.MenuOptionClicked e) {
    if (captureRealView() && pov.ready()) pov.action(client, e, now());
  }

  @Subscribe
  public void onWidgetLoaded(WidgetLoaded e) {
    applyCaptureAcks();
    if (PovCapture.privateGroup(e.getGroupId())) pov.suspend(now());
    if (e.getGroupId() == InterfaceID.HC_DEATH_CHOICE) observeLoss(DeathConfirmation.Signal.CHOICE);
  }

  @Subscribe
  public void onChatMessage(ChatMessage event) {
    applyCaptureAcks();
    ReplayEngine worker = engine;
    if (worker == null) return;
    GameState state = client.getGameState();
    if (state != LOGGED_IN && state != LOADING) return;
    String line = DeathBroadcast.announcement(event);
    if (line == null || !DeathBroadcast.fresh(event, System.currentTimeMillis())) return;
    if (event.getType() == ChatMessageType.GAMEMESSAGE && !onHcw())
      iron.message(line,now());
    if (event.getType() == ChatMessageType.GAMEMESSAGE && "Oh dear, you are dead!".equals(line)) {
      captureLocalLoss(true);
      return;
    }
    DeathBroadcast.Death death = DeathBroadcast.parse(line);
    if (death == null) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    ReplayMode mode = replayMode;
    if (player != null && state == LOGGED_IN && mode == ReplayMode.SHARE
        && onHcw())
      worker.forwardAnnouncement(event);
    worker.onBroadcast(death, event.getTimestamp(), mode == ReplayMode.SHARE ? name : null);
    if (name == null || name.isBlank() || RecentDeaths.playerKey(name).equals(RecentDeaths.playerKey(death.player))) {
      observeLoss(DeathConfirmation.Signal.ANNOUNCEMENT, death.player);
    } else if (mode != ReplayMode.LOCAL && death.killedBy(name)
        && onHcw()) {
      observe(new Sample(), death, null, false);
    }
  }

  @Subscribe
  public void onGameStateChanged(GameStateChanged e) {
    GameState state = e.getGameState();
    boolean logout = state == LOGIN_SCREEN;
    boolean disconnect = state == HOPPING || state == CONNECTION_LOST;
    if (logout || disconnect) clearCapture(false);
    else if (state != LOGGED_IN) pov.suspend(now());
    ReplayEngine worker = engine;
    if (state == LOGGED_IN && worker != null) worker.regularWorld(!onHcw());
    if (logout) replayChat.clear();
    if (disconnect) replayChat.stopAnnouncements();
    if (worker != null) worker.setClientRevision(state == LOGGED_IN ? client.getRevision() : 0);
    if (state == LOGGED_IN || logout) {
      if (worker != null) refreshAudience(worker);
      if (logout) filtersChanged();
      else withHistory(window, ReplayHistoryPanel::refreshArchive);
    }
    if (logout || disconnect) {
      iron.reset();
      loss.reset();
    }
    if (logout) {
      hiscores.cancel();
      bankValue.stop();
      recordingDeathPlayer = null;
      if (worker != null) worker.clear();
    }
    if (logout || disconnect || state == LOADING) {
      if (state == LOADING) clearCapture(true);
      if (worker != null) {
        if (disconnect) worker.clearAnnouncements();
        worker.leave(now(), state == LOADING);
      }
    } else if (state != LOGGED_IN) resetScene();
  }
}
