package se.sandr.killcam;

import java.awt.Dimension;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import javax.inject.Inject;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID;
import se.sandr.killcam.cache.IndexType;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.ExternalPluginsChanged;
import net.runelite.client.events.ProfileChanged;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.input.KeyManager;
import net.runelite.client.input.MouseManager;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.ImageUtil;
import net.runelite.api.widgets.Widget;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** Records the local player and owns the in-client replay lifecycle. */
final class KillCamRuntime {
  static final String CONFIG_GROUP = "hcwkillcam";
  private static final boolean DEVELOPMENT_CAPTURE = KillCamRuntime.class.getResource("/hcw-dev-bundle") != null;
  private static final HttpUrl LIVE_RELAY = DEVELOPMENT_CAPTURE
      || KillCamRuntime.class.getResource("/hcw-live-relay") == null
      ? null : HttpUrl.get("https://hcw.sandr.se/api/killcam/events");
  // A local preview explicitly promises to keep data on this device. A shared
  // configuration profile must never turn that choice into an upload consent.
  private static final String MODE_PROMPT_SEEN_KEY = LIVE_RELAY == null
      ? "localModePromptSeen" : "replayModePromptSeen";
  private static final String SHARING_ACCEPTED_KEY = SharingNotice.acceptanceKey(LIVE_RELAY != null);
  private static final String SHARING_TITLE = LIVE_RELAY == null ? "Local replay test" : "Death Replay Sharing";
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
  private ReplayHistoryPanel history;
  private FavoriteReplays favorites;
  enum ReplayMode {
    LOCAL, SHARE, VIEWER_ONLY;

    boolean needsConfirmationFrom(ReplayMode previous, boolean online) {
      // Going from sharing to viewing only reduces permissions on the same connection.
      return this != previous && (this == SHARE || (this == VIEWER_ONLY && previous == LOCAL && online));
    }
  }
  private volatile ReplayMode replayMode = ReplayMode.LOCAL;
  private final ReplayChat replayChat = new ReplayChat();
  private boolean writingReplayMode;
  private volatile KillCamConfig.Audience audience = KillCamConfig.Audience.ALL;
  private long nextAudienceRefresh;
  private IronWorldsPanel ironOptions;
  private long modeChange;
  private NPC opponent;
  private ActorData lastPlayer, lastOpponent;
  private OverheadData lastOverheads;
  private int lastOpponentId = -1;
  private final IdentityHashMap<Projectile, Integer> shots = new IdentityHashMap<>();
  private final IdentityHashMap<Projectile, Player> pendingShots = new IdentityHashMap<>();
  private final ReplayCrowdCapture crowd = new ReplayCrowdCapture();
  private final ReplayLootCapture loot = new ReplayLootCapture();
  private final ReplayArenaCapture arena = new ReplayArenaCapture();
  private final IronLoss iron = new IronLoss();
  private ReplayCamera camera;
  private ReplayLevels.State skills;
  private boolean skillUpdate = true;
  private int testKind;
  private int lastDevHp = -1;
  private ReplayItems devItems;
  private boolean devItemsChanged = true;
  private final DeathConfirmation loss = new DeathConfirmation();
  private String recordingDeathPlayer;
  private long recordingDeathUntil;
  private long lastPulse, nextMotion, nextArena, nextOpponentSearch;

  static long now() {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
  }

  public void start(PluginDirectory pluginDirectory) {
    migratePreferences();
    ironOptions = new IronWorldsPanel(config);
    String savedSound = settings.getConfiguration(CONFIG_GROUP, KillCamConfig.REPLAY_SOUND_KEY);
    boolean hasCustomSound = settings.getConfiguration(CONFIG_GROUP, CUSTOM_SOUND_FILE_KEY) != null;
    if ("CHOOSE_FILE".equals(savedSound)
        || (KillCamConfig.ReplaySound.CUSTOM_FILE.name().equals(savedSound) && !hasCustomSound)) {
      settings.setConfiguration(CONFIG_GROUP, KillCamConfig.REPLAY_SOUND_KEY,
          hasCustomSound ? KillCamConfig.ReplaySound.CUSTOM_FILE : KillCamConfig.ReplaySound.ICE_BARRAGE);
    }
    favorites = new FavoriteReplays(pluginDirectory);
    customSound = new CustomReplaySound(pluginDirectory, audioPlayer);
    window =
        new ReplayWindow(
            () -> client.isStretchedEnabled() ? client.getRealDimensions()
                : new Dimension(client.getCanvasWidth(), client.getCanvasHeight()),
            settings.getConfiguration(CONFIG_GROUP, POSITION_KEY, Point.class),
            position -> {
              if (position == null) settings.unsetConfiguration(CONFIG_GROUP, POSITION_KEY);
              else settings.setConfiguration(CONFIG_GROUP, POSITION_KEY, position);
            },
            area -> settings.setConfiguration(CONFIG_GROUP, KillCamConfig.REPLAY_AREA_KEY, area),
            (id, op, a, b) -> {
              ReplayEngine worker = engine;
              if (worker != null) worker.control(id, op, a, b);
            });
    ReplayWindow viewer = window;
    overlays.add(viewer);
    keys.registerKeyListener(viewer);
    mouse.registerMouseListener(viewer);
    mouse.registerMouseWheelListener(viewer);
    viewer.setReplayArea(config.replayArea());
    game.invokeLater(() -> viewer.setFixed(!client.isResized()));
    engine = new ReplayEngine(new ReplayEngine.Listener() {
      @Override public void loadAssets(ReplayEngine.Assets assets, CacheRequest request, ReplayClip clip) {
        AssetJob job = new AssetJob(client, assets, request);
        game.invokeLater(() -> window != viewer || !assets.active() || job.getAsBoolean());
      }

      @Override public void open(int id, ReplayClip clip, boolean cached) {
        viewer.open(id, clip);
        game.invokeLater(() -> {
          if (window != viewer) return;
          if (clip.stats != null) showReplayStats(viewer, id, clip.stats);
          viewer.loadMenuFont(client);
          var coins = items.getImage(ItemID.COINS, 10_000, false);
          coins.onLoaded(() -> viewer.setCoinIcon(id, coins));
          viewer.configureItems(id, sprites, () -> game.invokeLater(() ->
              window != viewer || viewer.loadItems(id, sprites, items, client.getItemCount())));
        });
      }

      @Override public void frame(byte[] frame) { viewer.frame(frame); }
      @Override public void frame(ReplayRaster source) { viewer.frame(source.header.array(), source); }
      @Override public void end() { viewer.end(); }
      @Override public void death() {
        if (window == viewer && soundEnabled(config)) queueDeathSound(viewer);
      }

      @Override public void received(RecentDeaths.Death entry) {
        SwingUtilities.invokeLater(() -> {
          if (window == viewer && history != null) history.received(entry);
        });
      }

      @Override public void newDeath(RecentDeaths.Death entry) {
        game.invokeLater(() -> {
          if (window == viewer && client.getGameState() == GameState.LOGGED_IN)
            replayChat.ready(client, entry);
        });
      }

      @Override public void announcement(HcwNotice notice) {
        game.invokeLater(() -> {
          if (window == viewer && client.getGameState() == GameState.LOGGED_IN && config.hcwAnnouncements()
              && !client.getWorldType().contains(WorldType.HARDCORE_MAIN))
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
        SwingUtilities.invokeLater(() -> {
          if (window == viewer && history != null) history.ownDeathSaved(entry);
        });
      }

      @Override public void deliveryChanged(RecentDeaths.Death entry) {
        SwingUtilities.invokeLater(() -> {
          if (window == viewer && history != null) history.deliveryChanged(entry);
        });
      }

      @Override public void notice(String notice) {
        game.invokeLater(() -> {
          if (window == viewer && client.getGameState() == GameState.LOGGED_IN)
            client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", notice, null);
        });
      }
    }, DEVELOPMENT_CAPTURE);
    ReplayEngine started = engine;
    camera = new ReplayCamera(started.inbox, started::playRecentDeath,
        settings.getConfiguration(CONFIG_GROUP, CAMERA_POSITION_KEY, Point.class),
        position -> {
          if (position == null) settings.unsetConfiguration(CONFIG_GROUP, CAMERA_POSITION_KEY);
          else settings.setConfiguration(CONFIG_GROUP, CAMERA_POSITION_KEY, position);
        });
    updateDisplay(viewer, started);
    updateFilters(started);
    started.notices(config.hcwAnnouncements());
    started.setClientRevision(0);
    game.invokeLater(() -> {
      if (engine == started && client.getGameState() == GameState.LOGGED_IN) {
        started.regularWorld(!client.getWorldType().contains(WorldType.HARDCORE_MAIN));
        started.setClientRevision(client.getRevision());
      }
    });
    createHistory(engine, favorites, new DownloadedReplays(pluginDirectory, System::currentTimeMillis));
    restoreReplayMode(true);
    if (DEVELOPMENT_CAPTURE)
      org.slf4j.LoggerFactory.getLogger(KillCamRuntime.class).info("HC Kill Cam development capture ready");
  }

  private void createHistory(ReplayEngine worker, FavoriteReplays favorites, DownloadedReplays downloads) {
    SwingUtilities.invokeLater(() -> {
      if (engine != worker) return;
      history = new ReplayHistoryPanel(worker, favorites, downloads,
          entry -> showIncomingDeath(window, new DeathBroadcast.Death(entry.player, null, Integer.toString(entry.total))),
          death -> playFromHistory(worker, revision -> worker.playHistoryDeath(death, revision)),
          entry -> playFromHistory(worker, revision -> worker.playFavorite(favorites, entry, revision)),
          demo -> playFromHistory(worker, revision -> worker.playDemo(demo, revision)),
          () -> Boolean.parseBoolean(settings.getConfiguration(CONFIG_GROUP, HIDE_DEMOS_KEY)),
          hidden -> settings.setConfiguration(CONFIG_GROUP, HIDE_DEMOS_KEY, hidden));
      if (LIVE_RELAY != null) {
        history.offerModes(() -> chooseFromHistory(worker, ReplayMode.SHARE),
            () -> chooseFromHistory(worker, ReplayMode.VIEWER_ONLY));
        // Existing viewers and sharers should not be interrupted when the game starts.
        history.onOpen(() -> {
          if (worker == engine && claimHighlights())
            SharingNotice.Prompt.withHighlights(false).show(client.getCanvas(), KillCamPlugin.NAME);
        });
      }
      if (DEVELOPMENT_CAPTURE)
        history.addUploadPreview(() -> playFromHistory(worker, revision -> worker.playDemo(ReplayDemo.first(), revision)));
      historyButton = NavigationButton.builder()
          .tooltip(KillCamPlugin.NAME)
          .icon(ImageUtil.resizeImage(ImageUtil.loadImageResource(KillCamRuntime.class, "history-icon.png"), 24, 24))
          .panel(history)
          .priority(8)
          .build();
      toolbar.addNavigation(historyButton);
      // ClientToolbar adds the panel on the next Swing event. Scope discovery to its sidebar.
      SwingUtilities.invokeLater(() -> {
        if (engine == worker && history != null) ironOptions.start(history.getWrappedPanel().getParent());
      });
    });
  }

  private void playFromHistory(ReplayEngine worker, IntConsumer play) {
    long session = worker.session();
    game.invokeLater(() -> {
      if (engine != worker || worker.session() != session) return;
      if (client.getGameState() == GameState.LOGGED_IN) {
        play.accept(client.getRevision());
      } else {
        SwingUtilities.invokeLater(() -> {
          if (engine == worker && history != null) history.playbackUnavailable();
        });
      }
    });
  }

  private CompletableFuture<Boolean> showIncomingDeath(ReplayWindow viewer, DeathBroadcast.Death death) {
    CompletableFuture<Boolean> result = new CompletableFuture<>();
    game.invokeLater(() -> {
      if (window != viewer || client.getGameState() != GameState.LOGGED_IN || !matchesDeathAudience(death.player)) {
        result.complete(false);
        return;
      }
      int minimum = config.minimumTotalLevel();
      result.complete(minimum <= 0 || death.totalLevel >= minimum);
    });
    return result.completeOnTimeout(false, 12, TimeUnit.SECONDS);
  }

  private boolean matchesDeathAudience(String player) {
    KillCamConfig.Audience current = audience;
    if (current == KillCamConfig.Audience.ALL) return true;
    if (current.friends && client.isFriended(player, false)) return true;
    ClanSettings clan = current.clan ? client.getClanSettings() : null;
    return clan != null && clan.findMember(player) != null;
  }

  private boolean oldFlag(String key) {
    return Boolean.parseBoolean(settings.getConfiguration(CONFIG_GROUP, key));
  }

  private void migratePreferences() {
    if (oldFlag("displayMigrated")) return;
    // RuneLite seeds the new keys with their defaults before starting the plugin.
    if (config.display() == KillCamConfig.Display.CAMERA) {
      KillCamConfig.Display mode = KillCamConfig.Display.migrate(oldFlag("autoPlayDeathsOptIn"),
          oldFlag("pauseAutomaticReplays"), !"false".equals(settings.getConfiguration(CONFIG_GROUP, "cameraNotifications")));
      settings.setConfiguration(CONFIG_GROUP, KillCamConfig.DISPLAY_KEY, mode);
    }
    if (config.audience() == KillCamConfig.Audience.ALL)
      settings.setConfiguration(CONFIG_GROUP, KillCamConfig.AUDIENCE_KEY,
          KillCamConfig.Audience.from(oldFlag("friendsDeaths"), oldFlag("clanDeaths")));
    settings.setConfiguration(CONFIG_GROUP, "displayMigrated", true);
  }

  private void updateDisplay(ReplayWindow viewer, ReplayEngine worker) {
    KillCamConfig.Display mode = config.display();
    worker.display(mode);
    if (camera != null) viewer.camera(camera, mode == KillCamConfig.Display.CAMERA);
    if (customSound != null) customSound.stop();
  }

  private void updateFilters(ReplayEngine worker) {
    KillCamConfig.Audience previous = audience;
    audience = config.audience();
    if (audience != previous) {
      worker.audience(audience == KillCamConfig.Audience.ALL ? null : java.util.Set.of());
    }
    worker.filters(deathSources(), config.minimumTotalLevel());
    game.invokeLater(() -> {
      if (worker == engine) refreshAudience(worker);
    });
  }

  // Snapshot social lists only on the game thread. Sidebar and replay worker use immutable names.
  private void refreshAudience(ReplayEngine worker) {
    KillCamConfig.Audience selected = audience;
    if (selected == KillCamConfig.Audience.ALL) {
      worker.audience(null);
      return;
    }
    nextAudienceRefresh = now() + 15000;
    java.util.Set<String> players = new java.util.HashSet<>();
    if (client.getGameState() == GameState.LOGGED_IN) {
      FriendContainer friends = selected.friends ? client.getFriendContainer() : null;
      if (friends != null) for (Friend friend : friends.getMembers())
        if (friend != null && friend.getName() != null) players.add(RecentDeaths.playerKey(friend.getName()));
      ClanSettings clan = selected.clan ? client.getClanSettings() : null;
      if (clan != null) for (var member : clan.getMembers())
        if (member.getName() != null) players.add(RecentDeaths.playerKey(member.getName()));
    }
    if (selected == audience && worker == engine) worker.audience(players);
  }

  private void showReplayStats(ReplayWindow viewer, int id, ReplayStats stats) {
    viewer.setProfile(id, stats, ReplayStats.icon(sprites, stats.skill), ReplayStats.icon(sprites, stats.boss));
  }

  private synchronized void restoreReplayMode(boolean startup) {
    if (window == null) return;
    long change = ++modeChange;
    ReplayMode saved = config.viewerOnly() ? ReplayMode.VIEWER_ONLY
        : config.shareDeathReplays() ? ReplayMode.SHARE : ReplayMode.LOCAL;
    boolean renewConsent = LIVE_RELAY != null && saved == ReplayMode.SHARE && !sharingAccepted();
    if (renewConsent) saved = ReplayMode.LOCAL;
    applyReplayMode(saved);
    if ((LIVE_RELAY != null || DEVELOPMENT_CAPTURE) && saved == ReplayMode.LOCAL
        && (renewConsent || startup && LIVE_RELAY != null || !oldFlag(MODE_PROMPT_SEEN_KEY))) {
      ReplayWindow viewer = window;
      SwingUtilities.invokeLater(() -> askInitialSharingConsent(viewer, change));
    }
  }

  private synchronized void chooseFromHistory(ReplayEngine worker, ReplayMode choice) {
    if (worker != engine || window == null || LIVE_RELAY == null || replayMode != ReplayMode.LOCAL) return;
    ReplayWindow viewer = window;
    long change = ++modeChange;
    if (choice == ReplayMode.VIEWER_ONLY) completeModeChange(viewer, change, choice);
    else SwingUtilities.invokeLater(() -> askModeConsent(viewer, change, choice));
  }

  private boolean claimHighlights() {
    if (LIVE_RELAY == null || oldFlag(ReleaseHighlights.SEEN_KEY)) return false;
    settings.setConfiguration(CONFIG_GROUP, ReleaseHighlights.SEEN_KEY, true);
    return true;
  }

  private void askInitialSharingConsent(ReplayWindow viewer, long change) {
    if (!currentModeChange(viewer, change)) return;
    SharingNotice.Prompt prompt = claimHighlights() ? SharingNotice.Prompt.withHighlights(true)
        : new SharingNotice.Prompt(true, LIVE_RELAY != null);
    boolean accepted = prompt.show(client.getCanvas(), SHARING_TITLE);
    // Closing the window is not consent. The settings remain available in local mode.
    completeModeChange(viewer, change, accepted ? ReplayMode.SHARE : ReplayMode.LOCAL);
  }

  private void askModeConsent(ReplayWindow viewer, long change, ReplayMode requested) {
    if (!currentModeChange(viewer, change)) return;
    boolean watching = requested == ReplayMode.VIEWER_ONLY;
    SharingNotice.Prompt prompt = watching ? SharingNotice.Prompt.viewerOnly()
        : new SharingNotice.Prompt(false, LIVE_RELAY != null);
    if (prompt.show(client.getCanvas(), watching ? "Viewer only" : SHARING_TITLE))
      completeModeChange(viewer, change, requested);
  }

  private synchronized boolean currentModeChange(ReplayWindow viewer, long change) {
    return window == viewer && change == modeChange;
  }

  private synchronized void completeModeChange(ReplayWindow viewer, long change, ReplayMode mode) {
    if (!currentModeChange(viewer, change)) return;
    ++modeChange;
    if (mode == ReplayMode.SHARE) {
      settings.setConfiguration(CONFIG_GROUP, SHARING_ACCEPTED_KEY, true);
    }
    settings.setConfiguration(CONFIG_GROUP, MODE_PROMPT_SEEN_KEY, true);
    applyReplayMode(mode);
  }

  private boolean sharingAccepted() {
    return oldFlag(SHARING_ACCEPTED_KEY);
  }

  private void applyReplayMode(ReplayMode mode) {
    boolean share = mode == ReplayMode.SHARE;
    boolean watch = mode == ReplayMode.VIEWER_ONLY;
    replayMode = mode;
    hiscores.cancel();
    ReplayEngine worker = engine;
    if (worker != null) {
      worker.setRelayMode(http, mode == ReplayMode.LOCAL ? null : LIVE_RELAY, share, favorites);
      refreshArchive();
      game.invokeLater(() -> {
        if (engine == worker && replayMode == mode) {
          clearCapture();
          loss.reset();
          iron.reset();
          recordingDeathPlayer = null;
          if (watch) bankValue.stop();
          else if (share && LIVE_RELAY != null) bankValue.refreshIfNeeded();
          else bankValue.cancelRefresh();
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
        settings.setConfiguration(CONFIG_GROUP, KillCamConfig.SHARING_KEY, share);
        refresh = true;
      }
      if (config.viewerOnly() != watch) {
        settings.setConfiguration(CONFIG_GROUP, KillCamConfig.VIEWER_ONLY_KEY, watch);
        refresh = true;
      }
    } finally {
      writingReplayMode = false;
    }
    if (refresh) SwingUtilities.invokeLater(() -> events.post(new ExternalPluginsChanged()));
  }

  private synchronized void onReplayModeToggle(String key, String value) {
    if (writingReplayMode || engine == null) return;
    ReplayMode changed = KillCamConfig.SHARING_KEY.equals(key) ? ReplayMode.SHARE : ReplayMode.VIEWER_ONLY;
    boolean enabled = Boolean.parseBoolean(value);
    if (enabled == (changed == replayMode)) return;
    ReplayMode requested = enabled ? changed : ReplayMode.LOCAL;
    long change = ++modeChange;
    if (requested.needsConfirmationFrom(replayMode, LIVE_RELAY != null)) {
      ReplayWindow viewer = window;
      // Roll back only the switch. Keep recording and the current connection intact until approval.
      syncModeSettings();
      SwingUtilities.invokeLater(() -> askModeConsent(viewer, change, requested));
      return;
    }
    if (replayMode == ReplayMode.SHARE) {
      settings.unsetConfiguration(CONFIG_GROUP, SHARING_ACCEPTED_KEY);
    }
    applyReplayMode(requested);
    settings.setConfiguration(CONFIG_GROUP, MODE_PROMPT_SEEN_KEY, true);
  }

  @Subscribe
  public void onProfileChanged(ProfileChanged e) {
    game.invokeLater(bankValue::stop);
    ReplayWindow viewer = window;
    migratePreferences();
    if (viewer != null) {
      viewer.setReplayArea(config.replayArea());
      viewer.restoreCameraLocation(settings.getConfiguration(CONFIG_GROUP, CAMERA_POSITION_KEY, Point.class));
    }
    SwingUtilities.invokeLater(() -> {
      if (history != null) {
        history.updateDemoVisibility();
        ironOptions.refresh();
      }
    });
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
    replayChat.clear();
    if (ironOptions != null) SwingUtilities.invokeLater(ironOptions::stop);
    ReplayWindow viewer = window;
    window = null;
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
      overlays.remove(viewer);
    }
    SwingUtilities.invokeLater(() -> {
      if (historyButton != null) toolbar.removeNavigation(historyButton);
      if (history != null) history.close();
      historyButton = null;
      history = null;
    });
    game.invokeLater(() -> {
      if (engine == null) {
        bankValue.stop();
        clearCapture();
        loss.reset();
        recordingDeathPlayer = null;
      }
    });
  }

  private void refreshArchive() {
    SwingUtilities.invokeLater(() -> {
      if (history != null) history.refreshArchive();
    });
  }

  private void clearCapture() {
    lastDevHp = -1;
    devItems = null;
    devItemsChanged = true;
    skills = null;
    skillUpdate = true;
    shots.clear();
    pendingShots.clear();
    crowd.reset();
    arena.reset();
    loot.reset();
    opponent = null;
    lastPlayer = null;
    lastOpponent = null;
    lastOverheads = null;
    lastOpponentId = -1;
  }

  static boolean soundEnabled(KillCamConfig config) {
    return config.display() != KillCamConfig.Display.NONE && config.soundVolume() > 0
        && config.replaySound() != KillCamConfig.ReplaySound.OFF;
  }

  private void queueDeathSound(ReplayWindow target) {
    int volume = Math.max(0, Math.min(100, config.soundVolume()));
    if (volume == 0) return;
    KillCamConfig.ReplaySound selection = config.replaySound();
    if (selection == KillCamConfig.ReplaySound.CUSTOM_FILE) {
      CustomReplaySound custom = customSound;
      if (window == target && custom != null) {
        custom.play(settings.getConfiguration(CONFIG_GROUP, CUSTOM_SOUND_FILE_KEY), volume);
      }
      return;
    }
    int sound = selection.id;
    if (sound < 0) return;
    int gameVolume = Math.max(1, Math.round(SoundEffectVolume.HIGH * volume / 100f));
    long deadline = now() + 3000;
    game.invokeLater(() -> {
      if (window != target || now() >= deadline || !soundEnabled(config)
          || selection != config.replaySound()) return true;
      IndexDataBase archive = client.getIndex(IndexType.SOUNDEFFECTS.getNumber());
      if (archive == null || archive.loadData(sound, 0) == null) {
        return false;
      }
      client.playSoundEffect(sound, gameVolume);
      return true;
    });
  }

  private void chooseSoundFile(ReplayWindow target, String previous) {
    SwingUtilities.invokeLater(() -> {
      CustomReplaySound sound = customSound;
      if (window != target || sound == null || config.replaySound() != KillCamConfig.ReplaySound.CUSTOM_FILE) return;
      String fallback = previous == null || "CHOOSE_FILE".equals(previous)
          ? KillCamConfig.ReplaySound.ICE_BARRAGE.name() : previous;
      List<Filepath> files = new Filepath.Chooser()
          .setIsOpen().setAcceptsFiles().setDialogTitle("Choose replay sound")
          .addExtensionFilter("Audio files (WAV, AIFF, AU)", "wav", "wave", "aiff", "aif", "au")
          .showDialog(client.getCanvas());
      if (window != target || config.replaySound() != KillCamConfig.ReplaySound.CUSTOM_FILE) return;
      if (files == null || files.isEmpty()) {
        settings.setConfiguration(CONFIG_GROUP, KillCamConfig.REPLAY_SOUND_KEY, fallback);
        return;
      }
      sound.importFile(files.get(0)).whenComplete((saved, error) -> SwingUtilities.invokeLater(() -> {
        if (window != target || config.replaySound() != KillCamConfig.ReplaySound.CUSTOM_FILE) return;
        if (error == null) {
          settings.setConfiguration(CONFIG_GROUP, CUSTOM_SOUND_FILE_KEY, saved);
        } else {
          settings.setConfiguration(CONFIG_GROUP, KillCamConfig.REPLAY_SOUND_KEY, fallback);
          JOptionPane.showMessageDialog(client.getCanvas(), "Choose a readable WAV, AIFF or AU sound file up to 2 MB.",
              KillCamPlugin.NAME, JOptionPane.WARNING_MESSAGE);
        }
      }));
    });
  }

  private int deathSources() {
    return (config.watchHcw() ? ReplayDetails.HCW : 0)
        | (config.watchNormal() && config.watchHcim() ? ReplayDetails.HCIM : 0)
        | (config.watchNormal() && config.watchHcgim() ? ReplayDetails.HCGIM : 0);
  }

  @Subscribe
  public void onConfigChanged(ConfigChanged e) {
    if (!CONFIG_GROUP.equals(e.getGroup())) return;
    ReplayWindow viewer = window;
    if (viewer == null) return;
    String key = e.getKey();
    if (KillCamConfig.ANNOUNCEMENTS_KEY.equals(key)) {
      boolean enabled = config.hcwAnnouncements();
      if (engine != null) engine.notices(enabled);
      if (!enabled) game.invokeLater(replayChat::stopAnnouncements);
      return;
    }
    if (key.startsWith("watch") || KillCamConfig.MINIMUM_TOTAL_LEVEL_KEY.equals(key)
        || KillCamConfig.AUDIENCE_KEY.equals(key)) {
      if (engine != null) updateFilters(engine);
      if ("watchNormal".equals(key)) {
        if (SwingUtilities.isEventDispatchThread()) ironOptions.refresh();
        else SwingUtilities.invokeLater(ironOptions::refresh);
      }
      refreshArchive();
      return;
    }
    if (KillCamConfig.REPLAY_AREA_KEY.equals(key)) {
      viewer.setReplayArea(config.replayArea());
    } else if (CAMERA_POSITION_KEY.equals(key)) {
      viewer.restoreCameraLocation(settings.getConfiguration(CONFIG_GROUP, CAMERA_POSITION_KEY, Point.class));
    } else if (KillCamConfig.DISPLAY_KEY.equals(key)) {
      if (engine != null) updateDisplay(viewer, engine);
    } else if (KillCamConfig.REPLAY_SOUND_KEY.equals(key)) {
      CustomReplaySound sound = customSound;
      if (sound != null) sound.stop();
      if (KillCamConfig.ReplaySound.CUSTOM_FILE.name().equals(e.getNewValue())) {
        chooseSoundFile(viewer, e.getOldValue());
      }
    } else if (KillCamConfig.SOUND_VOLUME_KEY.equals(key) && config.soundVolume() == 0) {
      CustomReplaySound sound = customSound;
      if (sound != null) sound.stop();
    } else if (KillCamConfig.SHARING_KEY.equals(key) || KillCamConfig.VIEWER_ONLY_KEY.equals(key)) {
      onReplayModeToggle(key, e.getNewValue());
    }
  }

  @Subscribe
  public void onResizeableChanged(ResizeableChanged event) {
    if (window != null) window.setFixed(!event.isResized());
  }

  @Subscribe
  public void onItemContainerChanged(ItemContainerChanged event) {
    if (DEVELOPMENT_CAPTURE && (event.getContainerId() == InventoryID.INV || event.getContainerId() == InventoryID.WORN))
      devItemsChanged = true;
    if (event.getContainerId() != InventoryID.BANK || replayMode == ReplayMode.VIEWER_ONLY
        || client.getGameState() != GameState.LOGGED_IN) return;
    boolean hcw = client.getWorldType().contains(WorldType.HARDCORE_MAIN);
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
    // ChatBuilder uses four dynamic children per row. A game message is all in
    // the first child (script 199). Player chat uses both sender and body (203).
    Widget[] parts = chat.getChildren();
    if (parts == null) return;
    for (int i = 0; i < parts.length; i += 4) {
      Widget first = parts[i], second = i + 1 < parts.length ? parts[i + 1] : null;
      boolean hasBody = second != null && !second.isHidden();
      Widget line = hasBody ? second : first;
      if (line == null || (!hasBody && line.isHidden()) || !line.getBounds().contains(x, y)) continue;
      // Don't offer a menu action on a player's copy of a real link.
      if (hasBody && first != null && !first.isHidden() && !DeathBroadcast.plain(first.getText()).isBlank()) return;
      String text = line.getText();
      if (text == null || (!text.contains("Click") && !text.contains("killed"))) return;
      var linked = replayChat.match(text, now());
      if (linked != null) {
        client.getMenu().createMenuEntry(-1)
            .setOption("Play Kill Cam")
            .setType(MenuAction.RUNELITE)
            .setForceLeftClick(true)
            .onClick(entry -> {
              if (engine == worker) worker.playRecentDeath(linked);
            });
        return;
      }
      var messages = client.getChatLineMap();
      int revision = client.getRevision();
      RecentDeaths.Death death = DeathBroadcast.matching(text,
          messages.get(ChatMessageType.BROADCAST.getType()), worker, revision);
      if (death == null) death = DeathBroadcast.matching(text,
          messages.get(ChatMessageType.GAMEMESSAGE.getType()), worker, revision);
      if (death != null) {
        var id = death.id;
        Menu menu = client.getMenu();
        MenuEntry[] entries = menu.getMenuEntries();
        boolean hasAction = Arrays.stream(entries).anyMatch(entry -> entry.getType() != MenuAction.CANCEL);
        boolean manual = config.display() == KillCamConfig.Display.CAMERA;
        menu.createMenuEntry(manual || !hasAction ? -1 : Math.min(1, entries.length - 1))
            .setOption("Play Kill Cam")
            .setType(MenuAction.RUNELITE)
            .setForceLeftClick(manual)
            .onClick(entry -> {
              if (engine == worker) worker.playRecentDeath(id);
            });
      }
      return;
    }
  }

  private boolean eligible() {
    Player player = client.getLocalPlayer();
    return engine != null
        && client.getGameState() == GameState.LOGGED_IN && player != null
        && (DEVELOPMENT_CAPTURE || client.getWorldType().contains(WorldType.HARDCORE_MAIN)
            || iron.source(player.getName(),client.getWorld(),now()) != 0
            || (now() <= recordingDeathUntil && recordingDeathPlayer != null
                && recordingDeathPlayer.equals(player.getName())));
  }

  @Subscribe
  public void onCommandExecuted(CommandExecuted event) {
    ReplayEngine worker = engine;
    if (worker == null || client.getGameState() != GameState.LOGGED_IN) return;
    if (DEVELOPMENT_CAPTURE && "killcamtest".equalsIgnoreCase(event.getCommand())) {
      String[] args = event.getArguments();
      String type = args.length == 1 ? args[0] : "";
      if ("battle".equalsIgnoreCase(type)) {
        worker.playBattle(client.getRevision());
        return;
      }
      if (args.length > 1 || !type.isEmpty() && !"hcw".equalsIgnoreCase(type)
          && !"hcim".equalsIgnoreCase(type) && !"hcgim".equalsIgnoreCase(type)) {
        client.addChatMessage(ChatMessageType.GAMEMESSAGE,"","Usage: ::killcamtest [hcw|hcim|hcgim|battle]",null);
        return;
      }
      testKind = "hcim".equalsIgnoreCase(type) ? ReplayDetails.HCIM
          : "hcgim".equalsIgnoreCase(type) ? ReplayDetails.HCGIM : ReplayDetails.HCW;
      try {
        if ((deathSources() & testKind) == 0)
          client.addChatMessage(ChatMessageType.GAMEMESSAGE,"","Local test only. Enable " + ReplayDetails.label(testKind)
              + " in Types of deaths for notifications.",null);
        observe(null, null, false, null, true);
      } finally { testKind = 0; }
      return;
    }
    if ("killcamdemo".equalsIgnoreCase(event.getCommand())) {
      String[] args = event.getArguments();
      ReplayDemo demo = args.length == 1 ? ReplayDemo.named(args[0]) : null;
      if (args.length == 0 || demo != null) worker.playDemo(demo, client.getRevision());
      else client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
          "Usage: ::killcamdemo [cg|doom|obor]", null);
      return;
    }
    Player player = client.getLocalPlayer();
    if (player != null && player.getName() != null && "deathreplay".equalsIgnoreCase(event.getCommand())) {
      worker.playLatestDeath(replayMode == ReplayMode.LOCAL ? player.getName() : null, client.getRevision());
    }
  }

  static class ActorData {
    int x, y, yaw, seq, frame;
    MotionData motion;
    ReplayPrecision.Spot[] spots;

    static ActorData from(Actor a) {
      return from(a, false);
    }

    static ActorData from(Actor a, boolean precise) {
      ActorData d = new ActorData();
      WorldPoint p = renderedTile(a);
      d.x = p.getX();
      d.y = p.getY();
      d.yaw = a.getCurrentOrientation() & 2047;
      int seq = a.getAnimation();
      d.seq = seq >= 0 ? seq : a.getPoseAnimation();
      d.frame = Math.max(0, seq >= 0 ? a.getAnimationFrame() : a.getPoseAnimationFrame());
      LocalPoint point = precise ? a.getLocalLocation() : null;
      if (point != null && a.getWorldView() != null) {
        int movement = a.getPoseAnimation();
        int mask = Perspective.LOCAL_TILE_SIZE - 1;
        d.motion = new MotionData(point.getX() & mask, point.getY() & mask,
            seq >= 0 && movement != a.getIdlePoseAnimation() ? movement : -1,
            Math.max(0, a.getPoseAnimationFrame()), seq >= 0);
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
    WorldPoint server = actor.getWorldLocation();
    LocalPoint point = actor.getLocalLocation();
    WorldView view = actor.getWorldView();
    return point == null || view == null
        ? server
        : WorldPoint.fromLocal(view, point.getX(), point.getY(), server.getPlane());
  }

  static int observedNpcModel(NPC npc) {
    return resolvedNpcModel(npc);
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
    // Scene-local actor key, remapped to a public fighter slot before sharing.
    int hitPlayer = -1;
    ActorData actor;
    NpcData npc;
    int[] camera;
    int hp, max_hp;
    int[] hit;
    ShotData shot;
    boolean visible = true;
  }

  static class Sample {
    int world, plane, revision;
    int[] chunks;
    String name;
    CacheRequest.Look look;
    ReplayCrowd.Observation[] crowd;
    ReplayCrowd.Shot crowdShot;
    List<ReplayLoot.Stack> loot = List.of();
    ReplayArena.Snapshot arena = ReplayArena.Snapshot.EMPTY;
    boolean devCapture, test, rich;

    boolean ordinaryDev() {
      return devCapture && !hcw && kind == ReplayDetails.HCW && !test;
    }
    State state;
    OverheadData overheads;
    ReplayStats stats;
    ReplayItems items;
    int pkVictimTotalLevel;
    String fallenOpponent; // Local timing hint only. The broadcast still has to confirm the killer.
    LocalBankValue.Report bank;
    boolean hcw, death;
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

  // RuneLite exposes camera angles in JAU14. Actor headings and the replay format use JAU11.
  static int replayAngle(int angle14) {
    return (angle14 & 16383) >>> 3;
  }

  static int[] chunks(Player p, ActorData rendered) {
    WorldView v = p.getWorldView();
    if (v == null || !v.isInstance()) return null;
    // ReplayRecorder stores the rendered tile as the origin. During a run the server tile
    // may already be across the next chunk boundary, shifting the whole map by eight tiles.
    int[][] map = v.getInstanceTemplateChunks()[p.getWorldLocation().getPlane()];
    int bx = (rendered.x - v.getBaseX()) >> 3, by = (rendered.y - v.getBaseY()) >> 3;
    int[] out = new int[25];
    for (int i = 0; i < 5; i++)
      for (int j = 0; j < 5; j++) {
        int x = bx + i - 2, y = by + j - 2;
        out[i * 5 + j] = x >= 0 && x < map.length && y >= 0 && y < map[x].length ? map[x][y] : -1;
      }
    return out;
  }

  private void observe(int[] hit, ShotData shot, boolean death) {
    observe(hit, shot, death, null);
  }

  private void observe(int[] hit, ShotData shot, boolean death, ReplayCrowd.Shot crowdShot) {
    observe(hit, shot, death, crowdShot, false);
  }

  private void observe(int[] hit, ShotData shot, boolean death, ReplayCrowd.Shot crowdShot, boolean test) {
    observe(hit, shot, death, crowdShot, test, null);
  }

  private void observe(int[] hit, ShotData shot, boolean death, ReplayCrowd.Shot crowdShot, boolean test,
      DeathBroadcast.Death pk) {
    observe(hit, shot, death, crowdShot, test, pk, null, false, null);
  }

  private void observe(int[] hit, ShotData shot, boolean death, ReplayCrowd.Shot crowdShot, boolean test,
      DeathBroadcast.Death pk, Player hitPlayer, boolean ownHit, String fallenOpponent) {
    if (!eligible()) return;
    long t = now();
    ReplayEngine worker = engine;
    boolean pkSnapshot = pk != null || fallenOpponent != null;
    if (worker == null || !worker.captureDue(t, death || test || pkSnapshot || hit != null || shot != null || crowdShot != null)) return;
    Player p = client.getLocalPlayer();
    if (p.getPlayerComposition() == null) return;
    // Keep the NPC associated with this shot even when the player has already retargeted.
    if (shot == null && p.getInteracting() instanceof NPC) opponent = (NPC) p.getInteracting();
    if (opponent != null && p.getWorldLocation().distanceTo(opponent.getWorldLocation()) > 24)
      opponent = null;
    if (opponent == null && p.getWorldView() != null && t >= nextOpponentSearch) {
      nextOpponentSearch = t + 200;
      for (NPC n : p.getWorldView().npcs())
        if (n.getInteracting() == p) {
          opponent = n;
          break;
        }
    }
    Sample s = new Sample();
    s.name = p.getName();
    if (s.name == null) return;
    s.world = client.getWorld();
    s.revision = client.getRevision();
    s.plane = p.getWorldLocation().getPlane();
    s.hcw = client.getWorldType().contains(WorldType.HARDCORE_MAIN);
    s.devCapture = DEVELOPMENT_CAPTURE;
    s.rich = true;
    s.test = test;
    int ironKind = iron.source(s.name,s.world,t);
    if (!s.hcw && ironKind != 0) s.kind = ironKind;
    if (test && testKind != 0) s.kind = testKind;
    int hp = Math.max(0, client.getBoostedSkillLevel(Skill.HITPOINTS));
    // A fatal stat update can reach us before ActorDeath, or be the only signal before a map load.
    if (s.ordinaryDev() && hp == 0 && lastDevHp > 0) death = true;
    s.death = death && (s.hcw || ironKind != 0 || s.ordinaryDev());
    if (skills == null || skillUpdate || death || test || pkSnapshot) {
      skills = SkillTab.capture(client,skills,s.death);
      skillUpdate = false;
    }
    s.levels = skills;
    s.fallenOpponent = fallenOpponent;
    if (s.death || s.test || pkSnapshot) s.stats = ReplayStats.capture(client);
    if (s.ordinaryDev()) {
      // Preserve the last known inventory if the only death signal arrives during respawn.
      if (devItemsChanged || s.death) {
        devItems = captureItems(client);
        devItemsChanged = false;
      }
      s.items = devItems;
    } else if (s.death || s.test || pkSnapshot) s.items = captureItems(client);
    if (pk != null) s.pkVictimTotalLevel = pk.totalLevel;
    if ((s.death || s.test) && replayMode != ReplayMode.VIEWER_ONLY)
      s.bank = bankValue.reportFor(s.name, s.hcw);
    s.look = CacheRequest.Look.from(p.getPlayerComposition());
    State d = new State();
    s.state = d;
    d.actor = ActorData.from(p, true);
    s.chunks = chunks(p, d.actor);
    d.hp = hp;
    d.max_hp = client.getRealSkillLevel(Skill.HITPOINTS);
    d.camera = ReplayClip.standardCamera();
    d.hit = hit;
    d.shot = shot;
    s.overheads = OverheadData.capture(p, opponent);
    int opponentModel = opponent == null ? -1 : observedNpcModel(opponent);
    if (opponentModel >= 0) {
      NpcData n = new NpcData();
      n.id = opponentModel;
      n.hp = opponent.getHealthRatio();
      n.scale = opponent.getHealthScale();
      n.actor = ActorData.from(opponent, true);
      if (n.actor.motion != null) n.index = opponent.getIndex();
      d.npc = n;
    }
    if (opponent != null && opponentModel != lastOpponentId) crowd.sampleChanged();
    s.crowd = crowd.sample(p, opponent, t, client.getGameCycle(), ownHit ? hitPlayer : null);
    if (hitPlayer != null) {
      d.hitPlayer = crowd.playerTarget(hitPlayer, s.crowd);
      if (d.hitPlayer < 0) return; // A missing actor must never turn into damage on the recorder.
    }
    if (d.npc != null) d.npc.crowdKey = crowd.key(opponent);
    s.arena = arena.current();
    s.loot = loot.sample(p.getWorldView(), s.plane);
    s.crowdShot = crowdShot;
    if (worker.observe(t, s, pk == null ? null : pk.player)) {
      lastDevHp = s.ordinaryDev() ? hp : -1;
      if (s.death && !s.ordinaryDev()) {
        recordingDeathPlayer = s.name;
        recordingDeathUntil = t + ReplayClip.AFTER;
        if (s.hcw) loss.marked(t);
        else iron.marked(t);
      }
      lastPlayer = d.actor;
      lastOverheads = s.overheads;
      lastOpponent = d.npc == null ? null : d.npc.actor;
      lastOpponentId = d.npc == null ? -1 : d.npc.id;
    }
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
    if (DEVELOPMENT_CAPTURE && (lastDevHp > 0 || client.getGameState() == GameState.LOADING)
        && event.getSkill() == Skill.HITPOINTS
        && event.getBoostedLevel() == 0) localDeathSignal();
  }

  private void updateIron() {
    Player p = client.getLocalPlayer();
    if (p == null || client.getGameState() != GameState.LOGGED_IN) return;
    if (client.getWorldType().contains(WorldType.HARDCORE_MAIN)) { iron.reset(); return; }
    iron.update(p.getName(),client.getWorld(),client.getAccountType(),
        client.getVarbitValue(net.runelite.api.gameval.VarbitID.GIM_HARDCORE_DEATHS),now());
    long t = now(), marker = iron.ready(t);
    if (engine != null && marker >= 0 && engine.confirm(t,marker)) iron.confirmed();
  }

  @Subscribe
  public void onGameTick(GameTick e) {
    replayChat.expire(now());
    skillUpdate = true;
    updateIron();
    ReplayEngine worker = engine;
    if (worker != null && audience != KillCamConfig.Audience.ALL && now() >= nextAudienceRefresh)
      refreshAudience(worker);
    if (worker != null && replayMode != ReplayMode.LOCAL) {
      Player player = client.getLocalPlayer();
      worker.localPlayerName(player == null ? null : player.getName());
    }
    if (worker != null && loss.active(now())) {
      Player player = client.getLocalPlayer();
      if (player != null && loss.matches(player.getName(), client.getWorld())) advanceLoss(worker);
    }
    shots.values().removeIf(t -> t < client.getGameCycle());
    observe(null, null, false);
  }

  // ClientTick already runs once per game cycle. A second wall-clock timer at 20 ms
  // would miss cycles when the client dispatches two ticks close together.
  static int motionInterval(Player player, NPC opponent) {
    if (player.getInteracting() != null || player.getHealthRatio() >= 0
        || opponent != null && opponent.getInteracting() == player) return 0;
    return 40;
  }

  @Subscribe
  public void onClientTick(ClientTick e) {
    long t = now();
    ReplayEngine worker = engine;
    if (worker == null) return;
    if (!pendingShots.isEmpty()) retryShots();
    boolean detailed = !worker.lowOnMemory();
    if (detailed && t >= nextMotion && eligible()) {
      Player player = client.getLocalPlayer();
      nextMotion = t + motionInterval(player, opponent);
      int opponentModel = opponent == null ? -1 : observedNpcModel(opponent);
      boolean arenaChanged = false;
      if (t >= nextArena) {
        nextArena = t + 100;
        arenaChanged = arena.sample(client, player, opponent);
        boolean zulrah = ReplayCrowdCapture.zulrah(opponent) || ReplayCrowdCapture.zulrah(player.getInteracting());
        if (zulrah || player.getInteracting() != null) checkProjectiles(player, zulrah);
      }
      if (arenaChanged || loot.dirty() || crowd.needsSample(t) || ActorData.from(player, true).changedFrom(lastPlayer)
          || OverheadData.capture(player, opponent).changedFrom(lastOverheads)
          || opponentModel != lastOpponentId
          || (opponentModel >= 0 && ActorData.from(opponent, true).changedFrom(lastOpponent))) {
        observe(null, null, false);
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

  @Subscribe
  public void onGameObjectSpawned(GameObjectSpawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getGameObject());
  }

  @Subscribe
  public void onGameObjectDespawned(GameObjectDespawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getGameObject());
  }

  @Subscribe
  public void onGroundObjectSpawned(GroundObjectSpawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getGroundObject());
  }

  @Subscribe
  public void onGroundObjectDespawned(GroundObjectDespawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getGroundObject());
  }

  @Subscribe
  public void onWallObjectSpawned(WallObjectSpawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getWallObject());
  }

  @Subscribe
  public void onWallObjectDespawned(WallObjectDespawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getWallObject());
  }

  @Subscribe
  public void onDecorativeObjectSpawned(DecorativeObjectSpawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getDecorativeObject());
  }

  @Subscribe
  public void onDecorativeObjectDespawned(DecorativeObjectDespawned e) {
    if (eligible()) arena.sceneObjectChanged(e.getDecorativeObject());
  }

  @Subscribe
  public void onAnimationChanged(AnimationChanged e) {
    Player local = client.getLocalPlayer();
    if (local == null || !eligible()) return;
    Actor actor = e.getActor();
    if (actor instanceof Player && actor != local
        && (actor.getInteracting() == local || local.getInteracting() == actor)) {
      crowd.sampleChanged();
      observe(null, null, false);
    } else if (actor == local || actor == opponent) {
      if (actor == local && local.getInteracting() instanceof Player) crowd.sampleChanged();
      observe(null, null, false);
    }
  }

  @Subscribe
  public void onInteractingChanged(InteractingChanged e) {
    Player local = client.getLocalPlayer();
    if (local != null && ((e.getSource() == local && e.getTarget() instanceof Player)
        || (e.getTarget() == local && e.getSource() instanceof Player))) {
      crowd.rosterChanged();
      crowd.sampleChanged();
      observe(null, null, false);
    }
  }

  @Subscribe
  public void onHitsplatApplied(HitsplatApplied e) {
    if (!eligible()) return;
    Actor a = e.getActor();
    Player p = client.getLocalPlayer();
    if (a == p) observe(hit(0, e.getHitsplat()), null, false);
    else if (a instanceof Player && (ReplayCrowdCapture.relevantHit(p,(Player) a,e.getHitsplat().isMine())
        || crowd.recentlyFought((Player) a, now()))) {
      observe(hit(0, e.getHitsplat()), null, false, null, false, null, (Player) a, e.getHitsplat().isMine(), null);
    }
    else if (a instanceof NPC && (a == opponent || a == p.getInteracting())) {
      opponent = (NPC) a;
      observe(hit(1, e.getHitsplat()), null, false);
    }
  }

  private static int[] hit(int target, Hitsplat hit) {
    int amount = hit.getAmount();
    int type = hit.getHitsplatType();
    int standard = amount == 0 ? ReplaySprites.BLOCK_ME : ReplaySprites.DAMAGE_ME;
    if (type == standard || type < 0 || type > 32765) return new int[] {target, amount};
    // Keep 0/1 compatible with old files. Use the other signed values for type and target.
    return new int[] {target == 0 ? type + 2 : -type - 1, amount};
  }

  @Subscribe
  public void onProjectileMoved(ProjectileMoved e) {
    if (eligible()) captureProjectile(e.getProjectile(), client.getLocalPlayer(), client.getGameCycle());
  }

  // The first move can precede interaction or the opponent's roster entry. Recheck only
  // our attacks and Zulrah's ground attacks, retaining the original game-cycle timing.
  private void checkProjectiles(Player player, boolean zulrah) {
    int cycle = client.getGameCycle();
    int checked = 0;
    Actor target = player.getInteracting();
    for (Projectile proj : client.getProjectiles()) {
      if (++checked > 32) break;
      if (proj.getEndCycle() <= cycle || shots.containsKey(proj)) continue;
      if (zulrah && ReplayCrowdCapture.zulrahEffect(proj.getId())
          || proj.getSourceActor() == player
          || target != null && proj.getTargetActor() == target && proj.getSourceActor() == null)
        captureProjectile(proj, player, cycle);
    }
  }

  // A tile projectile may only get one movement event. Recheck our unresolved
  // spells one cycle after launch even if the player is no longer interacting.
  private void retryShots() {
    if (!eligible()) {
      pendingShots.clear();
      return;
    }
    Player player = client.getLocalPlayer();
    int cycle = client.getGameCycle();
    var pending = pendingShots.entrySet().iterator();
    while (pending.hasNext()) {
      var entry = pending.next();
      Projectile shot = entry.getKey();
      if (entry.getValue() != player || shots.containsKey(shot) || shot.getEndCycle() <= cycle) {
        pending.remove();
      } else if (cycle > shot.getStartCycle()) {
        pending.remove();
        captureProjectile(shot, player, cycle);
      }
    }
  }

  private void captureProjectile(Projectile proj, Player p, int cycle) {
    if (shots.containsKey(proj)) return;
    Actor source = crowd.shooter(proj, p);
    if (source == p && proj.getTargetActor() == null && cycle <= proj.getStartCycle()
        && proj.getStartCycle() - cycle <= 250 && proj.getEndCycle() > proj.getStartCycle() + 1
        && ReplayCasts.boltBlastOrWave(proj.getId() - 1)
        && (pendingShots.size() < 4 || pendingShots.containsKey(proj))) {
      pendingShots.put(proj, p);
      return;
    }
    ReplayCrowd.Shot crowdShot = crowd.shot(proj, p, cycle, source);
    ShotData shot = playerShot(proj, p, cycle, crowdShot, source);
    if (shot == null && crowdShot == null) return;
    // A tile-only source can become identifiable once the NPC roster is sampled.
    if (shot == null && !crowdShot.npcShot && source == null
        && (ReplayCrowdCapture.zulrahEffect(proj.getId()) || proj.getTargetActor() != null && proj.getTargetActor() != p))
      return;
    shots.put(proj, proj.getEndCycle());
    if (shot == null && !crowd.acceptShot(cycle)) return;
    if (shot != null) {
      Actor npc = shot.outgoing ? proj.getTargetActor() : source;
      if (npc instanceof NPC) opponent = (NPC) npc;
    }
    observe(null, shot, false, shot == null ? crowdShot : null);
  }

  static ShotData playerShot(Projectile proj, Player p, int cycle, ReplayCrowd.Shot observed, Actor source) {
    boolean outgoing = source == p;
    Actor n = outgoing ? proj.getTargetActor() : source;
    if (!outgoing && proj.getTargetActor() != p) return null;
    WorldPoint other;
    if (n instanceof NPC) other = renderedTile(n);
    else if (!outgoing && n == null && observed != null && observed.npcShot) other = proj.getSourcePoint();
    else return null;
    WorldPoint pos = renderedTile(p);
    if (pos.distanceTo(other) > 24) return null;
    ShotData shot = new ShotData();
    shot.id = proj.getId();
    shot.dx = other.getX() - pos.getX();
    shot.dy = other.getY() - pos.getY();
    shot.outgoing = outgoing;
    shot.delay = (proj.getStartCycle() - cycle) * 20;
    shot.duration = (proj.getEndCycle() - proj.getStartCycle()) * 20;
    if (shot.duration <= 0 || shot.duration > 5000 || Math.abs(shot.delay) > 5000) return null;
    return shot;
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
    ReplayEngine worker = engine;
    if (worker == null) return;
    long time = now();
    int world = client.getWorld();
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    if (name == null || name.isBlank()) {
      if (!loss.duringLoad(world, signal, announcedPlayer, time)) return;
    } else {
      if (!client.getWorldType().contains(WorldType.HARDCORE_MAIN)
          && !(loss.matches(name, world) && loss.pending(world, time))) return;
      loss.signal(name, world, signal, time);
    }
    advanceLoss(worker);
  }

  private void advanceLoss(ReplayEngine worker) {
    if (loss.needsMarker(now())) observe(null, null, true);
    long time = now();
    long marker = loss.ready(time);
    // Keep the original marker until the worker has admitted the confirmation.
    if (marker >= 0 && worker.confirm(time, marker)) loss.confirmed();
  }

  @Subscribe
  public void onActorDeath(ActorDeath e) {
    if (!(e.getActor() instanceof Player)) return;
    if (e.getActor() != client.getLocalPlayer()) {
      Player target = (Player) e.getActor();
      if (client.getWorldType().contains(WorldType.HARDCORE_MAIN) && crowd.recentlyFought(target, now())
          && replayMode != ReplayMode.LOCAL && target.getName() != null)
        observe(null, null, false, null, false, null, null, false, RecentDeaths.playerKey(target.getName()));
      return;
    }
    updateIron();
    if (client.getWorldType().contains(WorldType.HARDCORE_MAIN)) observeLoss(DeathConfirmation.Signal.DEATH);
    else if (iron.source(client.getLocalPlayer().getName(),client.getWorld(),now()) != 0) {
      if (!iron.marked()) observe(null,null,true);
    }
    else if (DEVELOPMENT_CAPTURE) localDeathSignal();
  }

  private void localDeathSignal() {
    ReplayEngine worker = engine;
    if (!DEVELOPMENT_CAPTURE || worker == null || client.getWorldType().contains(WorldType.HARDCORE_MAIN)) return;
    GameState state = client.getGameState();
    if (state != GameState.LOGGED_IN && state != GameState.LOADING) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    if (name != null && iron.source(name, client.getWorld(), now()) != 0) return;
    // During LOADING the actor can already be gone. The worker can still mark the last
    // ordinary-world frame from this login, before it processes any respawn samples.
    if (state == GameState.LOGGED_IN && name != null && player.getPlayerComposition() != null)
      observe(null, null, true);
    else worker.localDeath(now(), client.getWorld(), name);
  }

  @Subscribe
  public void onWidgetLoaded(WidgetLoaded e) {
    if (e.getGroupId() == InterfaceID.HC_DEATH_CHOICE) observeLoss(DeathConfirmation.Signal.CHOICE);
  }

  @Subscribe
  public void onChatMessage(ChatMessage event) {
    ReplayEngine worker = engine;
    if (worker == null) return;
    GameState state = client.getGameState();
    if (state != GameState.LOGGED_IN && state != GameState.LOADING) return;
    String line = DeathBroadcast.announcement(event);
    if (line == null || !DeathBroadcast.fresh(event, System.currentTimeMillis())) return;
    if (event.getType() == ChatMessageType.GAMEMESSAGE && !client.getWorldType().contains(WorldType.HARDCORE_MAIN))
      iron.message(line,now());
    if (event.getType() == ChatMessageType.GAMEMESSAGE && "Oh dear, you are dead!".equals(line)) {
      // Like ActorDeath, this can mark a death but never establish a loss by itself.
      Player local = client.getLocalPlayer();
      if (local != null && !client.getWorldType().contains(WorldType.HARDCORE_MAIN)
          && iron.source(local.getName(),client.getWorld(),now()) != 0) {
        if (!iron.marked()) observe(null,null,true);
      } else if (DEVELOPMENT_CAPTURE && !client.getWorldType().contains(WorldType.HARDCORE_MAIN)) {
        localDeathSignal();
      } else observeLoss(DeathConfirmation.Signal.DEATH);
      return;
    }
    DeathBroadcast.Death death = DeathBroadcast.parse(line);
    if (death == null) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    ReplayMode mode = replayMode;
    if (player != null && state == GameState.LOGGED_IN && mode == ReplayMode.SHARE
        && client.getWorldType().contains(WorldType.HARDCORE_MAIN))
      worker.forwardAnnouncement(event);
    worker.onBroadcast(death, event.getTimestamp(), mode == ReplayMode.SHARE ? name : null);
    if (name == null || name.isBlank() || RecentDeaths.playerKey(name).equals(RecentDeaths.playerKey(death.player))) {
      observeLoss(DeathConfirmation.Signal.ANNOUNCEMENT, death.player);
    } else if (mode != ReplayMode.LOCAL && death.killedBy(name)
        && client.getWorldType().contains(WorldType.HARDCORE_MAIN)) {
      observe(null, null, false, null, false, death);
    }
  }

  @Subscribe
  public void onGameStateChanged(GameStateChanged e) {
    GameState gs = e.getGameState();
    if (gs == GameState.LOGGED_IN && engine != null)
      engine.regularWorld(!client.getWorldType().contains(WorldType.HARDCORE_MAIN));
    if (gs == GameState.LOGIN_SCREEN) replayChat.clear();
    if (gs == GameState.HOPPING || gs == GameState.CONNECTION_LOST) replayChat.stopAnnouncements();
    if (engine != null) engine.setClientRevision(gs == GameState.LOGGED_IN ? client.getRevision() : 0);
    if (gs != GameState.LOGGED_IN) {
      crowd.reset();
      arena.reset();
      loot.reset();
    }
    if (gs == GameState.LOGGED_IN || gs == GameState.LOGIN_SCREEN) {
      if (engine != null) refreshAudience(engine);
      refreshArchive();
    }
    if (gs == GameState.LOGIN_SCREEN || gs == GameState.HOPPING || gs == GameState.CONNECTION_LOST) iron.reset();
    if (gs == GameState.LOGIN_SCREEN) {
      hiscores.cancel();
      bankValue.stop();
      loss.reset();
      recordingDeathPlayer = null;
      ReplayEngine worker = engine;
      if (worker != null) worker.clear();
    }
    if (gs == GameState.HOPPING
        || gs == GameState.CONNECTION_LOST
        || gs == GameState.LOGIN_SCREEN
        || gs == GameState.LOADING) {
      clearCapture();
      ReplayEngine worker = engine;
      if (gs == GameState.HOPPING || gs == GameState.CONNECTION_LOST) loss.reset();
      if (worker != null) {
        if (gs == GameState.HOPPING || gs == GameState.CONNECTION_LOST) worker.clearAnnouncements();
        worker.leave(now(), DEVELOPMENT_CAPTURE && gs == GameState.LOADING);
      }
    }
  }
}
