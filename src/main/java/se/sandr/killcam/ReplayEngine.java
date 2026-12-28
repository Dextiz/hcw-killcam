package se.sandr.killcam;

import static se.sandr.killcam.KillCamRuntime.now;
import static se.sandr.killcam.RecentDeaths.RETENTION_MS;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Model;
import net.runelite.api.events.ChatMessage;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.sandr.killcam.FavoriteReplays.Entry;
import se.sandr.killcam.KillCamConfig.Display;
import se.sandr.killcam.KillCamConfig.ReplayStyle;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;

final class ReplayEngine implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayEngine.class);
  private static final int MAX_PENDING = 64;
  private static final long QUEUE_RETENTION_MS = TimeUnit.HOURS.toMillis(3);
  private static final int MAX_PK_RECORDINGS = 8;
  private static final long MIB = 1024L * 1024;
  private static final long ASSET_BUDGET = 32 * MIB;
  private static final long QUEUED_ASSET_BUDGET = 2 * MIB;
  private static final long TERRAIN_BUDGET = 24 * MIB;
  private static final long MEMORY_RETRY_MS = 5000;
  static final String LOW_MEMORY_NOTICE = "RuneLite is low on memory. Try playing this replay again shortly.";
  private enum AssetAdmission { LOAD, RETRY, SKIP }
  private enum TaskKind { GENERAL, BOUNDARY }
  private static final int MAX_FINALIZATIONS = 32;
  private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
    Thread t = new Thread(task, "hcw-kill-cam");
    t.setDaemon(true);
    return t;
  }) {
    @Override protected void terminated() { releaseScene(); }
  };
  private final AtomicInteger tasks = new AtomicInteger(), finalizations = new AtomicInteger();
  private final CaptureQueue capture = new CaptureQueue();
  private final Object finalizationGate = new Object();
  private final ThreadPoolExecutor rankingWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
      new ArrayBlockingQueue<>(16), task -> {
        Thread thread = new Thread(task, "hcw-kill-cam-ranking");
        thread.setDaemon(true);
        return thread;
      });
  private long captureMode = -1, captureSession = -1;
  private final ReplayRecorder recorder = new ReplayRecorder();
  private final List<ReplayRecorder> pkRecorders = new ArrayList<>();
  private volatile RasterBuffers raster;
  private final RecentDeaths recent = new RecentDeaths();
  private final Deque<PendingReplay> pending = new ArrayDeque<>();
  private volatile ReplayAnnouncements<Death> announcements = new ReplayAnnouncements<>();
  private final Listener listener;
  private final boolean reportSize;
  private final LocalPair localPair;
  private final LongSupplier clock;
  private volatile long memoryRetryAt = Long.MIN_VALUE;
  private long lastObservation = Long.MIN_VALUE;
  private volatile ReplayRelay relay;
  private volatile FavoriteReplays favorites;
  private volatile String localPlayerName;
  private volatile long ownerVersion;
  private volatile SavedShare activeShare;
  private volatile boolean automaticEnabled;
  private volatile Display display = Display.CAMERA;
  private volatile boolean automaticPaused;
  private volatile boolean sending;
  private volatile long modeVersion;
  private long workerMode;
  private volatile long sessionVersion, clearedSession;
  private volatile int clientRevision = -1;
  private PendingReplay preparingReplay, manualPending, retryPending;
  private volatile long autoVersion;
  private volatile boolean closed;
  private volatile ReplayScene scene;
  private volatile ReplayPair pair;
  private Death primaryEntry;
  private boolean historyLookup;
  private volatile long lookupVersion;
  private final AtomicReference<ArchiveLookup> archiveLookup = new AtomicReference<>();
  private long spareAssetBytes;
  private ReplayPlayback playback;
  private volatile int sceneId;
  private long preparing, sceneExpiresAt, nextExpirySweep;
  private boolean dirty;
  private boolean automaticScene;
  private ReplayDemo nextDemo = ReplayDemo.first();

  @RequiredArgsConstructor
  private static final class PendingReplay {
    final ReplayClip directClip;
    final Death entry;
    final long expiresAt;
    final boolean manual;
    int attempts;
  }

  final ReplayInbox inbox = new ReplayInbox();
  private volatile int sources = ReplayDetails.HCW;
  private volatile boolean regularWorld, notices;
  private boolean worldKnown;

  synchronized void regularWorld(boolean regular) {
    if (worldKnown && regularWorld == regular) return;
    worldKnown = true;
    regularWorld = regular;
    announcements = new ReplayAnnouncements<>();
    updateNoticeRole();
  }

  private void updateNoticeRole() {
    if (relay == null) return;
    relay.notices(regularWorld && notices);
    relay.contributing(worldKnown && !regularWorld && clientRevision > 0 && sending);
  }

  synchronized void forwardAnnouncement(ChatMessage event) {
    if (closed || !sending || !worldKnown || regularWorld || clientRevision <= 0 || relay == null) return;
    relay.forwardAnnouncement(event);
  }

  synchronized void notices(boolean enabled) {
    if (notices == enabled) return;
    notices = enabled;
    if (regularWorld) announcements = new ReplayAnnouncements<>();
    if (relay != null) relay.notices(regularWorld && enabled);
  }

  void filters(int kinds,int minimum) {
    sources = kinds;
    inbox.configure(kinds,minimum);
    ReplayRelay r = relay;
    if (r != null) r.sources(kinds);
    prunePending();
  }

  boolean audience(java.util.Set<String> players) {
    if (!inbox.audience(players)) return false;
    prunePending();
    return true;
  }

  void display(Display mode) {
    display = mode;
    inbox.icons(mode == Display.CAMERA);
    setAutomaticEnabled(mode == Display.POPUP);
  }

  private void prunePending() {
    var pendingCamera = archiveLookup.get();
    if (pendingCamera != null && !pendingCamera.eligible()) pendingCamera.finish();
    submit(() -> {
      pending.removeIf(p -> p.entry != null && !allowed(p.entry));
      if (retryPending != null && retryPending.entry != null && !allowed(retryPending.entry)) retryPending = null;
      if (automaticScene && preparingReplay != null && preparingReplay.entry != null && !allowed(preparingReplay.entry)) end();
      if (pair != null && !eligiblePair(now())) removeAlternate();
      if (playback != null && primaryEntry != null && pair == null) {
        var loading = archiveLookup.get();
        if (loading != null && loading.getAsBoolean()) return;
        lookupVersion++;
        historyLookup = !automaticScene;
        findPerspective();
      }
    }, TaskKind.BOUNDARY);
  }

  private boolean allowed(Death entry) { return inbox.allowed(entry.kind,entry.filterTotal,entry.player); }

  @RequiredArgsConstructor
  final class ArchiveLookup implements BooleanSupplier {
    final Death primary;
    final ReplayArchiveClient.Entry other;
    private final BooleanSupplier current;

    private boolean eligible() {
      return allowed(primary) && (other == null || inbox.allowed(other.kind, other.total, other.player));
    }

    @Override public boolean getAsBoolean() {
      return archiveLookup.get() == this && eligible() && current.getAsBoolean();
    }

    void finish() { archiveLookup.compareAndSet(this, null); }
  }

  ArchiveLookup pendingArchive() { return archiveLookup.get(); }

  ArchiveLookup beginArchiveLookup(Death primary, ReplayArchiveClient.Entry other, BooleanSupplier current) {
    var lookup = new ArchiveLookup(primary, other, current);
    if (lookup.eligible() && current.getAsBoolean()) archiveLookup.set(lookup);
    return lookup;
  }

  boolean wantsCamera() { return listener.replayStyle() != ReplayStyle.REPLAY_3D_ONLY; }

  private void cacheIncoming(Death entry) {
    if (!entry.fromRelay || entry.cacheQueued || !allowed(entry)) return;
    entry.cacheQueued = true;
    listener.received(entry);
  }

  private void remember(Death entry) {
    if (recent.remember(entry)) listener.historyChanged();
  }

  private boolean notifyReady(Death entry) {
    cacheIncoming(entry);
    matchActive(entry);
    if (!inbox.offer(entry)) return false;
    Display mode = display;
    if (!automaticEnabled && (mode == Display.CAMERA || mode == Display.SOUND))
      listener.death();
    link(entry);
    return true;
  }

  private void link(Death entry) {
    if (entry.chatLinked) return;
    entry.chatLinked = true;
    listener.newDeath(entry);
  }

  interface LocalPair {
    void send(ReplayClip clip, Death entry);
    Death poll(String player, int revision, long expiresAt);
  }

  interface Listener {
    default void historyChanged() {}
    default void received(Death entry) {}
    default void newDeath(Death entry) {}
    default ReplayStyle replayStyle() { return ReplayStyle.BOTH; }
    default void announcement(HcwNotice notice) {}
    void loadAssets(Assets assets, CacheRequest request, ReplayClip clip);
    void open(int id, ReplayClip replay, boolean cached);
    default void perspective(int id, ReplayClip clip) {}
    default void findPerspective(Death primary, BooleanSupplier current, Consumer<Death> result) {}
    void frame(ReplayRaster source);
    default int replayWidth() { return -1; }
    void end();
    void death();
    void notice(String message);
    default void deliveryChanged(Death entry) {}
    default void ownDeathSaved(Entry entry) {}
    default CompletableFuture<ReplayStats> atDeath(String name) {
      return CompletableFuture.completedFuture(null);
    }

    default CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death) {
      return CompletableFuture.completedFuture(true);
    }
  }

  ReplayEngine(Listener listener) {
    this(listener, false);
  }

  ReplayEngine(Listener listener, boolean reportSize) {
    this(listener, reportSize, KillCamRuntime::now);
  }

  ReplayEngine(Listener listener, boolean reportSize, LongSupplier clock) {
    this(listener, reportSize, clock, null);
  }

  ReplayEngine(Listener listener, boolean reportSize, LongSupplier clock, LocalPair localPair) {
    this.listener = listener;
    this.reportSize = reportSize;
    this.localPair = reportSize ? localPair : null;
    this.clock = clock;
    worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    worker.execute(this::pump);
  }

  synchronized void setRelayMode(OkHttpClient http, HttpUrl endpoint, boolean send, FavoriteReplays store) {
    if (closed) return;
    synchronized (finalizationGate) {
      long version = ++modeVersion;
      ReplayRelay previous = relay;
      relay = null;
      if (previous != null) previous.close();
      activeShare = null;
      localPlayerName = null;
      favorites = store;
      sending = send;
      resetCaptureEpoch();
      try {
        worker.execute(() -> {
          workerMode = version;
          pending.clear();
          manualPending = retryPending = null;
          if (scene != null && automaticScene) end();
          else if (primaryEntry != null) removeAlternate();
          primaryEntry = null;
          for (Death entry : recent.visibleDeaths(now())) {
            entry.upload = null;
            entry.shared = null;
            if (entry.delivery == Delivery.SENDING) setDelivery(entry, Delivery.PRIVATE);
          }
          announcements.clear();
          inbox.clear();
        });
      } catch (RejectedExecutionException stopped) {
        return;
      }
    }
    if (endpoint != null) {
      relay = new ReplayRelay(http, endpoint);
      relay.sources(sources);
      updateNoticeRole();
    }
  }

  void setAutomaticPaused(boolean paused) { automaticPaused = paused; }

  synchronized void setAutomaticEnabled(boolean enabled) {
    if (closed || automaticEnabled == enabled) return;
    autoVersion++;
    automaticEnabled = enabled;
    if (!enabled) {
      worker.execute(() -> {
        pending.clear();
        retryPending = null;
        if (scene != null && automaticScene && playback == null) end();
      });
    }
  }

  private boolean viewerOnly() { return !sending && relay != null && !closed; }

  String uploadMode() {
    if (viewerOnly()) return "Viewer only";
    return automaticSharing() ? "Sharing on" : "Local only";
  }

  ReplayArchiveClient archive() {
    ReplayRelay transport = relay;
    return transport == null || closed ? null : transport.archive;
  }

  long session() { return sessionVersion; }
  long captureGeneration() { return modeVersion; }

  synchronized void setClientRevision(int revision) {
    clientRevision = revision;
    if (revision == 0) localPlayerName(null);
    updateNoticeRole();
  }

  synchronized void localPlayerName(String name) {
    String key = favorites == null || name == null ? null : RecentDeaths.playerKey(name);
    if (java.util.Objects.equals(key, localPlayerName)) return;
    SavedShare share = activeShare;
    if (share != null && (share.receipt == null || relay.cancelQueued(share.receipt))) activeShare = null;
    ownerVersion++;
    localPlayerName = key;
    listener.historyChanged();
  }

  boolean automaticSharing() { return sending && relay != null && !closed; }

  boolean hasRecentDeaths() { return !closed && clearedSession == sessionVersion && recent.available(); }

  List<Death> visibleDeaths() {
    if (clearedSession != sessionVersion) return List.of();
    var entries = recent.visibleDeaths(now());
    entries.removeIf(entry -> entry.fromRelay && !allowed(entry));
    return entries;
  }

  Death findDeath(String player, long announcedAt, int revision) {
    Death entry = clearedSession == sessionVersion ? recent.find(player, announcedAt, revision, now()) : null;
    return entry != null && (!entry.fromRelay || allowed(entry)) ? entry : null;
  }

  void playRecentDeath(UUID id) {
    submit(() -> {
      var entry = recent.get(id, now());
      if (entry == null) inbox.dismiss(id);
      else if (!entry.fromRelay || allowed(entry)) playAgain(entry);
    });
  }

  void playHistoryDeath(Death death, int revision) {
    submit(() -> {
      if (death.visible && death.expiresAt > now() && (!death.fromRelay || allowed(death))) playAgain(death, revision);
    });
  }

  void playFavorite(FavoriteReplays favorites, Entry entry, int revision) {
    submit(() -> {
      if (!canPlay()) return;
      try {
        if (entry.fromRelay) {
          playAgain(favorites.openShared(entry), revision);
          return;
        }
        ReplayClip clip = favorites.open(entry);
        clip.playedId = entry.id;
        clip.revision = revision;
        prioritize(clip, now() + RETENTION_MS, recent.get(entry.id, now()));
      } catch (IOException e) {
        LOG.debug("Could not open the saved HCW replay", e);
        listener.notice("HC Kill Cam could not open this saved replay.");
      }
    });
  }

  void playLatestDeath(String player, int revision) {
    submit(() -> {
      Death death = recent.latest(player, revision, now(), e -> !e.fromRelay || allowed(e));
      if (death == null) openDemo(ReplayDemo.first(), revision);
      else playAgain(death);
    });
  }

  void playDemo(ReplayDemo requested, int revision) {
    submit(() -> {
      ReplayDemo selected = requested == null ? nextDemo : requested;
      if (openDemo(selected, revision)) nextDemo = selected.next();
    });
  }

  void playBattle(int revision) {
    if (reportSize) submit(() -> openDemo(null, revision));
  }

  private boolean openDemo(ReplayDemo demo, int revision) {
    if (!canPlay()) return false;
    try {
      ReplayClip clip = demo == null ? ReplayDemo.load("battle", revision) : demo.load(revision);
      prioritize(clip, now() + RETENTION_MS, null);
      return true;
    } catch (IOException e) {
      LOG.debug("Could not read the bundled {} replay", demo == null ? "battle" : demo, e);
      listener.notice(demo == null ? "HC Kill Cam could not load the local battle test."
          : "HC Kill Cam could not load the demo.");
      return false;
    }
  }

  private void playAgain(Death death) {
    if (death != null) playAgain(death, death.revision);
  }

  private void playAgain(Death death, int revision) {
    if (!canPlay()) return;
    try {
      recent.applyNotice(death, now());
      ReplayClip clip = playbackClip(death);
      clip.playedFingerprint = java.util.Arrays.hashCode(death.data);
      clip.revision = revision;
      prioritize(clip, Math.min(death.expiresAt, now() + RETENTION_MS), death);
    } catch (IOException e) {
      LOG.debug("Could not replay the selected HCW replay", e);
    }
  }

  private ReplayClip playbackClip(Death death) throws IOException {
    ReplayClip clip = ReplayCodec.decode(death.data);
    clip.playedId = death.id;
    PovTrack.attach(clip,death);
    clip.broadcastOpponent = death.broadcastOpponent;
    clip.fromRelay = death.fromRelay;
    if (death.fromRelay) SavedInstances.restoreShared(clip, death.data, death.playbackScene());
    else SavedInstances.restore(clip, death.data, death.localPlanes);
    clip.stats = death.stats;
    return clip;
  }

  private boolean canPlay() {
    if (lowOnMemory()) {
      listener.notice(LOW_MEMORY_NOTICE);
      return false;
    }
    return true;
  }

  private void prioritize(ReplayClip clip, long expiresAt, Death entry) {
    if (!canPlay()) return;
    if (scene != null) end();
    manualPending = new PendingReplay(clip, entry, expiresAt, true);
  }

  private ReplayScene activeScene() { return pair != null && pair.selected ? pair.scene : scene; }

  private boolean isAlternate(ReplayScene target) {
    ReplayPair current = pair;
    return current != null && current.scene == target;
  }

  private void matchActive(Death arrival) {
    if (primaryEntry == null || playback == null || !primaryEntry.player.equals(arrival.player)) return;
    if (pair != null) {
      Death view = ReplayPair.shared(arrival);
      if (!eligiblePair(now()) || view != null && !view.id.equals(pair.other.id)
          && ReplayPair.matches(ReplayPair.shared(primaryEntry), view)) removeAlternate();
    } else findPerspective();
  }

  private boolean eligiblePair(long now) {
    if (pair.other == null)
      return scene.clip.demo == ReplayDemo.ENTRANA && pair.scene.clip.demo == ReplayDemo.ENTRANA;
    Death base = ReplayPair.shared(primaryEntry);
    return base != null && base.expiresAt > now && pair.other.expiresAt > now
        && allowed(base) && allowed(pair.other) && ReplayPair.matches(base, pair.other);
  }

  private void findPerspective() {
    if (pair != null || spareAssetBytes <= 0 || lowOnMemory()
        || listener.replayStyle() == ReplayStyle.REPLAY_3D_ONLY) return;
    if (scene.clip.demo == ReplayDemo.ENTRANA) {
      prepareAlternate(null);
      return;
    }
    Death base = ReplayPair.shared(primaryEntry);
    recent.applyNotice(base, now());
    if (base == null || !allowed(base) || ReplayPair.killer(base) == null || base.expiresAt <= now()) return;
    Death other = null;
    for (Death entry : visibleDeaths()) {
      Death view = ReplayPair.shared(entry);
      if (!ReplayPair.matches(base, view) || !allowed(view)) continue;
      if (other == null) lookupVersion++;
      if (other != null && !other.id.equals(view.id)) return;
      other = view;
    }
    if (other != null) {
      loadAlternate(base, other);
    } else if (historyLookup) {
      historyLookup = false;
      long lookup = ++lookupVersion;
      int requested = sceneId;
      long version = modeVersion;
      long session = sessionVersion;
      BooleanSupplier current = () -> currentCapture(version, session) && sceneId == requested
          && scene != null && pair == null && lookupVersion == lookup
          && !lowOnMemory() && base.expiresAt > now() && allowed(base)
          && listener.replayStyle() != ReplayStyle.REPLAY_3D_ONLY;
      listener.findPerspective(base, current, candidate -> submit(() -> {
        if (current.getAsBoolean() && base == ReplayPair.shared(primaryEntry)) {
          lookupVersion++;
          loadAlternate(base, candidate);
        }
      }));
    }
  }

  private void loadAlternate(Death base, Death other) {
    long time = now();
    recent.applyNotice(base, time);
    recent.applyNotice(other, time);
    if (pair != null || lowOnMemory() || !ReplayPair.matches(base, other)
        || !allowed(base) || !allowed(other) || base.expiresAt <= time || other.expiresAt <= time
        || listener.replayStyle() == ReplayStyle.REPLAY_3D_ONLY) return;
    prepareAlternate(other);
  }

  private void prepareAlternate(Death other) {
    try {
      ReplayClip clip;
      if (other == null) clip = ReplayDemo.deathCam(scene.clip);
      else {
        clip = playbackClip(other);
        if (!clip.hasRealView() || !ReplayCodec.validRelayPayload(clip) || !ReplayPair.sameScene(scene.clip, clip)) return;
        clip.playedFingerprint = java.util.Arrays.hashCode(other.data);
      }
      clip.revision = scene.clip.revision;
      clip.stats = ReplayStats.forClip(clip);
      pair = new ReplayPair(other, clip, scene);
      ReplayScene next = pair.scene;
      listener.loadAssets(new Assets(next, spareAssetBytes), next.assets(), clip);
    } catch (OutOfMemoryError exhausted) {
      abandonCamera();
    } catch (IOException | RuntimeException invalid) {
      removeAlternate();
      LOG.debug("Second replay camera unavailable", invalid);
    }
  }

  private void finishAlternate(ReplayScene target) {
    if (pair.ready) return;
    if (lowOnMemory() || !target.hasPlayerModel() || !eligiblePair(now())) {
      removeAlternate();
      return;
    }
    target.prepareFlights();
    raster.capacity = Math.max(raster.capacity, ReplayRaster.capacity(target.clip.pov, raster.resolution != null));
    pair.ready = true;
    if (pair.partner(false) != null) dirty = true;
    listener.perspective(sceneId, target.clip);
  }

  private void selectPerspective(int view) {
    if (pair == null || !pair.ready || listener.replayStyle() == ReplayStyle.REPLAY_3D_ONLY) return;
    if (!eligiblePair(now())) {
      removeAlternate();
      return;
    }
    boolean split = view == ReplayPlayback.SPLIT_SCREEN;
    boolean next = split ? pair.selected : (view == ReplayPlayback.PK_CAM) != (scene.clip.pkVictim != null);
    if (split == pair.split && next == pair.selected && playback.camera == null) return;
    pair.split = split;
    pair.selected = next;
    int from = split ? Math.max(scene.clip.availableFrom, pair.scene.clip.availableFrom)
        : activeScene().clip.availableFrom;
    int until = split ? Math.min(scene.clip.availableUntil(), pair.scene.clip.availableUntil())
        : activeScene().clip.availableUntil();
    playback.switchRecording(from, until, now());
    dirty = true;
  }

  private void leaveSplitFor3D() {
    if (pair != null && pair.split && playback.camera != null) {
      pair.split = false;
      var clip = activeScene().clip;
      playback.range(clip.availableFrom, clip.availableUntil(), now());
    }
  }

  private void removeAlternate() {
    ReplayPair previous = pair;
    if (previous == null) return;
    pair = null;
    if (previous.selected || previous.split) playback.switchRecording(scene.clip, now());
    if (previous.ready) {
      dirty = true;
      listener.perspective(sceneId, null);
    }
  }

  private void abandonCamera() {
    spareAssetBytes = 0;
    removeAlternate();
  }

  boolean observe(long now, KillCamRuntime.Sample sample) {
    return observe(now, sample, null);
  }

  boolean lowOnMemory() { return clock.getAsLong() < memoryRetryAt; }

  void allocationFailed() { memoryRetryAt = clock.getAsLong() + MEMORY_RETRY_MS; }

  boolean captureDue(long now, boolean event) {
    if (event) return true;
    if (capture.roomForMotion() && (!lowOnMemory() || lastObservation == Long.MIN_VALUE
        || now < lastObservation || now - lastObservation >= 500)) return true;
    capture.skipMotion();
    return false;
  }

  CaptureQueue.Metrics captureMetrics() { return capture.metrics(); }
  String takeCaptureWarning() { return capture.takeWarning(); }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim) {
    return observe(now, sample, pkVictim, null);
  }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim, Consumer<Boolean> acknowledgement) {
    return observe(now, sample, pkVictim, acknowledgement, modeVersion, sessionVersion);
  }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim, Consumer<Boolean> acknowledgement,
      long version, long session) {
    if (!currentCapture(version, session)) return false;
    boolean marker = sample.death || sample.test || pkVictim != null || sample.fallenOpponent != null;
    boolean combat = sample.crowdShot != null || sample.state.hit != null || sample.state.shot != null;
    if (!captureDue(now, marker || combat)) return false;
    var kind = marker ? CaptureQueue.Kind.DEATH : combat ? CaptureQueue.Kind.COMBAT : CaptureQueue.Kind.MOTION;
    Consumer<Boolean> result = once(acknowledgement);
    boolean accepted = submitCapture(version, session, kind, () -> {
      if (sample.death && recorder.recordingEvent()) finish(now, version, session);
      KillCamRuntime.Sample frame = sample.at(now);
      for (ReplayRecorder pk : pkRecorders) pk.sample(frame);
      if (pkVictim != null && (sending || (viewerOnly() && favorites != null))
          && pkRecorders.size() < MAX_PK_RECORDINGS
          && pkRecorders.stream().noneMatch(pk -> pk.recordingPkOf(pkVictim))) {
        ReplayRecorder pk = recorder.forkForPk(frame, pkVictim);
        if (pk != null) {
          pkRecorders.add(pk);
          if (automaticSharing()) pk.requestRanking(name -> deathRanking(version, session, name));
        }
      }
      ReplayRecorder.Recorded recorded = recorder.append(frame);
      boolean marked = recorded.marked;
      if (combat) {
        capture.combat(recorded.stored);
        if (recorded == ReplayRecorder.Recorded.CAPACITY) capture.criticalLoss(CaptureQueue.Kind.COMBAT);
      }
      if (sample.death || sample.test) capture.marker(marked);
      if (sample.death && !marked) capture.criticalLoss(CaptureQueue.Kind.DEATH);
      if (result != null) result.accept(marked);
      if (marked && reportSize && sample.death && sample.ordinaryDev()) localDeathStarted();
      if (sample.test && reportSize) {
        listener.notice(marked ? "HC Kill Cam test marked. Keep fighting for 4 seconds."
            : "HC Kill Cam test unavailable. Let the current recording finish.");
      }
      finish(now, version, session);
    }, result);
    if (accepted) lastObservation = now;
    return accepted;
  }

  void pulse(long now) {
    long version = modeVersion, session = sessionVersion;
    submitCapture(version, session, CaptureQueue.Kind.MOTION, () -> finish(now, version, session));
  }

  boolean confirm(long now, long death) { return confirm(now, death, null); }

  boolean confirm(long now, long death, Consumer<Boolean> acknowledgement) {
    long version = modeVersion, session = sessionVersion;
    Consumer<Boolean> result = once(acknowledgement);
    return submitCapture(version, session, CaptureQueue.Kind.DEATH, () -> {
      boolean confirmed = recorder.confirm(now, death);
      capture.confirmation(confirmed);
      if (!confirmed) capture.criticalLoss(CaptureQueue.Kind.DEATH);
      if (result != null) result.accept(confirmed);
      if (confirmed && automaticSharing()) recorder.requestRanking(name -> deathRanking(version, session, name));
      finish(now, version, session);
    }, result);
  }

  private static Consumer<Boolean> once(Consumer<Boolean> ack) {
    if (ack == null) return null;
    var done = new java.util.concurrent.atomic.AtomicBoolean();
    return ok -> { if (done.compareAndSet(false, true)) ack.accept(ok); };
  }

  private void localDeathStarted() {
    LOG.info("Local dev death marked");
    listener.notice("HC Kill Cam is recording your death locally. Saving in 4 seconds.");
  }

  void localDeath(long now, int world, String name) {
    if (!reportSize) return;
    long version = modeVersion, session = sessionVersion;
    submitCapture(version, session, CaptureQueue.Kind.DEATH, () -> {
      boolean marked = recorder.localDeath(now, world, name);
      capture.marker(marked);
      if (marked) localDeathStarted();
    });
  }

  void leave(long now) { leave(now, false); }

  void leave(long now, boolean loading) {
    long version = modeVersion, session = sessionVersion;
    submitCapture(version, session, CaptureQueue.Kind.BOUNDARY, () -> {
      if (loading) recorder.loading(now);
      else recorder.leave(now);
      for (ReplayRecorder pk : pkRecorders) pk.leave(now);
      finish(now, version, session);
    });
  }

  synchronized void clear() {
    if (closed) return;
    synchronized (finalizationGate) {
      long version = ++sessionVersion;
      worldKnown = false;
      updateNoticeRole();
      activeShare = null;
      localPlayerName = null;
      listener.historyChanged();
      if (relay != null) {
        relay.resetSubscription();
        relay.cancelUploads();
      }
      lastObservation = Long.MIN_VALUE;
      resetCaptureEpoch();
      worker.execute(() -> {
        recent.clear();
        inbox.clear();
        pending.clear();
        manualPending = retryPending = null;
        announcements.clear();
        end();
        clearedSession = version;
        listener.historyChanged();
      });
    }
  }

  synchronized void clearAnnouncements() {
    if (closed) return;
    worldKnown = false;
    updateNoticeRole();
    if (relay != null) relay.resetSubscription();
    announcements = new ReplayAnnouncements<>();
  }

  void onBroadcast(ChatMessage event) {
    onBroadcast(event, null);
  }

  void onBroadcast(ChatMessage event, String localPlayer) {
    String line = DeathBroadcast.announcement(event);
    if (line != null) onBroadcast(DeathBroadcast.parse(line), event.getTimestamp(), localPlayer);
  }

  void onBroadcast(DeathBroadcast.Death death, int timestamp, String localPlayer) {
    ReplayRelay transport = relay;
    if (death == null || transport == null) return;
    long now = now();
    boolean ownDeath = localPlayer != null
        && RecentDeaths.playerKey(localPlayer).equals(RecentDeaths.playerKey(death.player));
    long version = modeVersion, session = sessionVersion;
    transport.announce(death, timestamp);
    if (ownDeath && death.killer != null) {
      submitCapture(version, session, CaptureQueue.Kind.DEATH, () -> {
        recorder.nameKiller(now, death.player, death.killer);
        submit(() -> {
          if (currentCapture(version, session)) confirmOwnOpponent(death, now);
        }, TaskKind.BOUNDARY);
      });
    }
  }

  private void confirmOwnOpponent(DeathBroadcast.Death death, long time) {
    Death match = null;
    for (Death entry : recent.visibleDeaths(now())) {
      if (entry.fromRelay || entry.pk || entry.kind != ReplayDetails.HCW
          || entry.recordedAt < time - DeathConfirmation.ANNOUNCEMENT_MS || entry.recordedAt > time
          || !entry.player.equals(RecentDeaths.playerKey(death.player))
          || entry.shared == null && entry.upload == null && entry.delivery != Delivery.FAILED) continue;
      if (match != null) return;
      match = entry;
    }
    if (match == null || match.opponentChecked && match.broadcastOpponent == null) return;
    String killer = match.broadcastOpponent == null || death.killedBy(match.broadcastOpponent) ? death.killer : null;
    match.confirmOpponent(killer);
    if (match.shared != null) match.shared.confirmOpponent(killer);
    matchActive(match);
  }

  void control(int id, char op, int a, int b) {
    var buffers = raster;
    AtomicInteger queued = buffers != null && id == sceneId && (op == 't' || op == 'd' || op == 'p')
        ? buffers.commands : null;
    if (queued != null) queued.incrementAndGet();
    boolean accepted = submit(() -> {
      if (queued != null) queued.decrementAndGet();
      if (scene == null || id != sceneId || playback == null) return;
      if (op == 'x') {
        end();
      } else if (op == 'v' && (a == ReplayPlayback.PK_CAM || a == ReplayPlayback.DEATH_CAM
          || a == ReplayPlayback.SPLIT_SCREEN)) {
        selectPerspective(a);
      } else if (playback.control(op, a, b, activeScene(), now())) {
        leaveSplitFor3D();
        dirty = true;
      }
      if (op == 'v' && dirty && !playback.playing && nextPump != null && nextPump.cancel(false))
        worker.execute(this::pump);
    }, op == 'x' ? TaskKind.BOUNDARY : TaskKind.GENERAL);
    if (!accepted && queued != null) queued.decrementAndGet();
  }

  private boolean submit(Runnable task) {
    return submit(task, TaskKind.GENERAL);
  }

  private boolean submit(Runnable task, TaskKind kind) {
    long session = sessionVersion;
    if (closed) return false;
    boolean counted = kind != TaskKind.BOUNDARY;
    if (counted && tasks.incrementAndGet() > 256) {
      tasks.decrementAndGet();
      return false;
    }
    try {
      worker.execute(() -> {
        try {
          if (!closed && session == sessionVersion && session == clearedSession) task.run();
        } catch (OutOfMemoryError exhausted) {
          releaseAfterExhaustion();
        } catch (RuntimeException e) {
          LOG.warn("Could not process HCW replay event", e);
        } finally {
          if (counted) tasks.decrementAndGet();
        }
      });
      return true;
    } catch (RejectedExecutionException closedWorker) {
      if (counted) tasks.decrementAndGet();
      return false;
    }
  }

  private CompletableFuture<ReplayStats> deathRanking(long version, long session, String name) {
    var result = new CompletableFuture<ReplayStats>();
    try {
      rankingWorker.execute(() -> {
        synchronized (finalizationGate) {
          if (!currentCapture(version, session) || !automaticSharing()) {
            result.complete(null);
            return;
          }
          try {
            listener.atDeath(name).whenComplete((stats, error) -> result.complete(error == null ? stats : null));
          } catch (RuntimeException unavailable) {
            result.complete(null);
          }
        }
      });
    } catch (RejectedExecutionException stopped) {
      result.complete(null);
    }
    return result;
  }

  private boolean currentCapture(long version, long session) {
    return !closed && version == modeVersion && session == sessionVersion;
  }

  private void captureEpoch(long version, long session) {
    if (captureMode == version && captureSession == session) return;
    recorder.reset();
    pkRecorders.clear();
    captureMode = version;
    captureSession = session;
  }

  private void resetCaptureEpoch() {
    submitCapture(modeVersion, sessionVersion, CaptureQueue.Kind.BOUNDARY, () -> {});
  }

  private boolean submitCapture(long version, long session, CaptureQueue.Kind kind, Runnable task) {
    return submitCapture(version, session, kind, task, null);
  }

  private boolean submitCapture(long version, long session, CaptureQueue.Kind kind, Runnable task,
      Consumer<Boolean> acknowledgement) {
    if (closed) return false;
    return capture.submit(kind, () -> {
      if (!currentCapture(version, session)) {
        capture.stale();
        return;
      }
      captureEpoch(version, session);
      try {
        task.run();
      } catch (OutOfMemoryError exhausted) {
        capture.failure();
        capture.criticalLoss(kind);
        if (acknowledgement != null) acknowledgement.accept(false);
        recorder.reset();
        pkRecorders.clear();
        allocationFailed();
        submit(this::releaseAfterExhaustion, TaskKind.BOUNDARY);
      } catch (RuntimeException error) {
        capture.failure();
        capture.criticalLoss(kind);
        if (acknowledgement != null) acknowledgement.accept(false);
        LOG.warn("Could not process HCW capture event", error);
      }
    });
  }

  private void finish(long now, long version, long session) {
    if (!currentCapture(version, session)) return;
    ReplayClip clip = recorder.finish(now);
    if (clip != null) finalizeClip(clip, now, version, session);
    var pendingPk = pkRecorders.iterator();
    while (pendingPk.hasNext()) {
      ReplayRecorder recorder = pendingPk.next();
      ReplayClip pk = recorder.finish(now);
      if (pk != null) finalizeClip(pk, now, version, session);
      if (!recorder.recordingEvent()) pendingPk.remove();
    }
  }

  private void finalizeClip(ReplayClip clip, long now, long version, long session) {
    if (clip.incompletePov) capture.povGap();
    boolean admitted;
    synchronized (finalizationGate) {
      admitted = enqueueFinalization(clip, now, version, session);
    }
    if (!admitted) LOG.warn("Completed replay exceeded finalization queue capacity.");
  }

  private boolean enqueueFinalization(ReplayClip clip, long now, long version, long session) {
    if (!currentCapture(version, session)) return true;
    if (finalizations.incrementAndGet() > MAX_FINALIZATIONS) {
      finalizations.decrementAndGet();
      capture.finalizationRejected();
      return false;
    }
    try {
      worker.execute(() -> {
        try {
          if (currentCapture(version, session) && clearedSession == session) finishClip(clip, now, version, session);
          else capture.stale();
        } catch (OutOfMemoryError exhausted) {
          capture.criticalLoss(CaptureQueue.Kind.DEATH);
          releaseAfterExhaustion();
        } catch (RuntimeException error) {
          capture.criticalLoss(CaptureQueue.Kind.DEATH);
          LOG.warn("Could not finalize HCW replay", error);
        } finally {
          finalizations.decrementAndGet();
        }
      });
    } catch (RejectedExecutionException stopped) {
      finalizations.decrementAndGet();
      capture.finalizationRejected();
    }
    return true;
  }

  private void finishClip(ReplayClip clip, long now, long version, long session) {
    long expiresAt = now + RETENTION_MS;
    Death entry = null;
    FavoriteReplays store;
    boolean local = reportSize && clip.devDeath && clip.test && clip.normalWorld;
    boolean save;
    synchronized (finalizationGate) {
      if (!currentCapture(version, session)) return;
      store = favorites;
      save = store != null && (local || clip.isOwnDeath() || (viewerOnly() && clip.isOwnRecording()));
    }

    String notice = null;
    try {
      byte[] data = ReplayCodec.encodePrivate(clip);
      entry = new Death(UUID.randomUUID(), clip, data, System.currentTimeMillis(), expiresAt, true, save);
      if (clip.pov != null && (reportSize || clip.isOwnRecording())) {
        try {
          byte[] extra = clip.pov.encode(data);
          PovTrack check = PovTrack.playable(extra,data);
          entry.localPov = extra;
          if (reportSize) notice = check.summary(data.length);
        } catch (IOException | RuntimeException error) {
          LOG.debug("Skipping unavailable Real View data", error);
          clip.pov = null;
        }
      }
      LOG.debug("HCW replay captured in {} event bytes", data.length);
      if (clip.localMotion && !clip.arena.frames.isEmpty()) {
        long floor = clip.arena.frames.stream().filter(frame -> !frame.snapshot.floor.isEmpty()).count();
        long tornadoes = clip.arena.frames.stream().filter(frame -> !frame.snapshot.tornadoes.isEmpty()).count();
        long impacts = clip.arena.frames.stream().filter(frame -> !frame.snapshot.impacts.isEmpty()).count();
        long objects = clip.arena.frames.stream().filter(frame -> !frame.snapshot.props.isEmpty()).count();
        LOG.info("Local arena replay: floor={}, tornado={}, impact={}, object={} snapshots",
            floor, tornadoes, impacts, objects);
      }
      if (reportSize && clip.pov == null)
        notice = String.format(Locale.ROOT, "HC Kill Cam replay: %,d bytes (%.2f kB).", data.length, data.length / 1000.0);
    } catch (IOException e) {
      LOG.debug("HCW replay could not be cached", e);
      if (reportSize) notice = "HC Kill Cam could not measure this replay: " + e.getMessage();
    }

    synchronized (finalizationGate) {
      if (!currentCapture(version, session)) return;
      if (entry != null) {
        if (save && !local && automaticSharing()) entry.delivery = Delivery.SENDING;
        if (reportSize || clip.unconfirmed || ReplayCodec.eligibleForRelay(clip)) remember(entry);
      }
      if (notice != null) listener.notice(notice);
      if (clip.unconfirmed) {
        if (entry != null) listener.notice("Hardcore loss unconfirmed. Replay kept locally only.");
        return;
      }
    }

    Entry saved = null;
    String saveNotice = null;
    if (save && currentCapture(version, session)) {
      try {
        if (entry == null) throw new IOException("Replay too large for local storage");
        saved = store.save(entry);
        if (clip.pov != null && entry.localPov == null) saveNotice = "HC Kill Cam saved this replay in 3D only.";
        if (local) {
          LOG.info("Local dev death saved ({} bytes)", entry.data.length);
          saveNotice = "HC Kill Cam saved your death in Local Deaths.";
        }
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not save own HCW replay", e);
        saveNotice = entry == null ? "HC Kill Cam could not save this replay."
            : "HC Kill Cam could not save this replay permanently. Try the star in Death replays.";
      }
    }
    synchronized (finalizationGate) {
      if (!currentCapture(version, session)) return;
      if (saved != null) listener.ownDeathSaved(saved);
      if (saveNotice != null) listener.notice(saveNotice);
    }

    if (localPair != null && relay == null && entry != null && currentCapture(version, session))
      localPair.send(clip, entry);
    if (!local) publish(clip, entry, version, session);
    synchronized (finalizationGate) {
      if (!currentCapture(version, session)) return;
      if (entry != null) {
        if (notifyReady(entry)) enqueue(entry, now);
      } else if (automaticEnabled && !automaticPaused && !lowOnMemory() && scene == null && pending.isEmpty())
        pending.addLast(new PendingReplay(clip, null, expiresAt, false));
    }
  }

  boolean canShare(Entry entry) {
    return activeShare == null && currentOwner(entry);
  }

  private boolean currentOwner(Entry entry) {
    if (!entry.shareable() || closed || favorites == null || relay == null
        || sessionVersion != clearedSession || clientRevision <= 0
        || !RecentDeaths.playerKey(entry.ownerName).equals(localPlayerName)) return false;
    Death live = recent.get(entry.id, now());
    return live == null || live.delivery == Delivery.PRIVATE || live.delivery == Delivery.FAILED;
  }

  boolean sharing(UUID id) {
    SavedShare share = activeShare;
    return share != null && share.owner == ownerVersion && share.entry.id.equals(id);
  }

  synchronized SavedShare offerShare(Entry entry) {
    return canShare(entry) ? new SavedShare(entry) : null;
  }

  final class SavedShare {
    private final Entry entry;
    private final FavoriteReplays store = favorites;
    final boolean sharingEnabled = sending;
    private final long version = modeVersion, session = sessionVersion, owner = ownerVersion;
    private boolean answered;
    private ReplayUpload upload;
    private IntConsumer receipt;

    private SavedShare(Entry entry) { this.entry = entry; }

    private boolean valid() {
      return version == modeVersion && session == sessionVersion && owner == ownerVersion && currentOwner(entry);
    }

    void answer(boolean accepted) {
      synchronized (ReplayEngine.this) {
        if (answered) return;
        answered = true;
        if (!accepted || activeShare != null || !valid()) return;
        activeShare = this;
        if (submit(this::prepare)) return;
        activeShare = null;
      }
      listener.notice("HC Kill Cam is busy. Please try Share again.");
    }

    private void prepare() {
      boolean started = false;
      try {
        ReplayRelay transport = relay;
        if (transport == null || !valid() || !canPlay()) return;
        ReplayClip clip;
        var known = transport.capabilities();
        try {
          clip = store.openForSharing(entry, sharingEnabled, known == null || known.scene);
        } catch (IOException | UncheckedIOException e) {
          LOG.debug("Could not read the selected HCW replay", e);
          listener.notice("Could not open this saved replay. Nothing was uploaded.");
          return;
        }
        if (!sharingEnabled || entry.pk) clip.bank = null;
        upload = ReplayUpload.prepare(clip, version, session, known, entry.id);
        upload.explicit = true;
        if (!valid()) return;
        startUpload(upload, null);
        started = true;
      } catch (IOException e) {
        LOG.debug("Could not prepare the selected HCW replay", e);
        completeSavedShare(this, false);
      } finally {
        if (!started) release();
      }
    }

    private void release() {
      synchronized (ReplayEngine.this) {
        if (activeShare != this) return;
        activeShare = null;
      }
      listener.historyChanged();
    }
  }

  private void finishSavedShare(ReplayUpload upload, boolean accepted) {
    SavedShare share = activeShare;
    if (share != null && share.upload == upload) completeSavedShare(share, accepted);
  }

  private void completeSavedShare(SavedShare share, boolean accepted) {
    if (share != activeShare) return;
    try {
      Death live = recent.get(share.entry.id, now());
      persistDelivery(live, share, accepted ? Delivery.SENT : Delivery.FAILED);
      if (accepted && share.owner == ownerVersion && live != null && live.receivedAt == share.entry.receivedAt)
        acknowledge(share.upload, live);
    } finally {
      share.release();
    }
  }

  private void publish(ReplayClip clip, Death entry, long version, long session) {
    ReplayRelay transport = relay;
    if (!currentCapture(version, session) || clearedSession != session || transport == null || !sending
        || !ReplayCodec.eligibleForRelay(clip)) return;
    try {
      ReplayUpload upload = ReplayUpload.prepare(clip, version, session, transport.capabilities(),
          entry == null ? UUID.randomUUID() : entry.id);
      synchronized (finalizationGate) {
        if (!current(upload) || relay != transport) return;
        if (entry != null) entry.upload = upload;
      }
      startUpload(upload, entry);
    } catch (IOException e) {
      if (entry != null && currentCapture(version, session)) setDelivery(entry, Delivery.FAILED);
      LOG.debug("HCW replay could not be encoded for sharing", e);
    }
  }

  private static final String UPLOAD_FAILED =
      "HC Kill Cam upload failed. Your replay is saved locally. Open Death replays and select Try again.";

  private void setDelivery(Death entry, Delivery state) { persistDelivery(entry, null, state); }

  private void persistDelivery(Death entry, SavedShare share, Delivery state) {
    boolean explicit = share != null;
    if (!explicit && entry.delivery == state) return;
    if (entry != null) entry.delivery = state;
    FavoriteReplays store = explicit ? share.store : favorites;
    if (!explicit && (entry.ownTotal < 0 || store == null)) {
      listener.deliveryChanged(entry);
      return;
    }
    try {
      Entry saved = explicit ? store.updateOwnDelivery(share.entry, state) : store.updateDelivery(entry);
      if (saved != null) {
        listener.ownDeathSaved(saved);
        if (state == Delivery.FAILED) listener.notice(UPLOAD_FAILED);
      } else if (!explicit) listener.historyChanged();
    } catch (IOException | UncheckedIOException e) {
      if (!explicit) listener.historyChanged();
      LOG.debug(explicit ? "Could not persist viewer upload status" : "Could not update saved replay status", e);
      listener.notice(explicit ? (state == Delivery.SENT ? "Shared, but the saved replay status could not be updated."
          : "Upload failed. Your saved replay is still local.")
          : "HC Kill Cam could not update the upload status on this device.");
    }
  }

  private boolean current(ReplayUpload upload) {
    SavedShare share = activeShare;
    return upload != null && !closed && relay != null && upload.mode == modeVersion
        && upload.session == sessionVersion && sessionVersion == clearedSession
        && (upload.explicit ? share != null && share.upload == upload && share.owner == ownerVersion : sending);
  }

  boolean canRetry(Death entry) {
    return sending && entry.delivery == Delivery.FAILED && current(entry.upload)
        && entry.expiresAt > now();
  }

  void retry(UUID id) {
    boolean queued = submit(() -> {
      Death entry = recent.get(id, now());
      if (entry != null && canRetry(entry)) startUpload(entry.upload, entry);
      else listener.historyChanged();
    });
    if (!queued) listener.historyChanged();
  }

  private void startUpload(ReplayUpload upload, Death entry) {
    if (!current(upload) || entry != null && entry.upload != upload) return;
    upload.begin(clock.getAsLong());
    if (entry != null) setDelivery(entry, Delivery.SENDING);
    advanceUpload(upload, entry);
  }

  private void advanceUpload(ReplayUpload upload, Death entry) {
    ReplayRelay transport = relay;
    if (transport == null || !current(upload)) return;
    applyUpload(upload, entry, upload.next(transport.capabilities(), clock.getAsLong()));
  }

  private void applyUpload(ReplayUpload upload, Death entry, ReplayUpload.Action action) {
    if (!current(upload) || entry != null && entry.upload != upload) return;
    switch (action) {
      case WAIT:
        worker.schedule(() -> advanceUpload(upload, entry), ReplayUpload.POLL_MS, TimeUnit.MILLISECONDS);
        break;
      case RETRY_LATER:
        worker.schedule(() -> send(upload, entry), ReplayUpload.RETRY_MS, TimeUnit.MILLISECONDS);
        break;
      case SEND:
        send(upload, entry);
        break;
      case SENT:
      case FAILED:
      case REJECTED:
        if (entry == null) finishSavedShare(upload, action == ReplayUpload.Action.SENT);
        else {
          if (action != ReplayUpload.Action.FAILED) entry.upload = null;
          setDelivery(entry, action == ReplayUpload.Action.SENT
              ? Delivery.SENT : Delivery.FAILED);
          if (action == ReplayUpload.Action.SENT) acknowledge(upload, entry);
        }
        break;
    }
  }

  private void acknowledge(ReplayUpload upload, Death entry) {
    entry.upload = null;
    try {
      entry.shared = upload.sharedView(entry);
      if (entry.shared != null) matchActive(entry);
    } catch (IOException invalid) {
      LOG.debug("Shared camera unavailable", invalid);
    }
  }

  private void uploadResponse(ReplayUpload upload, Death entry, int status) {
    if (upload.explicit) {
      SavedShare share;
      synchronized (this) {
        share = activeShare;
        if (share == null || share.upload != upload) return;
        if (status != 204) share.receipt = null;
      }
      if (status == 204) {
        completeSavedShare(share, true);
        return;
      }
      if (share.owner != ownerVersion) {
        share.release();
        return;
      }
    }
    if (current(upload) && (entry == null || entry.upload == upload))
      applyUpload(upload, entry, upload.response(status));
  }

  private synchronized void send(ReplayUpload upload, Death entry) {
    if (!current(upload) || entry != null && (entry.upload != upload || entry.expiresAt <= now())) return;
    IntConsumer receipt = status -> {
      try {
        worker.execute(() -> uploadResponse(upload, entry, status));
      } catch (RejectedExecutionException stopped) {
      }
    };
    if (upload.explicit) activeShare.receipt = receipt;
    if (!upload.publish(relay, receipt)) {
      if (upload.explicit) activeShare.receipt = null;
      applyUpload(upload, entry, ReplayUpload.Action.FAILED);
    }
  }

  private void receive(ReplayRelay.Event event) {
    var matcher = announcements;
    if (event.notice != null) {
      if (!regularWorld || !notices) return;
      DeathBroadcast.Death death = DeathBroadcast.parse(event.notice.text);
      if (death == null || !death.player.equals(event.notice.victim)) return;
      listener.announcement(event.notice);
      showVerified(matcher, matcher.announce(death, event.messageTime, event.time));
      return;
    }
    if (event.death != null) {
      if (!regularWorld) showVerified(matcher, matcher.announce(event.death, event.messageTime, event.time));
      return;
    }
    try {
      RealViewPacket packet = RealViewPacket.received(event.data);
      ReplayClip clip = ReplayArchiveClient.decodePublic(packet);
      if (clientRevision >= 0 && clip.revision != clientRevision) return;
      UUID id = event.archiveId > 0 ? new UUID(0, event.archiveId) : UUID.randomUUID();
      Death entry = packet.entry(id, clip,
          event.receivedAt, event.time + RETENTION_MS, false);
      entry.estimatedTime = event.estimated;
      if ((sources & entry.kind) == 0) return;
      if (entry.kind != ReplayDetails.HCW) {
        checkAudience(entry);
        return;
      }
      cacheIncoming(entry);
      if (!entry.pk || regularWorld) remember(entry);
      if (regularWorld) checkAudience(entry);
      if (!regularWorld || notices)
        showVerified(matcher, matcher.receive(entry.displayName, entry.pk ? clip.name : null, event.time, entry));
    } catch (IOException e) {
      LOG.debug("Discarded invalid HCW relay replay", e);
    }
  }

  private void checkAudience(Death entry) { checkAudience(entry, null, null); }

  private void checkAudience(Death entry, ReplayAnnouncements<Death> matcher, DeathBroadcast.Death observed) {
    boolean linkOnly = observed == null && entry.kind == ReplayDetails.HCW;
    long version = modeVersion, session = clearedSession, automatic = autoVersion;
    DeathBroadcast.Death recorded = observed != null && entry.filterTotal <= 0 ? observed
        : new DeathBroadcast.Death(observed == null ? entry.displayName : observed.player,
            observed == null ? null : observed.killer, Integer.toString(entry.filterTotal));
    listener.acceptsDeath(recorded).thenAccept(pass -> {
      if (!Boolean.TRUE.equals(pass)) return;
      submit(() -> {
        if (version != modeVersion || session != sessionVersion
            || (matcher != null && matcher != announcements) || (linkOnly && !regularWorld)) return;
        if (observed != null && entry.filterTotal == 0 && observed.totalLevel > 0 && observed.totalLevel <= 3000) {
          entry.filterTotal = observed.totalLevel;
          entry.cacheQueued = false;
        }
        if (!allowed(entry)) return;
        entry.visible = true;
        if (linkOnly) {
          matchActive(entry);
          listener.historyChanged();
          link(entry);
          return;
        }
        if (observed == null) remember(entry);
        else listener.historyChanged();
        if (notifyReady(entry) && automatic == autoVersion) enqueue(entry, entry.expiresAt - RETENTION_MS);
      });
    });
  }

  private void showVerified(ReplayAnnouncements<Death> matcher, ReplayAnnouncements.Match<Death> match) {
    if (match == null || matcher != announcements) return;
    verifyPerspective(matcher, match.death, match.replay);
    if (match.also != null) verifyPerspective(matcher, match.death, match.also);
  }

  private void verifyPerspective(ReplayAnnouncements<Death> matcher, DeathBroadcast.Death observed, Death entry) {
    if (!entry.pk) {
      entry.confirmOpponent(observed.killer);
      if (primaryEntry != null && primaryEntry.id.equals(entry.id)) primaryEntry.confirmOpponent(observed.killer);
      if (pair != null && pair.other != null && pair.other.id.equals(entry.id)) pair.other.confirmOpponent(observed.killer);
      if (pair != null && !eligiblePair(now())) removeAlternate();
    }
    if (entry.pk && !regularWorld) remember(entry);
    checkAudience(entry, matcher, observed);
  }

  private void enqueue(Death entry, long queuedSince) {
    if (!automaticEnabled) return;
    if (pending.size() >= MAX_PENDING) pending.removeFirst();
    pending.addLast(new PendingReplay(null, entry, queuedSince + QUEUE_RETENTION_MS, false));
  }

  private final ReplayPacer pacer = new ReplayPacer();
  private ScheduledFuture<?> nextPump;

  private static final class RasterBuffers {
    final AtomicInteger commands = new AtomicInteger();
    final ReplayResolution resolution;
    private volatile SoftReference<ReplayRaster> storage;
    private volatile boolean released;
    private long retryAt = Long.MIN_VALUE;
    private int capacity;

    RasterBuffers(PovTrack tape, boolean interactive) {
      resolution = interactive ? new ReplayResolution() : null;
      capacity = ReplayRaster.capacity(tape, interactive);
      reserve();
    }

    private ReplayRaster reserve() {
      var value = new ReplayRaster(capacity, resolution, commands);
      storage = new SoftReference<>(value);
      if (released) storage.clear();
      return value;
    }

    ReplayRaster frame(long now) {
      if (released) return null;
      ReplayRaster value = storage.get();
      if (value == null) {
        if (now < retryAt) return null;
        retryAt = now + MEMORY_RETRY_MS;
        value = reserve();
      } else if (value.rgb.length < capacity) {
        if (value.output != null) value.output.releaseClips();
        storage.clear();
        value = reserve();
      }
      return released ? null : value;
    }

    void clear() {
      released = true;
      storage.clear();
    }

    void release() {
      ReplayRaster value = storage.get();
      clear();
      if (value != null && value.output != null) value.output.releaseClips();
    }
  }

  private void pump() {
    long start = System.nanoTime();
    try {
      tick();
    } finally {
      if (!closed) {
        long delay = pacer.delay(start, System.nanoTime(), playback != null && playback.playing);
        try {
          nextPump = worker.schedule(this::pump, delay, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException stopped) {
          if (!closed) throw stopped;
        }
      }
    }
  }

  private void tick() {
    if (closed || sessionVersion != clearedSession) return;
    try {
      long now = now();
      ReplayRelay transport = relay;
      if (workerMode != modeVersion) return;
      if (transport != null && clientRevision != 0) transport.poll(now);
      if (now >= nextExpirySweep) {
        recent.expire(now);
        inbox.expire(now);
        nextExpirySweep = now + 1000;
        if (localPair != null && transport == null && clientRevision > 0 && !lowOnMemory()) {
          String recipient = localPlayerName;
          Death preview = localPair.poll(recipient, clientRevision, now + RETENTION_MS);
          if (preview != null && !closed && workerMode == modeVersion && sessionVersion == clearedSession
              && recipient != null && recipient.equals(localPlayerName) && preview.revision == clientRevision
              && allowed(preview)) {
            remember(preview);
            if (notifyReady(preview)) enqueue(preview, now);
          }
        }
      }
      if (scene != null && raster.released) {
        releaseAfterExhaustion();
        return;
      }
      if (lowOnMemory()) {
        if (scene != null) {
          retainPreparingReplay();
          end();
          listener.notice(LOW_MEMORY_NOTICE);
        }
        return;
      }
      ReplayRelay.Event event = transport == null || clientRevision == 0 ? null : transport.nextEvent();
      if (workerMode != modeVersion || sessionVersion != clearedSession) return;
      if (event != null) receive(event);
      else announcements.expire(now);
      if (scene != null && sceneExpiresAt <= now) end();
      if (pair != null && pair.other != null && (primaryEntry.expiresAt <= now || pair.other.expiresAt <= now
          || !allowed(primaryEntry) || !allowed(pair.other)))
        removeAlternate();
      pending.removeIf(replay -> replay.expiresAt <= now);
      if (manualPending != null && manualPending.expiresAt <= now) manualPending = null;
      if (retryPending != null && retryPending.expiresAt <= now) retryPending = null;
      PendingReplay ready = manualPending;
      if (ready == null && automaticEnabled && !automaticPaused)
        ready = retryPending != null ? retryPending : pending.peekFirst();
      if (playback != null && playback.expired(now, ready != null)) {
        LOG.debug("Replay closed after reaching {} ms", playback.duration);
        end();
      }
      if (scene == null && ready != null) {
        if (ready.manual) manualPending = null;
        else if (ready == retryPending) retryPending = null;
        else pending.removeFirst();
        preparingReplay = ready;
        ReplayClip clip;
        try {
          clip = ready.directClip != null ? ready.directClip : playbackClip(ready.entry);
        } catch (IOException invalid) {
          preparingReplay = null;
          LOG.debug("Could not open queued HCW replay", invalid);
          return;
        }
        ReplayScene next = new ReplayScene(clip);
        raster = new RasterBuffers(clip.pov, listener.replayWidth() >= 0);
        sceneId++;
        scene = next;
        primaryEntry = clip.hasRealView() && clip.kind == ReplayDetails.HCW ? ready.entry : null;
        historyLookup = ready.manual;
        sceneExpiresAt = ready.expiresAt;
        automaticScene = !ready.manual;
        preparing = now;
        spareAssetBytes = 0;
        listener.loadAssets(new Assets(next, ASSET_BUDGET), next.assets(), next.clip);
      }
      if (scene == null) return;
      if (playback == null && now - preparing > 25000) startPlaying(now);
      if (playback == null) return;
      if (playback.applyStyle(listener.replayStyle())) {
        leaveSplitFor3D();
        dirty = true;
        if (preparingReplay == null && pair == null) {
          historyLookup = !automaticScene;
          findPerspective();
        }
      }
      boolean wasPlaying = playback.playing;
      playback.advance(now);
      if (raster.resolution != null &&
          raster.resolution.update(listener.replayWidth(), !playback.playing, now)) dirty = true;
      if (wasPlaying || dirty) {
        ReplayRaster buffers = raster.frame(clock.getAsLong());
        if (buffers == null) {
          releaseAfterExhaustion();
          return;
        }
        dirty = false;
        long start = System.nanoTime();
        renderFrame(buffers, playback.time(now));
        if (wasPlaying && playback.finished) playback.finalFrameRendered(now());
        if (buffers.resolution != null) buffers.resolution.rendered(now, System.nanoTime() - start);
        if (preparingReplay != null) {
          var opened = preparingReplay.entry;
          played(opened == null ? scene.clip.playedId : opened.id, scene.clip);
          preparingReplay = null;
          if (automaticScene && automaticEnabled && (!scene.clip.test || reportSize)) listener.death();
          findPerspective();
        } else if (pair != null && (pair.selected || pair.split) && !pair.played) {
          if (pair.other != null) played(pair.other.id, pair.scene.clip);
          pair.played = true;
        }
      }
    } catch (OutOfMemoryError exhausted) {
      releaseAfterExhaustion();
    } catch (RuntimeException e) {
      LOG.warn("Could not display HCW replay", e);
      end();
    }
  }

  void renderFrame(ReplayRaster buffers, int time) {
    if (pair != null && (pair.split || pair.selected)) {
      try {
        if (pair.split) {
          renderPass(buffers, time, !pair.selected, ReplayRaster.Pass.COMPANION);
          renderPass(buffers, time, pair.selected, ReplayRaster.Pass.FOCUS);
        } else renderPass(buffers, time, true, ReplayRaster.Pass.SINGLE);
        return;
      } catch (OutOfMemoryError exhausted) {
        abandonCamera();
      } catch (RuntimeException invalid) {
        removeAlternate();
        LOG.debug("Secondary replay camera unavailable", invalid);
      }
      time = Math.max(playback.start, Math.min(time, playback.duration));
    }
    renderPass(buffers, time, false, ReplayRaster.Pass.SINGLE);
  }

  private void renderPass(ReplayRaster buffers, int time, boolean alternate, ReplayRaster.Pass pass) {
    buffers.pass = pass;
    buffers.alternate = alternate;
    var partner = pair == null ? null : pair.partner(alternate);
    (alternate ? pair.scene : scene).renderPixels(buffers, sceneId, time, playback, partner);
    listener.frame(buffers);
  }

  private void played(UUID id, ReplayClip clip) {
    inbox.played(id, clip);
    if (id == null) return;
    pending.removeIf(p -> p.entry != null && id.equals(p.entry.id));
    if (retryPending != null && retryPending.entry != null && id.equals(retryPending.entry.id))
      retryPending = null;
  }

  private synchronized void startPlaying(long now) {
    if (playback != null) return;
    if (closed || sessionVersion != clearedSession || (automaticScene && !automaticEnabled)) {
      end();
      return;
    }
    if (raster.released) {
      releaseAfterExhaustion();
      return;
    }
    boolean low = lowOnMemory();
    if (low || !scene.hasPlayerModel()) {
      if (low) retainPreparingReplay();
      String message = low
          ? LOW_MEMORY_NOTICE : "The player model is unavailable. Try playing this replay again shortly.";
      end();
      listener.notice(message);
      return;
    }
    scene.prepareFlights();
    boolean cached = scene.cached();
    LOG.debug("Viewer opened: cache_3d={}, meshes={}, textures={}, maps={}, sprites={}, hitsplat_styles={}, projectile_poses={}",
        cached, scene.meshes.size(), scene.textures.size(), scene.ground.length, scene.sprites.size(),
        scene.hitsplats.size(), scene.meshes.keySet().stream().filter(key -> key < 0).count());
    playback = new ReplayPlayback(scene.clip, now);
    dirty = true;
    scene.clip.stats = ReplayStats.forClip(scene.clip);
    listener.open(sceneId, scene.clip, cached);
  }

  private void retainPreparingReplay() {
    if (preparingReplay == null || ++preparingReplay.attempts > 2) return;
    if (preparingReplay.manual) manualPending = preparingReplay;
    else if (automaticEnabled) retryPending = preparingReplay;
  }

  private void releaseScene() {
    archiveLookup.set(null);
    preparingReplay = null;
    playback = null;
    scene = null;
    primaryEntry = null;
    pair = null;
    if (raster != null) raster.release();
    raster = null;
  }

  private void end() {
    releaseScene();
    listener.end();
  }

  private void releaseAfterExhaustion() {
    allocationFailed();
    retainPreparingReplay();
    end();
    listener.notice(LOW_MEMORY_NOTICE);
  }

  @Override public synchronized void close() {
    synchronized (finalizationGate) {
      closed = true;
      activeShare = null;
      localPlayerName = null;
      if (relay != null) relay.close();
      recent.close();
      capture.close();
      rankingWorker.shutdownNow();
      worker.shutdownNow();
    }
  }

  private static long terrainBytes(int cells, int props) {
    return 48L * ReplayGround.GRID * ReplayGround.GRID + 528L * cells + 96L * props;
  }

  final class Assets {
    private final ReplayScene target;
    private final ReplayMesh.FaceCache faces = new ReplayMesh.FaceCache();
    private final ByteBuffer[] spareModels = new ByteBuffer[4];
    private int nextSpare;
    private long assetBytes, queuedBytes;
    private final RasterBuffers buffers = raster;
    private final long budget;
    private final boolean optional;
    private long assetLimit, terrainLimit;
    private volatile boolean failed;
    private int queuedAssets;

    Assets(ReplayScene target, long budget) {
      this.target = target;
      optional = target != scene;
      this.budget = assetLimit = terrainLimit = budget;
    }

    boolean active() {
      return !closed && !failed && (optional ? isAlternate(target) : scene == target) && !buffers.released;
    }

    boolean canLoad() { return active() && !lowOnMemory(); }

    void preparingTerrain(ReplayLand[] maps) {
      terrainLimit = budget * TERRAIN_BUDGET / ASSET_BUDGET;
      assetLimit = terrainLimit;
      for (ReplayLand map : maps) assetLimit -= terrainBytes(map.cells, map.cells);
    }

    void terrainReady() { assetLimit = budget; }

    void exhausted() {
      if (!active()) return;
      if (optional) {
        failed = true;
        submit(() -> { if (isAlternate(target)) abandonCamera(); }, TaskKind.BOUNDARY);
        return;
      }
      allocationFailed();
      buffers.clear();
    }

    private boolean accept(Runnable task) {
      if (!active()) return true;
      return submit(() -> {
        if (!active()) return;
        try {
          task.run();
        } catch (OutOfMemoryError exhausted) {
          if (!optional) throw exhausted;
          abandonCamera();
        } catch (RuntimeException invalid) {
          if (!optional) throw invalid;
          removeAlternate();
          LOG.debug("Second replay camera unavailable", invalid);
        }
      });
    }

    private synchronized AssetAdmission reserve(long bytes) {
      if (!canLoad()) return AssetAdmission.SKIP;
      if (bytes > assetLimit - assetBytes) {
        return queuedAssets == 0 ? AssetAdmission.SKIP : AssetAdmission.RETRY;
      }
      if (queuedAssets > 0 && bytes > QUEUED_ASSET_BUDGET - queuedBytes) return AssetAdmission.RETRY;
      queuedBytes += bytes;
      assetBytes += bytes;
      queuedAssets++;
      return AssetAdmission.LOAD;
    }

    private boolean submitReserved(long bytes, Runnable task) {
      if (accept(() -> {
        try {
          task.run();
        } finally {
          settle(bytes, 0);
        }
      })) return true;
      settle(bytes, bytes);
      return false;
    }

    private synchronized void settle(long bytes, long refunded) {
      queuedBytes -= bytes;
      assetBytes -= refunded;
      queuedAssets--;
    }

    private synchronized void refund(long bytes) { assetBytes -= bytes; }

    private boolean asset(long bytes, Runnable task) {
      AssetAdmission admission = reserve(bytes);
      return admission == AssetAdmission.LOAD ? submitReserved(bytes, task) : admission == AssetAdmission.SKIP;
    }

    boolean ready() { return ready(ReplayRaster.DEFAULT_BRIGHTNESS); }

    boolean ready(double brightness) {
      return ready(brightness, Map.of(), new ReplayLootView.Item[0]);
    }

    boolean ready(double brightness, Map<Integer, ReplayMenu.Npc> options,
        ReplayLootView.Item[] loot) {
      return accept(() -> {
        target.npcOptions = options;
        for (int i = 0; i < loot.length; i++) {
          if (loot[i] == null) {
            ReplayLoot.Drop d = target.clip.loot.drops.get(i);
            loot[i] = new ReplayLootView.Item(d, null, d.id);
          }
        }
        target.loot = loot;
        target.brightness = brightness;
        if (optional) finishAlternate(target);
        else {
          spareAssetBytes = ASSET_BUDGET - assetBytes;
          if (playback == null) startPlaying(now());
          else findPerspective();
        }
      });
    }

    synchronized boolean hasPendingAssets() { return queuedAssets != 0; }

    synchronized boolean reserveBackground(int cells, int props) {
      long remaining = budget - terrainBytes(cells, props);
      if (!canLoad() || remaining < assetBytes) return false;
      assetLimit = remaining;
      return true;
    }

    boolean land(ReplayLand.Terrain map) {
      assetLimit = map.background ? budget : terrainLimit;
      return asset(terrainBytes(map.cells, map.props.size()), () -> {
        if (map.background) map.props.removeIf(prop -> !target.meshes.containsKey(prop.mesh));
        target.addTerrain(map);
      });
    }

    boolean style(ReplaySprites.Style style) {
      return accept(() -> target.hitsplats.put(style.id, style));
    }

    boolean sprite(int id, int width, int height, int x, int y, int advance, int[] pixels) {
      if (!active()) return true;
      return asset(96L + pixels.length * 4L, () -> target.sprites.put(id,
          new ReplayDecoration.Sprite(width, height, x, y, advance, pixels)));
    }

    boolean texture(int id, int side, int[] pixels) {
      return texture(id, side, pixels, 0, 0);
    }

    boolean texture(int id, int side, int[] pixels, int direction, int speed) {
      return asset(ReplayMesh.Texture.estimatedBytes(side),
          () -> target.textures.put(id, new ReplayMesh.Texture(side, pixels, direction, speed)));
    }

    private synchronized ByteBuffer modelBuffer(int size) {
      for (int i = 0; i < spareModels.length; i++) {
        ByteBuffer buffer = spareModels[i];
        if (buffer != null && buffer.capacity() == size) {
          spareModels[i] = null;
          return buffer.clear();
        }
      }
      return ByteBuffer.allocate(size);
    }

    private synchronized void recycleModel(ByteBuffer buffer) {
      if (buffer.capacity() > 128 * 1024) return;
      spareModels[nextSpare] = buffer;
      nextSpare = (nextSpare + 1) % spareModels.length;
    }

    boolean model(int id, Model model) {
      return model(id, model, 128, 128, 0);
    }

    boolean model(int id, Model model, int scaleXZ, int scaleY, int rotationDegrees) {
      if (!active() || model == null) return true;
      int n = model.getVerticesCount(), f = model.getFaceCount();
      if (n < 0 || f < 0 || n > 65536 || f > 100000) return true;
      short[] tex = model.getFaceTextures();
      int textured = 0;
      if (tex != null) {
        for (int i = 0; i < f; i++) if (tex[i] != -1) textured++;
      }
      long estimated = ReplayMesh.estimatedBytes(n, f, textured);
      AssetAdmission admission = reserve(estimated);
      if (admission != AssetAdmission.LOAD) return admission == AssetAdmission.SKIP;
      ByteBuffer payload = modelBuffer(8 + n * 12 + f * 28 + textured * 12);
      payload.putInt(n);
      payload.putInt(f);
      float[] x = model.getVerticesX(), y = model.getVerticesY(), z = model.getVerticesZ();
      float factorXZ = scaleXZ / 128f, factorY = scaleY / 128f;
      double radians = Math.toRadians(rotationDegrees);
      float sin = (float) Math.sin(radians), cos = (float) Math.cos(radians);
      for (int i = 0; i < n; i++) {
        payload.putFloat((x[i] * cos + z[i] * sin) * factorXZ);
        payload.putFloat(y[i] * factorY);
        payload.putFloat((z[i] * cos - x[i] * sin) * factorXZ);
      }
      int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
      int[] p = model.getFaceColors1(), q = model.getFaceColors2(), r = model.getFaceColors3();
      byte[] alpha = model.getFaceTransparencies(), mapping = model.getTextureFaces();
      byte[] priorities = model.getFaceRenderPriorities();
      int[] ta = model.getTexIndices1(), tb = model.getTexIndices2(), tc = model.getTexIndices3();
      for (int i = 0; i < f; i++) {
        payload.putInt(a[i]);
        payload.putInt(b[i]);
        payload.putInt(c[i]);
        payload.putInt(p[i]);
        payload.putInt(q[i]);
        payload.putInt(r[i]);
        int material = tex == null || tex[i] == -1 ? 0 : (tex[i] & 65535) + 1;
        int priority = priorities == null || i >= priorities.length ? 0 : Math.min(11, priorities[i] & 255);
        payload.putInt((alpha == null ? 0 : alpha[i] & 255) | (material << 8) | (priority << 25));
        if (material == 0) continue;
        int t = mapping == null || mapping[i] == -1 ? -1 : mapping[i] & 255;
        boolean mapped = t >= 0 && ta != null && tb != null && tc != null
            && t < ta.length && t < tb.length && t < tc.length;
        payload.putInt(mapped ? ta[t] : a[i]);
        payload.putInt(mapped ? tb[t] : b[i]);
        payload.putInt(mapped ? tc[t] : c[i]);
      }
      payload.flip();
      return submitReserved(estimated, () -> {
        ReplayMesh mesh = new ReplayMesh(payload, faces);
        recycleModel(payload);
        target.meshes.put(id, mesh);
        refund(mesh.sharedFaceBytes());
      });
    }
  }
}
