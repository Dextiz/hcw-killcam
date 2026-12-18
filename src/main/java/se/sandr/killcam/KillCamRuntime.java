package se.sandr.killcam;

import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import javax.inject.Inject;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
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
import net.runelite.client.input.MouseManager;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.LinkBrowser;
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
  private static final String MODE_PROMPT_SEEN_KEY = "replayModePromptSeen";
  private static final String SHARING_ACCEPTED_KEY = "replaySharingWithItemsAccepted";
  private static final String SHARING_TITLE = "Death Replay Sharing";
  private static final String ACCEPT_SHARING = "Accept sharing";
  private static final String REPLAY_GUIDE = "https://github.com/Dextiz/hcw-killcam#how-it-works";
  private static final String SHARING_DETAILS =
      "HCW Kill Cam reconstructs near 1:1 replays from gameplay events and game cache assets.<br><br>"
          + "Your own HCW deaths are saved on this device until you remove the star.<br><br>"
          + "<b>Accept sharing</b> automatically shares up to 14 seconds of event data "
          + "<b>ONLY</b> when you lose Hardcore status "
          + "or the game announces your PK on a Hardcore World. "
          + "Our server keeps replays in <b>Recent deaths</b> for up to <b>24 hours</b>.<br>"
          + "Replays may show names, location, estimated bank value and total level. "
          + "Viewers can see your inventory and equipment, including quantities, at the time of your death or PK.<br>"
          + "Viewers keep played clips locally for up to 24 hours after download and can keep favorites longer.<br><br>"
          + "<i>But since you never die, this doesn’t matter… Right?</i>";
  private static final String CONNECTION_DETAILS = DEVELOPMENT_CAPTURE
      ? "This development client keeps replays local."
      : "Our server sees your IP and a random session ID.";
  private static final String POSITION_KEY = "replayLocation";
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
  @Inject private MouseManager mouse;
  private volatile ReplayEngine engine;
  private volatile ReplayWindow window;
  private volatile CustomReplaySound customSound;
  private NavigationButton historyButton;
  private ReplayHistoryPanel history;
  private FavoriteReplays favorites;
  private enum ReplayMode { LOCAL, SHARE, VIEWER_ONLY }
  private volatile ReplayMode replayMode = ReplayMode.LOCAL;
  private boolean writingReplayMode;
  private boolean writingDeathFilters;
  private long modeChange;
  private NPC opponent;
  private ActorData lastPlayer, lastOpponent;
  private OverheadData lastOverheads;
  private int lastOpponentId = -1;
  private final IdentityHashMap<Projectile, Integer> shots = new IdentityHashMap<>();
  private final ReplayCrowdCapture crowd = new ReplayCrowdCapture();
  private final ReplayArenaCapture arena = new ReplayArenaCapture();
  private final DeathConfirmation loss = new DeathConfirmation();
  private String recordingDeathPlayer;
  private long recordingDeathUntil;
  private long lastPulse, nextMotion, nextArena, nextOpponentSearch;

  static long now() {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
  }

  public void start(PluginDirectory pluginDirectory) {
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
    mouse.registerMouseListener(viewer);
    mouse.registerMouseWheelListener(viewer);
    viewer.setReplayArea(config.replayArea());
    viewer.setHelpHidden(config.hideHelp());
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
          var coins = items.getImage(ItemID.COINS, 10_000, false);
          coins.onLoaded(() -> viewer.setCoinIcon(id, coins));
          viewer.configureItems(id, sprites, () -> game.invokeLater(() ->
              window != viewer || viewer.loadItems(id, sprites, items, client.getItemCount())));
          loadReplayHiscores(viewer, id, clip);
        });
      }

      @Override public void frame(byte[] frame) { viewer.frame(frame); }
      @Override public void end() { viewer.end(); }
      @Override public void death() { queueDeathSound(viewer); }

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
    started.setClientRevision(0);
    game.invokeLater(() -> {
      if (engine == started && client.getGameState() == GameState.LOGGED_IN)
        started.setClientRevision(client.getRevision());
    });
    engine.setAutomaticEnabled(config.autoPlayDeaths());
    engine.setAutomaticPaused(config.pauseAutomaticReplays());
    createHistory(engine, favorites, new DownloadedReplays(pluginDirectory, System::currentTimeMillis));
    normalizeDeathFilters(null, false);
    restoreReplayMode();
    if (DEVELOPMENT_CAPTURE)
      org.slf4j.LoggerFactory.getLogger(KillCamRuntime.class).info("HCW Kill Cam development capture ready");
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
      if (DEVELOPMENT_CAPTURE)
        history.addUploadPreview(() -> playFromHistory(worker, revision -> worker.playDemo(ReplayDemo.first(), revision)));
      historyButton = NavigationButton.builder()
          .tooltip("HCW Kill Cam")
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
      if (minimum <= 0 || death.totalLevel > 0) {
        result.complete(minimum <= 0 || death.totalLevel >= minimum);
        return;
      }
      Player local = client.getLocalPlayer();
      String localName = local == null ? null : local.getName();
      ReplayMode mode = replayMode;
      if (mode == ReplayMode.VIEWER_ONLY && (localName == null || localName.isBlank())) {
        result.complete(false);
        return;
      }
      if (localName != null && RecentDeaths.playerKey(localName).equals(RecentDeaths.playerKey(death.player))) {
        result.complete(client.getTotalLevel() >= minimum);
        return;
      }
      hiscores.lookupPlayer(death.player, LIVE_RELAY != null && mode != ReplayMode.LOCAL, localName)
          .thenAccept(stats -> result.complete(stats != null && stats.total >= minimum));
    });
    return result.completeOnTimeout(false, 12, TimeUnit.SECONDS);
  }

  private boolean matchesDeathAudience(String player) {
    if (config.allDeaths() && !config.friendsDeaths() && !config.clanDeaths()) return true;
    if (config.friendsDeaths() && client.isFriended(player, false)) return true;
    ClanSettings clan = config.clanDeaths() ? client.getClanSettings() : null;
    return clan != null && clan.findMember(player) != null;
  }

  private void normalizeDeathFilters(String selected, boolean enabled) {
    if (writingDeathFilters) return;
    writingDeathFilters = true;
    try {
      if (enabled && KillCamConfig.ALL_DEATHS_KEY.equals(selected)) {
        if (config.friendsDeaths()) settings.setConfiguration(CONFIG_GROUP, KillCamConfig.FRIENDS_DEATHS_KEY, false);
        if (config.clanDeaths()) settings.setConfiguration(CONFIG_GROUP, KillCamConfig.CLAN_DEATHS_KEY, false);
      } else {
        boolean all = !config.friendsDeaths() && !config.clanDeaths();
        if (all != config.allDeaths()) settings.setConfiguration(CONFIG_GROUP, KillCamConfig.ALL_DEATHS_KEY, all);
      }
    } finally {
      writingDeathFilters = false;
    }
    if (selected != null) SwingUtilities.invokeLater(() -> events.post(new ExternalPluginsChanged()));
  }

  private synchronized void loadReplayHiscores(ReplayWindow viewer, int id, ReplayClip clip) {
    ReplayMode mode = replayMode;
    if (window != viewer) return;
    String viewerName = null;
    if (mode == ReplayMode.VIEWER_ONLY) {
      Player local = client.getLocalPlayer();
      viewerName = local == null ? null : local.getName();
      if (client.getGameState() != GameState.LOGGED_IN || viewerName == null || viewerName.isBlank()) return;
    }
    hiscores.lookup(clip, LIVE_RELAY != null && mode != ReplayMode.LOCAL, viewerName).thenAccept(stats -> {
      if (stats != null) game.invokeLater(() -> {
        if (window == viewer && replayMode == mode) showReplayStats(viewer, id, stats);
      });
    });
  }

  private void showReplayStats(ReplayWindow viewer, int id, ReplayStats stats) {
    viewer.setProfile(id, stats, ReplayStats.icon(sprites, stats.skill), ReplayStats.icon(sprites, stats.boss));
  }

  private synchronized void restoreReplayMode() {
    if (window == null) return;
    long change = ++modeChange;
    ReplayMode saved = config.viewerOnly() ? ReplayMode.VIEWER_ONLY
        : config.shareDeathReplays() ? ReplayMode.SHARE : ReplayMode.LOCAL;
    boolean renewConsent = LIVE_RELAY != null && saved == ReplayMode.SHARE && !sharingAccepted();
    if (renewConsent) saved = ReplayMode.LOCAL;
    applyReplayMode(saved);
    if ((LIVE_RELAY != null || DEVELOPMENT_CAPTURE) && saved == ReplayMode.LOCAL
        && (renewConsent || !Boolean.parseBoolean(settings.getConfiguration(CONFIG_GROUP, MODE_PROMPT_SEEN_KEY)))) {
      ReplayWindow viewer = window;
      SwingUtilities.invokeLater(() -> askInitialSharingConsent(viewer, change));
    }
  }

  private static String sharingMessage(boolean offerViewerOnly) {
    String viewerOnly = offerViewerOnly
        ? "<b>Viewer only</b> <b>NEVER</b> uploads automatically. "
            + "It also saves your announced PKs on this device until you remove the star. "
            + "Choose <b>Share</b> and confirm to share one replay without your bank value.<br>"
        : "";
    return "<html><body style='width: 280px'>" + SHARING_DETAILS + "<br><br>" + viewerOnly
        + CONNECTION_DETAILS + "</body></html>";
  }

  private static Object[] sharingContent(boolean offerViewerOnly) {
    JButton learn = new JButton("Learn how it works");
    learn.addActionListener(event -> LinkBrowser.browse(REPLAY_GUIDE));
    JPanel links = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    links.setOpaque(false);
    links.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
    links.add(learn);
    return new Object[] {sharingMessage(offerViewerOnly), links};
  }

  private void askInitialSharingConsent(ReplayWindow viewer, long change) {
    if (!currentModeChange(viewer, change)) return;
    Object[] message = sharingContent(true);
    String[] choices = {ACCEPT_SHARING, "Viewer only"};
    int answer = JOptionPane.showOptionDialog(client.getCanvas(), message, SHARING_TITLE,
        JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, choices, null);
    completeModeChange(viewer, change,
        answer == 0 ? ReplayMode.SHARE : answer == 1 ? ReplayMode.VIEWER_ONLY : ReplayMode.LOCAL);
  }

  private void askSharingConsent(ReplayWindow viewer, long change) {
    if (!currentModeChange(viewer, change)) return;
    String[] choices = {ACCEPT_SHARING, "Cancel"};
    Object[] message = sharingContent(false);
    int answer = JOptionPane.showOptionDialog(client.getCanvas(), message, SHARING_TITLE,
        JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, choices, choices[1]);
    if (answer == 0) completeModeChange(viewer, change, ReplayMode.SHARE);
  }

  private synchronized boolean currentModeChange(ReplayWindow viewer, long change) {
    return window == viewer && change == modeChange;
  }

  private synchronized void completeModeChange(ReplayWindow viewer, long change, ReplayMode mode) {
    if (!currentModeChange(viewer, change)) return;
    ++modeChange;
    if (mode == ReplayMode.SHARE) settings.setConfiguration(CONFIG_GROUP, SHARING_ACCEPTED_KEY, true);
    settings.setConfiguration(CONFIG_GROUP, MODE_PROMPT_SEEN_KEY, true);
    applyReplayMode(mode);
  }

  private boolean sharingAccepted() {
    return Boolean.parseBoolean(settings.getConfiguration(CONFIG_GROUP, SHARING_ACCEPTED_KEY));
  }

  private void applyReplayMode(ReplayMode mode) {
    boolean share = mode == ReplayMode.SHARE;
    boolean watch = mode == ReplayMode.VIEWER_ONLY;
    replayMode = mode;
    hiscores.cancel();
    ReplayEngine worker = engine;
    if (worker != null) {
      worker.setRelayMode(http, mode == ReplayMode.LOCAL ? null : LIVE_RELAY, share, favorites);
      game.invokeLater(() -> {
        if (engine == worker && replayMode == mode) {
          clearCapture();
          loss.reset();
          recordingDeathPlayer = null;
          if (watch) bankValue.stop();
          else if (share && LIVE_RELAY != null) bankValue.refreshIfNeeded();
          else bankValue.cancelRefresh();
        }
      });
    }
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
    if (!enabled && changed != replayMode) return;
    long change = ++modeChange;
    if (enabled && changed == ReplayMode.SHARE && !sharingAccepted()) {
      ReplayWindow viewer = window;
      applyReplayMode(replayMode);
      SwingUtilities.invokeLater(() -> askSharingConsent(viewer, change));
      return;
    }
    applyReplayMode(enabled ? changed : ReplayMode.LOCAL);
    settings.setConfiguration(CONFIG_GROUP, MODE_PROMPT_SEEN_KEY, true);
  }

  @Subscribe
  public void onProfileChanged(ProfileChanged e) {
    game.invokeLater(bankValue::stop);
    ReplayWindow viewer = window;
    if (viewer != null) viewer.setHelpHidden(config.hideHelp());
    SwingUtilities.invokeLater(() -> {
      if (history != null) history.updateDemoVisibility();
    });
    ReplayEngine worker = engine;
    if (worker != null) {
      worker.setAutomaticEnabled(config.autoPlayDeaths());
      worker.setAutomaticPaused(config.pauseAutomaticReplays());
    }
    normalizeDeathFilters(null, false);
    restoreReplayMode();
  }

  @FunctionalInterface
  interface PluginDirectory {
    Filepath get() throws java.io.IOException;
  }

  synchronized void stop() {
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
    shots.clear();
    crowd.reset();
    arena.reset();
    opponent = null;
    lastPlayer = null;
    lastOpponent = null;
    lastOverheads = null;
    lastOpponentId = -1;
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
      if (window != target || now() >= deadline) return true;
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
              "HCW Kill Cam", JOptionPane.WARNING_MESSAGE);
        }
      }));
    });
  }

  @Subscribe
  public void onConfigChanged(ConfigChanged e) {
    if (!CONFIG_GROUP.equals(e.getGroup())) return;
    ReplayWindow viewer = window;
    if (viewer == null) return;
    String key = e.getKey();
    if (KillCamConfig.REPLAY_AREA_KEY.equals(key)) {
      viewer.setReplayArea(config.replayArea());
    } else if (KillCamConfig.HIDE_HELP_KEY.equals(key)) {
      viewer.setHelpHidden(config.hideHelp());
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
    } else if (KillCamConfig.AUTO_PLAY_DEATHS_KEY.equals(key)) {
      ReplayEngine worker = engine;
      if (worker != null) worker.setAutomaticEnabled(config.autoPlayDeaths());
    } else if (KillCamConfig.PAUSE_REPLAYS_KEY.equals(key)) {
      ReplayEngine worker = engine;
      if (worker != null) worker.setAutomaticPaused(config.pauseAutomaticReplays());
    } else if (KillCamConfig.ALL_DEATHS_KEY.equals(key) || KillCamConfig.FRIENDS_DEATHS_KEY.equals(key)
        || KillCamConfig.CLAN_DEATHS_KEY.equals(key)) {
      if (!writingDeathFilters) {
        normalizeDeathFilters(key, Boolean.parseBoolean(e.getNewValue()));
        refreshArchive();
      }
    } else if (KillCamConfig.MINIMUM_TOTAL_LEVEL_KEY.equals(key)) {
      refreshArchive();
    }
  }

  @Subscribe
  public void onResizeableChanged(ResizeableChanged event) {
    if (window != null) window.setFixed(!event.isResized());
  }

  @Subscribe
  public void onItemContainerChanged(ItemContainerChanged event) {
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
    for (Widget line : chat.getDynamicChildren()) {
      if (line == null || line.isHidden() || line.getIndex() % 4 != 1
          || !line.getBounds().contains(x, y)) continue;
      var messages = client.getChatLineMap();
      int revision = client.getRevision();
      RecentDeaths.Death death = DeathBroadcast.matching(line.getText(),
          messages.get(ChatMessageType.BROADCAST.getType()), worker, revision);
      if (death == null) death = DeathBroadcast.matching(line.getText(),
          messages.get(ChatMessageType.GAMEMESSAGE.getType()), worker, revision);
      if (death != null) {
        var id = death.id;
        Menu menu = client.getMenu();
        MenuEntry[] entries = menu.getMenuEntries();
        boolean hasAction = Arrays.stream(entries).anyMatch(entry -> entry.getType() != MenuAction.CANCEL);
        boolean manual = !config.autoPlayDeaths();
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
            || (now() <= recordingDeathUntil && recordingDeathPlayer != null
                && recordingDeathPlayer.equals(player.getName())));
  }

  @Subscribe
  public void onCommandExecuted(CommandExecuted event) {
    ReplayEngine worker = engine;
    if (worker == null || client.getGameState() != GameState.LOGGED_IN) return;
    if (DEVELOPMENT_CAPTURE && "killcamtest".equalsIgnoreCase(event.getCommand())) {
      observe(null, null, false, null, true);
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

  private static WorldPoint renderedTile(Actor actor) {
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
    ReplayArena.Snapshot arena = ReplayArena.Snapshot.EMPTY;
    boolean devCapture, test, rich;
    State state;
    OverheadData overheads;
    ReplayStats stats;
    ReplayItems items;
    int pkVictimTotalLevel;
    LocalBankValue.Report bank;
    boolean hcw, death;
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

  private int[] chunks(Player p) {
    WorldView v = p.getWorldView();
    if (v == null || !v.isInstance()) return null;
    WorldPoint pos = p.getWorldLocation();
    int[][] map = v.getInstanceTemplateChunks()[pos.getPlane()];
    int bx = (pos.getX() - v.getBaseX()) >> 3, by = (pos.getY() - v.getBaseY()) >> 3;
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
    if (!eligible()) return;
    long t = now();
    ReplayEngine worker = engine;
    if (worker == null || !worker.captureDue(t, death || test || pk != null || hit != null || shot != null || crowdShot != null)) return;
    Player p = client.getLocalPlayer();
    if (p.getPlayerComposition() == null) return;
    if (p.getInteracting() instanceof NPC) opponent = (NPC) p.getInteracting();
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
    s.chunks = chunks(p);
    s.hcw = client.getWorldType().contains(WorldType.HARDCORE_MAIN);
    s.devCapture = DEVELOPMENT_CAPTURE;
    s.rich = true;
    s.test = test;
    s.death = death && s.hcw;
    if (s.death || pk != null) s.stats = ReplayStats.capture(client);
    if (s.death || s.test || pk != null) s.items = captureItems(client);
    if (pk != null) s.pkVictimTotalLevel = pk.totalLevel;
    if ((s.death || s.test) && replayMode != ReplayMode.VIEWER_ONLY)
      s.bank = bankValue.reportFor(s.name, s.hcw);
    s.look = CacheRequest.Look.from(p.getPlayerComposition());
    State d = new State();
    s.state = d;
    d.actor = ActorData.from(p, true);
    d.hp = Math.max(0, client.getBoostedSkillLevel(Skill.HITPOINTS));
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
    s.crowd = crowd.sample(p, opponent, t);
    if (d.npc != null) d.npc.crowdKey = crowd.key(opponent);
    s.arena = arena.current();
    s.crowdShot = crowdShot;
    if (worker.observe(t, s, pk == null ? null : pk.player)) {
      if (s.death) {
        recordingDeathPlayer = s.name;
        recordingDeathUntil = t + ReplayClip.AFTER;
        loss.marked(t);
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
  public void onGameTick(GameTick e) {
    ReplayEngine worker = engine;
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
    boolean detailed = !worker.lowOnMemory();
    if (detailed && t >= nextMotion && eligible()) {
      Player player = client.getLocalPlayer();
      nextMotion = t + motionInterval(player, opponent);
      int opponentModel = opponent == null ? -1 : observedNpcModel(opponent);
      boolean arenaChanged = false;
      if (t >= nextArena) {
        nextArena = t + 100;
        arenaChanged = arena.sample(client, player, opponent);
        if (ReplayCrowdCapture.zulrah(opponent) || ReplayCrowdCapture.zulrah(player.getInteracting()))
          checkZulrahProjectiles(player);
      }
      if (arenaChanged || crowd.needsSample(t) || ActorData.from(player, true).changedFrom(lastPlayer)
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

  // Ground-targeted attacks may only emit one move, before the opponent is known.
  // Recheck the live projectile while in this encounter, using the same identity and launch time.
  private void checkZulrahProjectiles(Player player) {
    int cycle = client.getGameCycle();
    int checked = 0;
    for (Projectile proj : client.getProjectiles()) {
      if (++checked > 32) break;
      if (proj.getEndCycle() > cycle && ReplayCrowdCapture.zulrahEffect(proj.getId()))
        captureProjectile(proj, player, cycle);
    }
  }

  private void captureProjectile(Projectile proj, Player p, int cycle) {
    if (shots.containsKey(proj)) return;
    ReplayCrowd.Shot crowdShot = crowd.shot(proj, p, cycle);
    ShotData shot = playerShot(proj, p, cycle, crowdShot);
    if (shot == null && crowdShot == null) return;
    // A tile-only source can become identifiable once the NPC roster is sampled.
    if (shot == null && !crowdShot.npcShot && proj.getSourceActor() == null
        && ReplayCrowdCapture.zulrahEffect(proj.getId())) return;
    shots.put(proj, proj.getEndCycle());
    if (shot == null && !crowd.acceptShot(cycle)) return;
    if (shot != null) {
      Actor npc = shot.outgoing ? proj.getTargetActor() : proj.getSourceActor();
      if (npc instanceof NPC) opponent = (NPC) npc;
    }
    observe(null, shot, false, shot == null ? crowdShot : null);
  }

  static ShotData playerShot(Projectile proj, Player p, int cycle, ReplayCrowd.Shot observed) {
    boolean outgoing = proj.getSourceActor() == p;
    Actor n = outgoing ? proj.getTargetActor() : proj.getSourceActor();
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
    if (e.getActor() == null || e.getActor() != client.getLocalPlayer()) return;
    if (DEVELOPMENT_CAPTURE && !client.getWorldType().contains(WorldType.HARDCORE_MAIN))
      observe(null, null, false, null, true);
    else observeLoss(DeathConfirmation.Signal.DEATH);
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
    if (event.getType() == ChatMessageType.GAMEMESSAGE && "Oh dear, you are dead!".equals(line)) {
      // Like ActorDeath, this can mark a death but never establish a loss by itself.
      observeLoss(DeathConfirmation.Signal.DEATH);
      return;
    }
    DeathBroadcast.Death death = DeathBroadcast.parse(line);
    if (death == null) return;
    Player player = client.getLocalPlayer();
    String name = player == null ? null : player.getName();
    ReplayMode mode = replayMode;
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
    if (engine != null) engine.setClientRevision(gs == GameState.LOGGED_IN ? client.getRevision() : 0);
    if (gs != GameState.LOGGED_IN) {
      crowd.reset();
      arena.reset();
    }
    if (gs == GameState.LOGGED_IN || gs == GameState.LOGIN_SCREEN) refreshArchive();
    if (gs == GameState.LOGIN_SCREEN) {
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
        worker.leave(now());
      }
    }
  }
}
