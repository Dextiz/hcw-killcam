package se.sandr.killcam;

import static java.lang.Math.*;
import static javax.swing.SwingUtilities.invokeLater;
import static net.runelite.api.GameState.*;
import static se.sandr.killcam.KillCamConfig.*;
import static se.sandr.killcam.KillCamRuntime.ReplayMode.*;
import se.sandr.killcam.RecentDeaths.Death;
import java.awt.Dimension;
import java.awt.Point;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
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
import net.runelite.client.game.*;
import net.runelite.client.input.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.ImageUtil;
import net.runelite.api.widgets.Widget;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import static se.sandr.killcam.RecentDeaths.*;

final class KillCamRuntime {
  static final String CONFIG_GROUP = "hcwkillcam";
  private static final HttpUrl LIVE_RELAY = KillCamRuntime.class.getResource("/hcw-live-relay") == null
      ? null : HttpUrl.get("https://hcw.sandr.se/api/killcam/events");
  private static final String MODE_PROMPT_SEEN_KEY = LIVE_RELAY == null
      ? "localModePromptSeen" : "replayModePromptSeen";
  private static final String SHARING_ACCEPTED_KEY = SharingNotice.acceptanceKey(LIVE_RELAY != null);
  private static final String SHARING_TITLE = LIVE_RELAY == null ? "Local replay test" : "HC Kill Cam";
  private static final String POSITION_KEY = "replayLocation", CAMERA_POSITION_KEY = "cameraIconLocation";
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
  private final AtomicBoolean resetBank = new AtomicBoolean();
  @Inject private ReplayHiscores hiscores;
  @Inject private ClientToolbar toolbar;
  @Inject private OverlayManager overlays;
  @Inject private KeyManager keys;
  @Inject private MouseManager mouse;
  private volatile ReplayEngine engine;
  private volatile ReplayWindow window;
  private volatile CustomReplaySound customSound;
  private volatile Object soundChoice;
  private NavigationButton historyButton;
  private volatile ReplayHistoryPanel history;
  private FavoriteReplays favorites;
  enum ReplayMode {
    LOCAL, SHARE, VIEWER_ONLY;

    static ReplayMode restore(boolean sharing, boolean viewing, boolean accepted) {
      if (viewing) return VIEWER_ONLY;
      return sharing && accepted ? SHARE : LOCAL;
    }

    boolean recordsRealView() { return this == SHARE; }

    boolean needsConfirmationFrom(ReplayMode previous, boolean online) {
      return this != previous && (this == SHARE || (this == VIEWER_ONLY && previous == LOCAL && online));
    }
  }
  private volatile ReplayMode replayMode = LOCAL;
  private volatile ReplayChat replayChat = new ReplayChat();
  private boolean writingReplayMode;
  private volatile Audience audience = Audience.ALL;
  private long nextAudienceRefresh;
  private volatile long modeChange;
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
  private final PovCapture pov = new PovCapture(crowd, projectiles);
  private final ReplayEffects.Output gameEffects = new ReplayEffects.Output();

  private final DeathConfirmation loss = new DeathConfirmation();
  private final Queue<Runnable> captureAcks = new ConcurrentLinkedQueue<>();
  private long nextCaptureWarning;
  private volatile long captureModeReady;
  private String lastHcwName;
  private int lastHcwWorld, lastHcwRevision;
  private long lastHcwAt, lastHcwZeroAt = -1;
  private boolean loadDeath;
  private final DeathConfirmation localDeath = new DeathConfirmation();
  private long lastPulse, nextMotion, nextArena, nextOpponentSearch;

  static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }

  private boolean onHcw() { return client.getWorldType().contains(WorldType.HARDCORE_MAIN); }

  private boolean loggedIn() { return client.getGameState() == LOGGED_IN; }

  private String setting(String key) { return settings.getConfiguration(CONFIG_GROUP, key); }

  private void save(String key, Object value) { settings.setConfiguration(CONFIG_GROUP, key, value); }

  private Point position(String key) { return settings.getConfiguration(CONFIG_GROUP, key, Point.class); }

  private void savePosition(String key, Point value) {
    if (value == null) settings.unsetConfiguration(CONFIG_GROUP, key);
    else save(key, value);
  }

  public synchronized void start(PluginDirectory pluginDirectory) {
    migratePreferences();
    String savedSound = setting(REPLAY_SOUND_KEY);
    boolean hasCustomSound = setting(CUSTOM_SOUND_FILE_KEY) != null;
    if ("CHOOSE_FILE".equals(savedSound)
        || (ReplaySound.CUSTOM_FILE.name().equals(savedSound) && !hasCustomSound)) {
      save(REPLAY_SOUND_KEY,
          hasCustomSound ? ReplaySound.CUSTOM_FILE : ReplaySound.YOU_ARE_DEAD);
    }
    var replayFiles = new ReplayFiles(pluginDirectory);
    favorites = new FavoriteReplays(replayFiles);
    customSound = new CustomReplaySound(pluginDirectory, audioPlayer);
    new ReplaySession().install(replayFiles);
    restoreReplayMode(true);
  }

  private BooleanSupplier replayEpoch() {
    var worker = engine;
    var captured = worker == null ? null : worker.captureEpoch();
    return () -> captured != null && engine == worker && captured.current();
  }

  private final class ReplaySession implements ReplayEngine.Listener {
    final ReplayWindow viewer = new ReplayWindow(
        () -> client.isStretchedEnabled() ? client.getRealDimensions()
            : new Dimension(client.getCanvasWidth(), client.getCanvasHeight()),
        position(POSITION_KEY), location -> { if (current()) savePosition(POSITION_KEY, location); },
        area -> { if (current()) save(REPLAY_AREA_KEY, area); }, this::control);
    final ReplayEngine worker = new ReplayEngine(this);

    void install(ReplayFiles files) {
      window = viewer;
      viewer.onVolume(level -> {
        if (!current()) return;
        if (level > 0 && level != config.replayVolume()) save(REPLAY_VOLUME_KEY, level);
        if ((level > 0) != config.replayGameSounds()) save(REPLAY_GAME_SOUNDS_KEY, level > 0);
      });
      viewer.onViewed(id -> withHistory(viewer, panel -> panel.viewed(id)));
      overlays.add(viewer);
      keys.registerKeyListener(viewer);
      mouse.registerMouseListener(viewer);
      mouse.registerMouseWheelListener(viewer);
      mouse.registerMouseListener(pov);
      mouse.registerMouseWheelListener(pov);
      engine = worker;
      camera = new ReplayCamera(worker.inbox, worker::playRecentDeath, position(CAMERA_POSITION_KEY),
          position -> { if (current()) savePosition(CAMERA_POSITION_KEY, position); });
      audience = Audience.ALL;
      configure(viewer, worker);
      worker.setClientRevision(0);
      game.invokeLater(() -> {
        if (!current()) return;
        viewer.setFixed(!client.isResized());
        if (loggedIn()) {
          worker.regularWorld(!onHcw());
          worker.setClientRevision(client.getRevision());
        }
      });
      var store = favorites;
      var downloads = new DownloadedReplays(files, System::currentTimeMillis);
      invokeLater(() -> attachPanel(store, downloads));
    }

    private void attachPanel(FavoriteReplays store, DownloadedReplays downloads) {
      if (!current()) return;
      var panel = new ReplayHistoryPanel(worker, store, downloads,
          entry -> showIncomingDeath(viewer, entry.player, entry.total),
          death -> play(revision -> worker.playHistoryDeath(death, revision)),
          entry -> play(revision -> worker.playFavorite(store, entry, revision)));
      if (LIVE_RELAY != null) {
        panel.offerModes(() -> chooseFromHistory(worker, SHARE), () -> chooseFromHistory(worker, VIEWER_ONLY));
      }
      var button = NavigationButton.builder()
          .tooltip(KillCamPlugin.NAME)
          .icon(ImageUtil.resizeImage(ImageUtil.loadImageResource(KillCamRuntime.class, "history-icon.png"), 24, 24))
          .panel(panel).priority(8).build();
      synchronized (KillCamRuntime.this) {
        if (!current()) {
          panel.close();
          return;
        }
        history = panel;
        historyButton = button;
      }
      toolbar.addNavigation(button);
    }

    private void play(IntConsumer action) {
      long account = worker.account();
      game.invokeLater(() -> {
        if (!current() || account != worker.account()) return;
        if (loggedIn()) action.accept(client.getRevision());
        else withHistory(viewer, ReplayHistoryPanel::playbackUnavailable);
      });
    }

    private boolean current() { return window == viewer; }

    private void control(int id, char op, int a, int b) { if (current()) worker.control(id, op, a, b); }

    private void inGame(Runnable action) {
      var epoch = worker.captureEpoch();
      game.invokeLater(() -> {
        if (current() && epoch.current() && loggedIn()) action.run();
      });
    }

    private void inHistory(Consumer<ReplayHistoryPanel> action) {
      var epoch = worker.captureEpoch();
      withHistory(viewer, panel -> { if (epoch.current()) action.accept(panel); });
    }

    @Override public ReplayStyle replayStyle() { return config.replayStyle(); }

    @Override public void loadAssets(ReplayEngine.Assets assets) {
      var job = new AssetJob(client, sprites, assets.clip, assets.budget);
      game.invokeLater(() -> {
        if (!current() || !assets.active()) return true;
        try {
          return job.advance() && assets.ready(job.world);
        }
        catch (OutOfMemoryError error) { return assets.exhausted(); }
      });
    }

    @Override public void open(int id, ReplayClip clip, boolean cached) {
      prepare(viewer.open(id, clip));
    }

    @Override public void perspective(int id, ReplayClip clip) { prepare(viewer.perspective(id, clip)); }

    @Override public void findPerspective(Death primary, BooleanSupplier current,
        Consumer<Death> result) {
      inHistory(panel -> panel.findPerspective(primary, current, result));
    }

    private void prepare(ReplayWindow.Track view) {
      if (view == null) return;
      game.invokeLater(() -> {
        if (!current()) return;
        PovPaint.loadFonts(client);
        ReplayStats stats = view.clip.stats;
        if (stats != null) viewer.setProfile(view, ReplayStats.icon(sprites, stats.skill), ReplayStats.icon(sprites, stats.boss));
        var coins = items.getImage(ItemID.COINS, 10_000, false);
        coins.onLoaded(() -> viewer.setCoinIcon(view, coins));
        game.invokeLater(() -> !current() || viewer.loadItems(view, sprites, items, client));
      });
    }

    @Override public void frame(ReplayRaster source) { viewer.frame(source.header.array(), source); }
    @Override public int replayWidth() { return viewer.replayWidth(); }
    @Override public void end() { viewer.end(); }
    @Override public void death() { if (current() && soundEnabled(config)) queueDeathSound(viewer); }

    @Override public void historyChanged() { withHistory(viewer, ReplayHistoryPanel::localChanged); }

    @Override public void received(Death entry) { inHistory(panel -> panel.received(entry)); }

    @Override public void newDeath(Death entry) {
      inGame(() -> {
        if (config.replayAnnouncements()) replayChat.ready(client, entry);
      });
    }

    @Override public void announcement(HcwNotice notice) {
      inGame(() -> {
        if (config.hcwAnnouncements() && !onHcw())
          replayChat.announcement(client, notice, now());
      });
    }

    @Override public CompletableFuture<ReplayStats> atDeath(String name) {
      return hiscores.atDeath(name, current() && LIVE_RELAY != null && replayMode == SHARE);
    }

    @Override public CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death) {
      return showIncomingDeath(viewer, death.player, death.totalLevel);
    }

    @Override public void ownDeathSaved(FavoriteReplays.Entry entry) {
      inHistory(panel -> panel.ownDeathSaved(entry));
    }

    @Override public void deliveryChanged(Death entry) {
      inHistory(panel -> panel.deliveryChanged(entry));
    }

    @Override public void notice(String notice) {
      inGame(() -> client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", notice, null));
    }
  }

  private void withHistory(ReplayWindow viewer, Consumer<ReplayHistoryPanel> action) {
    invokeLater(() -> {
      var target = history;
      if (viewer != null && window == viewer && target != null) action.accept(target);
    });
  }

  @lombok.RequiredArgsConstructor
  static final class Batch implements Executor {
    private final Executor target;
    private List<Runnable> jobs = new ArrayList<>();

    @Override public synchronized void execute(Runnable job) {
      jobs.add(job);
      if (jobs.size() != 1) return;
      try { target.execute(this::drain); }
      catch (RuntimeException | Error failure) {
        jobs.clear();
        throw failure;
      }
    }

    private void drain() {
      List<Runnable> pending;
      synchronized (this) {
        pending = jobs;
        jobs = new ArrayList<>();
      }
      pending.forEach(Runnable::run);
    }
  }

  private final Executor checks = new Batch(job -> game.invokeLater(job));

  private CompletableFuture<Boolean> showIncomingDeath(ReplayWindow viewer, String player, int total) {
    var valid = replayEpoch();
    return CompletableFuture.supplyAsync(() -> {
      int minimum = config.minimumTotalLevel();
      return window == viewer && valid.getAsBoolean() && loggedIn()
          && matchesDeathAudience(player) && (minimum <= 0 || total >= minimum);
    }, checks).completeOnTimeout(false, 12, TimeUnit.SECONDS);
  }

  private boolean matchesDeathAudience(String player) {
    Audience current = audience;
    if (current == Audience.ALL) return true;
    if (current.friends && client.isFriended(player, false)) return true;
    ClanSettings clan = current.clan ? client.getClanSettings() : null;
    return clan != null && clan.findMember(player) != null;
  }

  private boolean flag(String key) { return Boolean.parseBoolean(setting(key)); }

  private void migratePreferences() {
    String style = setting(REPLAY_STYLE_KEY);
    if ("REPLAY_3D_ONLY".equals(style)) save(REPLAY_STYLE_KEY, ReplayStyle.REPLAY_3D_FIRST);
    else if ("BOTH".equals(style) || "REAL_VIEW_ONLY".equals(style)) save(REPLAY_STYLE_KEY, ReplayStyle.REAL_FIRST);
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
        if (friend != null && friend.getName() != null) players.add(playerKey(friend.getName()));
      ClanSettings clan = selected.clan ? client.getClanSettings() : null;
      if (clan != null) for (var member : clan.getMembers())
        if (member.getName() != null) players.add(playerKey(member.getName()));
    }
    if (selected == audience && worker == engine && worker.audience(players)) filtersChanged();
  }

  private synchronized void restoreReplayMode(boolean startup) {
    if (window == null) return;
    ++modeChange;
    boolean share = config.shareDeathReplays();
    var saved = ReplayMode.restore(share, config.viewerOnly(), flag(SHARING_ACCEPTED_KEY));
    applyReplayMode(saved);
    if (saved == LOCAL && LIVE_RELAY != null
        && (share || startup && LIVE_RELAY != null || !flag(MODE_PROMPT_SEEN_KEY))) askMode(SHARE, true);
  }

  private synchronized void chooseFromHistory(ReplayEngine worker, ReplayMode choice) {
    if (worker != engine || window == null || LIVE_RELAY == null || replayMode != LOCAL) return;
    ++modeChange;
    if (choice == VIEWER_ONLY) acceptMode(choice);
    else askMode(choice, false);
  }

  private void askMode(ReplayMode requested, boolean initial) {
    var viewer = window;
    long ticket = modeChange;
    invokeLater(() -> {
      if (ticket != modeChange || viewer != window) return;
      boolean watching = requested == VIEWER_ONLY;
      Prompt prompt = watching ? Prompt.viewerOnly() : new Prompt(initial, LIVE_RELAY != null);
      boolean accepted = prompt.show(client.getCanvas(), watching ? "Viewer only" : SHARING_TITLE);
      synchronized (KillCamRuntime.this) {
        if (ticket == modeChange && viewer == window && (initial || accepted)) acceptMode(accepted ? requested : LOCAL);
      }
    });
  }

  private void acceptMode(ReplayMode mode) {
    ++modeChange;
    SharingNotice.recordChoice(LIVE_RELAY != null, mode == SHARE, this::save);
    save(MODE_PROMPT_SEEN_KEY, true);
    applyReplayMode(mode);
  }

  private void applyReplayMode(ReplayMode mode) {
    boolean share = mode == SHARE, watch = mode == VIEWER_ONLY;
    replayMode = mode;
    hiscores.cancel();
    var worker = engine;
    if (worker != null) {
      captureModeReady = -1;
      worker.setRelayMode(http, mode == LOCAL ? null : LIVE_RELAY, share, favorites);
      long generation = worker.captureEpoch().mode;
      filtersChanged();
      game.invokeLater(() -> {
        if (engine == worker && replayMode == mode && generation == worker.captureEpoch().mode) {
          resetLife();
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
    boolean share = replayMode == SHARE, watch = replayMode == VIEWER_ONLY;
    writingReplayMode = true;
    boolean refresh = config.shareDeathReplays() != share || config.viewerOnly() != watch;
    try {
      if (config.shareDeathReplays() != share) save(SHARING_KEY, share);
      if (config.viewerOnly() != watch) save(VIEWER_ONLY_KEY, watch);
    } finally {
      writingReplayMode = false;
    }
    if (refresh) invokeLater(() -> events.post(new ExternalPluginsChanged()));
  }

  private synchronized void onReplayModeToggle(String key, String value) {
    if (writingReplayMode || engine == null) return;
    ReplayMode changed = SHARING_KEY.equals(key) ? SHARE : VIEWER_ONLY;
    boolean enabled = Boolean.parseBoolean(value);
    if (enabled == (changed == replayMode)) return;
    ReplayMode requested = enabled ? changed : LOCAL;
    ++modeChange;
    if (requested.needsConfirmationFrom(replayMode, LIVE_RELAY != null)) {
      syncModeSettings();
      askMode(requested, false);
      return;
    }
    if (replayMode == SHARE) SharingNotice.recordChoice(LIVE_RELAY != null, false, this::save);
    applyReplayMode(requested);
    save(MODE_PROMPT_SEEN_KEY, true);
  }

  private void configure(ReplayWindow viewer, ReplayEngine worker) {
    viewer.setReplayArea(config.replayArea());
    viewer.setReplayVolume(config.replayGameSounds(), config.replayVolume());
    updateDisplay(viewer, worker);
    updateFilters(worker);
    worker.notices(config.hcwAnnouncements());
  }

  @Subscribe public void onProfileChanged(ProfileChanged e) {
    soundChoice = null;
    resetBank.set(true);
    game.invokeLater(this::discardOldBank);
    migratePreferences();
    var viewer = window;
    var worker = engine;
    if (viewer == null || worker == null) return;
    configure(viewer, worker);
    viewer.restoreCameraLocation(position(CAMERA_POSITION_KEY));
    game.invokeLater(replayChat::stopAnnouncements);
    restoreReplayMode(false);
  }

  @FunctionalInterface
  interface PluginDirectory {
    Filepath get() throws java.io.IOException;
  }

  synchronized void stop() {
    var viewer = window;
    window = null;
    replayChat = new ReplayChat();
    hiscores.cancel();
    ReplayEngine previous = engine;
    engine = null;
    if (previous != null) previous.close();
    CustomReplaySound sound = customSound;
    customSound = null;
    soundChoice = null;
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
    resetBank.set(true);
    game.invokeLater(() -> {
      discardOldBank();
      if (engine == null) resetLife();
    });
  }

  private void filtersChanged() { withHistory(window, ReplayHistoryPanel::filtersChanged); }

  private void discardOldBank() { if (resetBank.getAndSet(false)) bankValue.stop(); }

  private void resetLife() {
    clearCapture(false);
    loss.reset();
    iron.reset();
    localDeath.reset();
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
    int volume = max(0, min(100, config.soundVolume()));
    if (volume == 0) return;
    var selection = config.replaySound();
    if (selection == ReplaySound.YOU_ARE_DEAD || selection == ReplaySound.CUSTOM_FILE) {
      CustomReplaySound custom = customSound;
      if (window == target && custom != null && epoch.getAsBoolean()) {
        custom.play(selection == ReplaySound.YOU_ARE_DEAD ? CustomReplaySound.JINGLE : setting(CUSTOM_SOUND_FILE_KEY), volume);
      }
      return;
    }
    int sound = selection.id;
    if (sound < 0) return;
    int gameVolume = max(1, round(SoundEffectVolume.HIGH * volume / 100f));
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
    Object choice = soundChoice = new Object();
    BooleanSupplier current = () -> soundChoice == choice && window == target
        && config.replaySound() == ReplaySound.CUSTOM_FILE;
    invokeLater(() -> {
      CustomReplaySound sound = customSound;
      if (sound == null || !current.getAsBoolean()) return;
      String fallback = previous == null || "CHOOSE_FILE".equals(previous)
          ? ReplaySound.YOU_ARE_DEAD.name() : previous;
      List<Filepath> files = new Filepath.Chooser()
          .setIsOpen().setAcceptsFiles().setDialogTitle("Choose replay sound")
          .addExtensionFilter("Audio files (WAV, AIFF, AU)", "wav", "wave", "aiff", "aif", "au")
          .showDialog(client.getCanvas());
      if (!current.getAsBoolean()) return;
      if (files == null || files.isEmpty()) {
        save(REPLAY_SOUND_KEY, fallback);
        return;
      }
      sound.importFile(files.get(0)).whenComplete((saved, error) -> invokeLater(() -> {
        if (!current.getAsBoolean()) return;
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

  @Subscribe public void onConfigChanged(ConfigChanged e) {
    if (!CONFIG_GROUP.equals(e.getGroup())) return;
    var viewer = window;
    var worker = engine;
    if (viewer == null || e.getKey() == null) return;
    switch (e.getKey()) {
      case ANNOUNCEMENTS_KEY:
        boolean enabled = config.hcwAnnouncements();
        if (worker != null) worker.notices(enabled);
        if (!enabled) game.invokeLater(replayChat::stopAnnouncements);
        return;
      case "watchHcw":
      case NORMAL_WORLDS_KEY:
      case MINIMUM_TOTAL_LEVEL_KEY:
      case AUDIENCE_KEY:
        if (worker != null) updateFilters(worker);
        filtersChanged();
        return;
      case REPLAY_AREA_KEY: viewer.setReplayArea(config.replayArea()); return;
      case REPLAY_GAME_SOUNDS_KEY:
      case REPLAY_VOLUME_KEY: viewer.setReplayVolume(config.replayGameSounds(), config.replayVolume()); return;
      case CAMERA_POSITION_KEY: viewer.restoreCameraLocation(position(CAMERA_POSITION_KEY)); return;
      case DISPLAY_KEY:
        if (worker != null) updateDisplay(viewer, worker);
        return;
      case REPLAY_SOUND_KEY:
        soundChoice = null;
        stopSound();
        if (ReplaySound.CUSTOM_FILE.name().equals(e.getNewValue())) chooseSoundFile(viewer, e.getOldValue());
        return;
      case SOUND_VOLUME_KEY:
        if (config.soundVolume() == 0) stopSound();
        return;
      case SHARING_KEY:
      case VIEWER_ONLY_KEY: onReplayModeToggle(e.getKey(), e.getNewValue());
    }
  }

  @Subscribe public void onResizeableChanged(ResizeableChanged event) {
    var viewer = window;
    if (viewer != null) viewer.setFixed(!event.isResized());
  }

  @Subscribe public void onItemContainerChanged(ItemContainerChanged event) {
    if (event.getContainerId() == InventoryID.INV || event.getContainerId() == InventoryID.WORN) pov.itemsChanged();
    if (event.getContainerId() != InventoryID.BANK || replayMode == VIEWER_ONLY
        || !loggedIn()) return;
    if (!onHcw()) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    if (name == null) return;
    discardOldBank();
    bankValue.remember(name, event.getItemContainer(), true, replayMode == SHARE && LIVE_RELAY != null);
  }

  @Subscribe public void onPostMenuSort(PostMenuSort event) {
    var worker = engine;
    if (worker == null || !worker.hasRecentDeaths()) return;
    Widget chat = client.getWidget(InterfaceID.Chatbox.SCROLLAREA);
    if (chat == null || chat.isHidden()) return;
    net.runelite.api.Point mouse = client.getMouseCanvasPosition();
    int x = mouse.getX(), y = mouse.getY();
    if (!chat.getBounds().contains(x, y)) return;
    // ChatBuilder: four dynamic children/row; system text first (199), player sender/body (203).
    var parts = chat.getChildren();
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
      Death death = DeathBroadcast.matching(text,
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
      var entries = menu.getMenuEntries();
      if (Arrays.stream(entries).anyMatch(entry -> entry.getType() != MenuAction.CANCEL))
        index = min(1, entries.length - 1);
    }
    menu.createMenuEntry(index)
        .setOption("Play Kill Cam")
        .setType(MenuAction.RUNELITE)
        .setForceLeftClick(manual)
        .onClick(entry -> {
          if (engine == worker) worker.playRecentDeath(id);
        });
  }

  private Player recordingPlayer() { return recordingPlayer(client.getLocalPlayer()); }

  private Player recordingPlayer(Player player) {
    var worker = engine;
    return worker != null && captureModeReady == worker.captureEpoch().mode && loggedIn() ? player : null;
  }

  @Subscribe public void onCommandExecuted(CommandExecuted event) {
    var worker = engine;
    if (worker == null || !loggedIn()) return;
    Player player = client.getLocalPlayer();
    if (player != null && player.getName() != null && "deathreplay".equalsIgnoreCase(event.getCommand())) {
      worker.playLatestDeath(replayMode == LOCAL ? player.getName() : null, client.getRevision());
    }
  }

  // A projection replaces fields on the copied row. Nested observations
  // and their arrays are shared read-only, as in the rolling history.
  static abstract class Copyable<T extends Copyable<T>> implements Cloneable {
    @SuppressWarnings("unchecked")
    final T copy() {
      try {
        return (T) super.clone();
      } catch (CloneNotSupportedException impossible) {
        throw new AssertionError(impossible);
      }
    }
  }

  static class ActorData extends Copyable<ActorData> {
    int x, y, yaw, seq, frame;
    int playerBar = -1;
    int barDelay, previousBar;
    MotionData motion;
    ReplayPrecision.Spot[] spots;

    int barAt(int elapsed) { return elapsed < barDelay ? previousBar : playerBar; }

    ActorData coarse() {
      ActorData a = copy();
      a.motion = null;
      a.playerBar = -1;
      a.barDelay = a.previousBar = 0;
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
      return from(a, precise, a.getWorldLocation(), a.getWorldView());
    }

    private static ActorData from(Actor a, boolean precise, WorldPoint server, WorldView view) {
      var d = new ActorData();
      var point = a.getLocalLocation();
      WorldPoint p = renderedTile(server, point, view);
      d.x = p.getX();
      d.y = p.getY();
      d.yaw = a.getCurrentOrientation() & 2047;
      int seq = a.getAnimation();
      d.seq = seq >= 0 ? seq : a.getPoseAnimation();
      d.frame = max(0, seq >= 0 ? a.getAnimationFrame() : a.getPoseAnimationFrame());
      if (precise && point != null && view != null) {
        int movement = seq >= 0 ? a.getPoseAnimation() : d.seq;
        int mask = Perspective.LOCAL_TILE_SIZE - 1;
        d.motion = new MotionData(point.getX() & mask, point.getY() & mask,
            seq >= 0 && movement != a.getIdlePoseAnimation() ? movement : -1,
            seq >= 0 ? max(0, a.getPoseAnimationFrame()) : d.frame, seq >= 0);
      }
      return d;
    }

    boolean changedFrom(ActorData previous) {
      if (previous == null || x != previous.x || y != previous.y || seq != previous.seq) return true;
      if (motion == null) return previous.motion != null;
      return yaw != previous.yaw || frame != previous.frame || !motion.equals(previous.motion);
    }

    float preciseX() { return x + motion.x / (float) Perspective.LOCAL_TILE_SIZE; }
    float preciseY() { return y + motion.y / (float) Perspective.LOCAL_TILE_SIZE; }
  }

  @lombok.EqualsAndHashCode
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

  static class NpcData extends Copyable<NpcData> {
    int id, hp, scale, index = -1, crowdKey = -1;
    ActorData actor;
  }

  static class ShotData {
    int id, dx, dy, delay, duration;
    boolean outgoing;
  }

  static class State extends Copyable<State> {
    int hitPlayer = -1;
    ActorData actor;
    NpcData npc;
    int[] camera;
    int hp, max_hp;
    int[] hit;
    ShotData shot;
    boolean visible = true;
  }

  static class Sample extends Copyable<Sample> {
    long time = Long.MIN_VALUE;
    boolean sceneCut;

    Sample at(long time) { return project(time, state, false); }

    Sample project(long time, State state, boolean cut) {
      if (this.time == time && this.state == state && sceneCut == cut) return this;
      Sample copy = copy();
      copy.time = time;
      copy.state = state;
      copy.sceneCut = cut;
      return copy;
    }

    boolean sameSession(Sample other) {
      return other.world == world && other.revision == revision && other.name.equals(name);
    }

    boolean displaced(Sample other, int limit) {
      ActorData a = state.actor, b = other.state.actor;
      return plane != other.plane || abs(a.x - b.x) > limit || abs(a.y - b.y) > limit;
    }

    boolean sameMap(Sample other) {
      ActorData a = state.actor, b = other.state.actor;
      return !displaced(other, 24) && ReplayInstance.sameWindow(a.x, a.y, chunks, instance, b.x, b.y, other.chunks, other.instance);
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
    boolean rich;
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
      var data = new OverheadData();
      HeadIcon prayer = player.getOverheadIcon();
      int skull = player.getSkullIcon();
      boolean marked = skull >= 0 && skull <= 255;
      int count = (prayer == null ? 0 : 1) + (marked ? 1 : 0);
      data.player = count == 0 ? EMPTY : new int[count][];
      if (prayer != null) data.player[0] = new int[] {SpriteID.HEADICONS_PRAYER, prayer.ordinal()};
      if (marked) data.player[count - 1] = new int[] {SpriteID.HEADICONS_PK, skull};
      data.player_bar = player.getHealthRatio() >= 0;
      data.npc = opponent == null ? EMPTY : icons(opponent.getOverheadArchiveIds(), opponent.getOverheadSpriteIds());
      return data;
    }

    private static int[][] icons(int[] ids, short[] frames) {
      if (ids == null || frames == null) return EMPTY;
      int length = min(ids.length, frames.length);
      int[][] icons = length == 0 ? EMPTY : new int[min(length, 8)][];
      int count = 0;
      for (int i = 0; i < length && count < icons.length; i++) {
        if (ids[i] >= 0 && ids[i] <= 65535 && frames[i] >= 0 && frames[i] <= 255)
          icons[count++] = new int[] {ids[i], frames[i]};
      }
      return count == icons.length ? icons : Arrays.copyOf(icons, count);
    }

    boolean changedFrom(OverheadData previous) {
      return previous == null
          || player_bar != previous.player_bar
          || !Arrays.deepEquals(player, previous.player)
          || !Arrays.deepEquals(npc, previous.npc);
    }
  }

  private void observe(Player local, boolean death) {
    var player = recordingPlayer(local);
    if (player == null) return;
    var sample = new Sample();
    sample.death = death;
    observe(player, sample, null, null, false);
  }

  private void observe(Player p, Sample event, DeathBroadcast.Death pk, Player hitPlayer, boolean ownHit) {
    var worker = engine;
    if (p == null || worker == null) return;
    var epoch = worker.captureEpoch();
    if (epoch.mode != captureModeReady) return;
    long t = now();
    Sample s = event == null ? new Sample() : event;
    boolean pkSnapshot = pk != null || s.fallenOpponent != null, death = s.death;
    State d = s.state;
    if (!worker.captureDue(t, death || pkSnapshot
        || d.hit != null || d.shot != null || s.crowdShot != null)) return;
    var composition = p.getPlayerComposition();
    if (composition == null) return;
    boolean npcHit = d.hit != null && ReplayClip.npcHit(d.hit);
    Actor interacting = p.getInteracting();
    if (!npcHit && d.shot == null && interacting instanceof NPC) opponent = (NPC) interacting;
    var position = p.getWorldLocation();
    WorldPoint opponentTile = opponent == null ? null : opponent.getWorldLocation();
    if (opponent != null && position.distanceTo(opponentTile) > 24) opponent = null;
    if (npcHit && opponent == null) return;
    var view = p.getWorldView();
    if (opponent == null && view != null && t >= nextOpponentSearch) {
      nextOpponentSearch = t + 200;
      for (NPC n : view.npcs())
        if (n.getInteracting() == p) {
          opponent = n;
          opponentTile = n.getWorldLocation();
          break;
        }
    }
    d.actor = ActorData.from(p, true, position, view);
    s.overheads = OverheadData.capture(p, opponent);
    if (!s.overheads.changedFrom(lastOverheads)) s.overheads = lastOverheads;
    int opponentModel = opponent == null ? -1 : resolvedNpcModel(opponent);
    if (opponentModel >= 0) {
      var n = new NpcData();
      n.id = opponentModel;
      n.actor = ActorData.from(opponent, true, opponentTile, opponent.getWorldView());
      d.npc = n;
    }
    if (event == null && s.overheads == lastOverheads && opponentModel == lastOpponentId
        && !d.actor.changedFrom(lastPlayer) && (d.npc == null || !d.npc.actor.changedFrom(lastOpponent))) return;
    if (d.npc != null) {
      d.npc.hp = opponent.getHealthRatio();
      d.npc.scale = opponent.getHealthScale();
      if (d.npc.actor.motion != null) d.npc.index = opponent.getIndex();
    }
    s.name = p.getName();
    if (s.name == null) return;
    s.world = client.getWorld();
    s.revision = client.getRevision();
    s.plane = position.getPlane();
    s.hcw = onHcw();
    s.deathDuringLoad = loadDeath && s.hcw && loss.matches(s.name, s.world) && loss.needsMarker(t);
    if (replayMode.recordsRealView() && pov.matches(p, s.world)) s.pov = pov.recording();
    s.rich = true;
    int ironKind = iron.source(s.name,s.world,t);
    if (!s.hcw && ironKind != 0) s.kind = ironKind;
    int hp = max(0, client.getBoostedSkillLevel(Skill.HITPOINTS));
    boolean snapshot = death || pkSnapshot;
    if (skills == null || skillUpdate || snapshot) {
      skills = SkillTab.capture(client,skills,s.death && !s.hcw);
      skillUpdate = false;
    }
    s.levels = skills;
    if (snapshot) s.stats = ReplayStats.capture(client);
    if (snapshot) s.items = captureItems(client);
    if (pk != null) s.pkVictimTotalLevel = pk.totalLevel;
    if (s.death && replayMode != VIEWER_ONLY)
      s.bank = bankValue.reportFor(s.name, s.hcw);
    s.look = ReplayCrowdCapture.reuseLook(composition, lastLook);
    s.captureInstance(view, snapshot ? null : lastInstance);
    d.hp = hp;
    d.max_hp = client.getRealSkillLevel(Skill.HITPOINTS);
    d.camera = ReplayClip.standardCamera();
    if (opponent != null && opponentModel != lastOpponentId || hitPlayer != null && !ownHit)
      crowd.sampleChanged();
    s.crowd = crowd.sample(p, opponent, d.npc, t, client.getGameCycle(), ownHit ? hitPlayer : null);
    if (hitPlayer != null) {
      d.hitPlayer = crowd.playerTarget(hitPlayer, s.crowd);
      if (d.hitPlayer < 0) return;
    }
    if (d.npc != null) d.npc.crowdKey = crowd.key(opponent);
    s.arena = arena.current();
    s.loot = loot.sample(view, s.plane, d.actor.x, d.actor.y);
    s.time = t;
    DeathLife life = s.hcw ? loss : ironKind != 0 ? iron : null;
    Consumer<Boolean> acknowledgement = death && life != null ? captureAck(worker, ok -> life.markerResult(t, ok)) : null;
    if (engine == worker && epoch.current()
        && epoch.observe(t, s, pk == null ? null : pk.player, acknowledgement)) {
      acceptedHcwSample(t, s);
      if (s.death) {
        if (!s.hcw) {
          localDeath.begin(playerKey(s.name), s.world);
          localDeath.marked(t, true);
        }
        if (life == iron) iron.marked(t);
        if (life != null) life.markerQueued(t);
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
    var epoch = worker.captureEpoch();
    return ok -> captureAcks.add(() -> {
      if (engine == worker && epoch.current()) result.accept(ok);
    });
  }

  private void applyCaptureAcks() {
    Runnable ack;
    while ((ack = captureAcks.poll()) != null) ack.run();
    if (loss.marker >= 0 && loss.ready(now()) >= 0 && client.getGameState() == LOADING && loss.world == client.getWorld()) {
      Player player = client.getLocalPlayer();
      String name = player == null ? null : player.getName();
      if (name == null || name.isBlank() || loss.matches(name, loss.world)) confirmLoss(engine, loss);
    }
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

  @Subscribe public void onStatChanged(StatChanged event) { skillUpdate = true; }

  private void updateIron(Player p, boolean deathCallback) {
    if (p == null || !loggedIn()) return;
    if (onHcw()) { iron.reset(); return; }
    long t = now();
    String name = p.getName();
    int world = client.getWorld();
    int hp = client.getBoostedSkillLevel(Skill.HITPOINTS);
    if (!deathCallback && !p.isDead()) localDeath.health(name, world, hp);
    boolean nextDeath = iron.marked() && iron.nextDeath(name, world, hp, t);
    iron.update(name, world, client.getAccountType(),
        client.getVarbitValue(net.runelite.api.gameval.VarbitID.GIM_HARDCORE_DEATHS), t);
    if (nextDeath && !deathCallback) observe(p, true);
    confirmLoss(engine, iron);
  }

  private void confirmLoss(ReplayEngine worker, DeathLife life) {
    long time = now(), marker = life.ready(time);
    if (worker != null && marker >= 0 && worker.confirm(time, marker,
        captureAck(worker, ok -> life.confirmResult(marker, ok)))) life.confirmQueued(marker);
  }

  @Subscribe public void onGameTick(GameTick e) {
    applyCaptureAcks();
    replayChat.expire(now());
    skillUpdate = true;
    Player player = client.getLocalPlayer();
    updateIron(player, false);
    var worker = engine;
    if (worker != null && audience != Audience.ALL && now() >= nextAudienceRefresh)
      refreshAudience(worker);
    if (worker != null) {
      if (replayMode != LOCAL)
        worker.localPlayerName(player == null ? null : player.getName());
      if (loss.active(now()) && player != null && loss.matches(player.getName(), client.getWorld()))
        advanceLoss(worker, player);
    }
    projectiles.retire(client.getGameCycle());
    observe(player, false);
  }

  static int motionInterval(Player player, NPC opponent) {
    if (player.getInteracting() != null || player.getHealthRatio() >= 0
        || opponent != null && opponent.getInteracting() == player) return 0;
    return 40;
  }

  @Subscribe(priority = -10000)
  public void onSoundEffectPlayed(SoundEffectPlayed e) {
    if (replayMode.recordsRealView() && pov.ready() && !gameEffects.emitting()) pov.effects.sound(e, now());
  }

  @Subscribe(priority = -10000)
  public void onAreaSoundEffectPlayed(AreaSoundEffectPlayed e) {
    if (replayMode.recordsRealView() && pov.ready() && !gameEffects.emitting()) pov.effects.area(e, now());
  }

  @Subscribe public void onClientTick(ClientTick e) {
    applyCaptureAcks();
    long t = now();
    var worker = engine;
    if (worker == null) return;
    worker.smoothing = client.getAnimationInterpolationFilter();
    if (t >= nextCaptureWarning && loggedIn()) {
      String warning = worker.takeCaptureWarning();
      if (warning != null) {
        nextCaptureWarning = t + 5000;
        client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", warning, null);
      }
    }
    projectiles.beginTick();
    var viewer = window;
    boolean detailed = !worker.lowOnMemory();
    Player player = detailed || projectiles.pending() != 0 ? recordingPlayer() : null;
    if (replayMode.recordsRealView() && detailed && player != null) {
      pov.tick(client,t,viewer!=null && viewer.pointerOverReplay());
    } else if (pov.ready()) pov.suspend(t);
    ReplayEffects.Timeline track = viewer == null ? null : viewer.effects();
    if (track != null && loggedIn()) gameEffects.tick(client, track, viewer.replayVolume(), t);
    if (projectiles.pending() != 0) projectiles.retry(player, client.getGameCycle());
    if (detailed && t >= nextMotion && player != null) {
      nextMotion = t + motionInterval(player, opponent);
      boolean arenaChanged = false;
      if (t >= nextArena) {
        nextArena = t + 100;
        arenaChanged = arena.sample(client, player, opponent);
        var target = player.getInteracting();
        boolean zulrah = ReplayCrowdCapture.zulrah(opponent) || ReplayCrowdCapture.zulrah(target);
        projectiles.fallback(client, player, zulrah);
      }
      boolean changed = arenaChanged || loot.dirty() || crowd.needsSample(t);
      observe(player, changed ? new Sample() : null, null, null, false);
    }
    if (t - lastPulse < 80) return;
    lastPulse = t;
    worker.pulse(t);
  }

  @Subscribe public void onItemSpawned(ItemSpawned event) { loot.changed(event.getTile()); }

  @Subscribe public void onItemDespawned(ItemDespawned event) { loot.changed(event.getTile()); }

  @Subscribe
  public void onItemQuantityChanged(ItemQuantityChanged event) { loot.changed(event.getTile()); }

  private void changedObject(TileObject object) {
    if (recordingPlayer() != null) arena.sceneObjectChanged(object);
  }

  @Subscribe
  public void onGameObjectSpawned(GameObjectSpawned e) { changedObject(e.getGameObject()); }

  @Subscribe
  public void onGameObjectDespawned(GameObjectDespawned e) { changedObject(e.getGameObject()); }

  @Subscribe
  public void onGroundObjectSpawned(GroundObjectSpawned e) { changedObject(e.getGroundObject()); }

  @Subscribe
  public void onGroundObjectDespawned(GroundObjectDespawned e) { changedObject(e.getGroundObject()); }

  @Subscribe
  public void onWallObjectSpawned(WallObjectSpawned e) { changedObject(e.getWallObject()); }

  @Subscribe
  public void onWallObjectDespawned(WallObjectDespawned e) { changedObject(e.getWallObject()); }

  @Subscribe public void onDecorativeObjectSpawned(DecorativeObjectSpawned e) {
    changedObject(e.getDecorativeObject());
  }

  @Subscribe public void onDecorativeObjectDespawned(DecorativeObjectDespawned e) {
    changedObject(e.getDecorativeObject());
  }

  @Subscribe public void onAnimationChanged(AnimationChanged e) {
    Player local = recordingPlayer();
    if (local == null) return;
    Actor actor = e.getActor();
    if (actor instanceof Player && actor != local
        && (actor.getInteracting() == local || local.getInteracting() == actor)) crowd.sampleChanged();
    else if (actor == local || actor == opponent) {
      if (actor == local && local.getInteracting() instanceof Player) crowd.sampleChanged();
    } else return;
    observe(local, new Sample(), null, null, false);
  }

  @Subscribe public void onInteractingChanged(InteractingChanged e) {
    Player local = client.getLocalPlayer();
    if (local != null && ((e.getSource() == local && e.getTarget() instanceof Player)
        || (e.getTarget() == local && e.getSource() instanceof Player))) {
      crowd.rosterChanged();
      crowd.sampleChanged();
      observe(local, false);
    }
  }

  @Subscribe public void onHitsplatApplied(HitsplatApplied e) {
    Player p = recordingPlayer();
    if (p == null) return;
    Actor a = e.getActor();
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
    var sample = new Sample();
    sample.state.hit = hit(a instanceof NPC ? 1 : 0, splat);
    observe(p, sample, null, target, splat.isMine());
  }

  private static int[] hit(int target, Hitsplat hit) {
    int amount = hit.getAmount(), type = hit.getHitsplatType();
    int standard = amount == 0 ? 12 : 16;
    if (type == standard || type < 0 || type > 32765) return new int[] {target, amount};
    return new int[] {target == 0 ? type + 2 : -type - 1, amount};
  }

  @Subscribe public void onProjectileMoved(ProjectileMoved e) {
    Player player = recordingPlayer();
    if (player != null) projectiles.moved(e.getProjectile(), player, client.getGameCycle());
  }

  private void recordProjectile(ShotData shot, ReplayCrowd.Shot crowded, NPC target) {
    if (target != null) opponent = target;
    var sample = new Sample();
    sample.state.shot = shot;
    sample.crowdShot = crowded;
    observe(recordingPlayer(), sample, null, null, false);
  }

  @Subscribe public void onNpcSpawned(NpcSpawned e) { crowd.rosterChanged(); }

  @Subscribe public void onPlayerSpawned(PlayerSpawned e) { crowd.rosterChanged(); }

  @Subscribe public void onPlayerDespawned(PlayerDespawned e) { crowd.rosterChanged(); }

  @Subscribe public void onNpcDespawned(NpcDespawned e) {
    crowd.rosterChanged();
    if (e.getNpc() == opponent) opponent = null;
  }

  private void observeLoss(Player player, DeathConfirmation.Signal signal, String announcedPlayer, boolean canStartNextLife) {
    var worker = engine;
    if (worker == null) return;
    long time = now();
    int world = client.getWorld();
    String name = player == null ? null : player.getName();
    boolean loading = client.getGameState() == LOADING;
    if (loading && (name == null || name.isBlank()) && lastHcwName != null
        && lastHcwWorld == world && lastHcwRevision == client.getRevision()
        && time - lastHcwAt <= ReplayRecorder.LOAD_GRACE_MS) name = lastHcwName;
    if (name == null || name.isBlank()) {
      if (!loss.duringLoad(world, signal, announcedPlayer, time)) return;
    } else {
      if (signal == DeathConfirmation.Signal.ANNOUNCEMENT
          && !playerKey(name).equals(playerKey(announcedPlayer))) return;
      if (!onHcw()
          && !(loss.matches(name, world) && loss.pending(world, time))) return;
      loss.signal(name, world, signal, time, canStartNextLife);
    }
    if (loading && loss.needsMarker(time)) loadDeath = true;
    advanceLoss(worker, player);
  }

  private void advanceLoss(ReplayEngine worker, Player player) {
    if (loss.needsMarker(now())) observe(player, true);
    confirmLoss(worker, loss);
  }

  @Subscribe public void onActorDeath(ActorDeath e) {
    applyCaptureAcks();
    if (!(e.getActor() instanceof Player)) return;
    Player local = client.getLocalPlayer();
    if (e.getActor() != local) {
      Player target = (Player) e.getActor();
      if (onHcw() && crowd.recentlyFought(target, now())
          && replayMode != LOCAL && target.getName() != null) {
        var sample = new Sample();
        sample.fallenOpponent = playerKey(target.getName());
        crowd.sampleChanged();
        observe(recordingPlayer(local), sample, null, null, false);
      }
      return;
    }
    updateIron(local, true);
    captureLocalLoss(local, false);
  }

  private void captureLocalLoss(Player local, boolean chat) {
    if (!onHcw()) {
      if (local != null && iron.source(local.getName(), client.getWorld(), now()) != 0) {
        if (!iron.marked() || iron.nextDeath(local.getName(), client.getWorld(),
            client.getBoostedSkillLevel(Skill.HITPOINTS), now())) observe(local, true);
        return;
      }
      if (local != null && localDeath.localDeathAllowed(local.getName(), client.getWorld(),
          client.getBoostedSkillLevel(Skill.HITPOINTS), now()))
        observe(local, true);
      if (!chat) return;
    }
    observeLoss(local, DeathConfirmation.Signal.DEATH, null,
        client.getBoostedSkillLevel(Skill.HITPOINTS) == 0);
  }

  @Subscribe public void onMenuOptionClicked(MenuOptionClicked e) {
    if (replayMode.recordsRealView() && pov.ready()) pov.action(client, e, now());
  }

  @Subscribe public void onWidgetLoaded(WidgetLoaded e) {
    applyCaptureAcks();
    if (PovCapture.privateGroup(e.getGroupId())) pov.suspend(now());
    if (e.getGroupId() == InterfaceID.HC_DEATH_CHOICE)
      observeLoss(client.getLocalPlayer(), DeathConfirmation.Signal.CHOICE, null, true);
  }

  @Subscribe public void onChatMessage(ChatMessage event) {
    applyCaptureAcks();
    var worker = engine;
    if (worker == null) return;
    GameState state = client.getGameState();
    if (state != LOGGED_IN && state != LOADING) return;
    String line = DeathBroadcast.announcement(event);
    if (line == null || !DeathBroadcast.fresh(event, System.currentTimeMillis())) return;
    if (event.getType() == ChatMessageType.GAMEMESSAGE && !onHcw())
      iron.message(line,now());
    if (event.getType() == ChatMessageType.GAMEMESSAGE && "Oh dear, you are dead!".equals(line)) {
      captureLocalLoss(client.getLocalPlayer(), true);
      return;
    }
    DeathBroadcast.Death death = DeathBroadcast.parse(line);
    if (death == null) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    ReplayMode mode = replayMode;
    boolean own = name == null || name.isBlank() || playerKey(name).equals(playerKey(death.player));
    if (state == LOGGED_IN && mode == SHARE && onHcw() && name != null && !name.isBlank()
        && (!own || loss.ack == DeathLife.Ack.CONFIRMED && loss.matches(name, client.getWorld())))
      worker.forwardAnnouncement(event);
    worker.onBroadcast(death, event.getTimestamp(), mode == SHARE ? name : null);
    if (own) {
      observeLoss(player, DeathConfirmation.Signal.ANNOUNCEMENT, death.player, true);
    } else if (mode != LOCAL && death.killedBy(name)
        && onHcw()) {
      observe(recordingPlayer(player), new Sample(), death, null, false);
    }
  }

  @Subscribe public void onGameStateChanged(GameStateChanged e) {
    GameState state = e.getGameState();
    boolean logout = state == LOGIN_SCREEN, disconnect = state == HOPPING || state == CONNECTION_LOST;
    if (logout || disconnect) resetLife();
    else if (state != LOGGED_IN) pov.suspend(now());
    var worker = engine;
    if (state == LOGGED_IN && worker != null) worker.regularWorld(!onHcw());
    if (logout) replayChat.clear();
    if (disconnect) replayChat.stopAnnouncements();
    if (worker != null) worker.setClientRevision(state == LOGGED_IN ? client.getRevision() : 0);
    if (state == LOGGED_IN || logout) {
      if (worker != null) refreshAudience(worker);
      if (logout) filtersChanged();
      else withHistory(window, ReplayHistoryPanel::refreshArchive);
    }
    if (logout) {
      hiscores.cancel();
      bankValue.stop();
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
