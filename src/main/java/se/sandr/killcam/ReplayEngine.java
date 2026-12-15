package se.sandr.killcam;

import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import net.runelite.api.Model;
import net.runelite.api.events.ChatMessage;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns capture, playback and rendering on a single JVM worker thread. */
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
  private enum TaskKind { GENERAL, CAPTURE, DEATH }
  private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
    Thread t = new Thread(task, "hcw-kill-cam");
    t.setDaemon(true);
    return t;
  });
  private final AtomicInteger tasks = new AtomicInteger();
  private final ReplayRecorder recorder = new ReplayRecorder();
  private final List<ReplayRecorder> pkRecorders = new ArrayList<>();
  // Reserve the frame buffers before optional models. The JVM can reclaim them independently
  // even when a mesh is being decoded and both threads still have the scene on their stack.
  private volatile SoftReference<ReplayRaster> raster;
  private final RecentDeaths recent = new RecentDeaths();
  private final Deque<PendingReplay> pending = new ArrayDeque<>();
  private final ReplayAnnouncements<RecentDeaths.Death> announcements = new ReplayAnnouncements<>();
  private final Listener listener;
  private final boolean reportSize;
  private final LongSupplier clock;
  private volatile long memoryRetryAt = Long.MIN_VALUE;
  private long lastObservation = Long.MIN_VALUE; // Only accessed on the client thread.
  private volatile ReplayRelay relay;
  private volatile FavoriteReplays favorites;
  private volatile String localPlayerName;
  private volatile SavedShare activeShare;
  private volatile boolean automaticEnabled;
  private volatile boolean automaticPaused;
  private volatile boolean sending;
  private volatile long modeVersion;
  private volatile long sessionVersion, clearedSession;
  private volatile int clientRevision = -1;
  private PendingReplay preparingReplay, manualPending, retryPending;
  private volatile long autoVersion;
  private volatile boolean closed;
  private volatile ReplayScene scene;
  private ReplayPlayback playback;
  private int sceneId;
  private long preparing, sceneExpiresAt, nextExpirySweep;
  private boolean dirty;
  private boolean automaticScene;
  private ReplayDemo nextDemo = ReplayDemo.first();

  private static final class PendingReplay {
    final ReplayClip directClip;
    final RecentDeaths.Death entry;
    final long expiresAt;
    final boolean manual;
    int attempts;

    PendingReplay(ReplayClip directClip, RecentDeaths.Death entry, long expiresAt, boolean manual) {
      this.directClip = directClip;
      this.entry = entry;
      this.expiresAt = expiresAt;
      this.manual = manual;
    }
  }

  interface Listener {
    void loadAssets(Assets assets, CacheRequest request, ReplayClip clip);
    void open(int id, ReplayClip replay, boolean cached);
    /** Consume the frame before returning. The renderer reuses its buffer. */
    void frame(byte[] frame);
    void end();
    void death();
    void notice(String message);
    default void deliveryChanged(RecentDeaths.Death entry) {}
    default void ownDeathSaved(FavoriteReplays.Entry entry) {}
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
    this.listener = listener;
    this.reportSize = reportSize;
    this.clock = clock;
    worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    worker.scheduleWithFixedDelay(this::tick, 0, 20, TimeUnit.MILLISECONDS);
  }

  synchronized void setRelayMode(OkHttpClient http, HttpUrl endpoint, boolean send, FavoriteReplays store) {
    if (closed) return;
    ReplayRelay previous = relay;
    relay = null;
    if (previous != null) previous.close();
    activeShare = null;
    localPlayerName = null;
    favorites = store;
    sending = send;
    try {
      worker.execute(() -> {
        recorder.reset();
        pkRecorders.clear();
        pending.clear();
        manualPending = retryPending = null;
        if (scene != null && automaticScene) end();
        for (RecentDeaths.Death entry : recent.visibleDeaths(KillCamRuntime.now())) {
          if (entry.upload != null || entry.delivery == RecentDeaths.Delivery.SENDING) {
            entry.upload = null;
            if (entry.delivery == RecentDeaths.Delivery.SENDING) setDelivery(entry, RecentDeaths.Delivery.PRIVATE);
          }
        }
        announcements.clear();
      });
    } catch (RejectedExecutionException stopped) {
      return;
    }
    modeVersion++;
    if (endpoint != null) {
      relay = new ReplayRelay(http, endpoint);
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

  void setClientRevision(int revision) {
    clientRevision = revision;
    if (revision == 0) localPlayerName = null;
  }

  // This name is used locally to restrict the Share action to the recorded character.
  void localPlayerName(String name) {
    localPlayerName = favorites == null || name == null ? null : RecentDeaths.playerKey(name);
  }

  boolean automaticSharing() { return sending && relay != null && !closed; }

  boolean hasRecentDeaths() { return !closed && clearedSession == sessionVersion && recent.available(); }

  List<RecentDeaths.Death> visibleDeaths() {
    return clearedSession == sessionVersion ? recent.visibleDeaths(KillCamRuntime.now()) : List.of();
  }

  RecentDeaths.Death findDeath(String player, long announcedAt, int revision) {
    return clearedSession == sessionVersion ? recent.find(player, announcedAt, revision, KillCamRuntime.now()) : null;
  }

  void playRecentDeath(UUID id) {
    submit(() -> playAgain(recent.get(id, KillCamRuntime.now())));
  }

  void playHistoryDeath(RecentDeaths.Death death, int revision) {
    submit(() -> {
      if (death.visible && death.expiresAt > KillCamRuntime.now()) playAgain(death, revision);
    });
  }

  void playFavorite(FavoriteReplays favorites, FavoriteReplays.Entry entry, int revision) {
    submit(() -> {
      if (!canPlay()) return;
      try {
        ReplayClip clip = favorites.open(entry);
        clip.revision = revision;
        prioritize(clip, KillCamRuntime.now() + RecentDeaths.RETENTION_MS);
      } catch (IOException e) {
        LOG.debug("Could not open the saved HCW replay", e);
        listener.notice("HCW Kill Cam could not open this saved replay.");
      }
    });
  }

  void playLatestDeath(String player, int revision) {
    submit(() -> {
      RecentDeaths.Death death = recent.latest(player, revision, KillCamRuntime.now());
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

  private boolean openDemo(ReplayDemo demo, int revision) {
    if (!canPlay()) return false;
    try {
      prioritize(demo.load(revision), KillCamRuntime.now() + RecentDeaths.RETENTION_MS);
      return true;
    } catch (IOException e) {
      LOG.debug("Could not read the bundled {} replay", demo, e);
      listener.notice("HCW Kill Cam could not load the demo.");
      return false;
    }
  }

  private void playAgain(RecentDeaths.Death death) {
    if (death != null) playAgain(death, death.revision);
  }

  private void playAgain(RecentDeaths.Death death, int revision) {
    if (!canPlay()) return;
    try {
      ReplayClip clip = ReplayCodec.decode(death.data);
      clip.fromRelay = death.fromRelay;
      clip.stats = death.stats;
      clip.revision = revision;
      prioritize(clip, Math.min(death.expiresAt, KillCamRuntime.now() + RecentDeaths.RETENTION_MS));
    } catch (IOException e) {
      LOG.debug("Could not replay the selected HCW replay", e);
    }
  }

  private boolean canPlay() {
    if (lowOnMemory()) {
      listener.notice(LOW_MEMORY_NOTICE);
      return false;
    }
    return true;
  }

  private void prioritize(ReplayClip clip, long expiresAt) {
    if (!canPlay()) return;
    if (scene != null) end();
    manualPending = new PendingReplay(clip, null, expiresAt, true);
  }

  boolean observe(long now, KillCamRuntime.Sample sample) {
    return observe(now, sample, null);
  }

  boolean lowOnMemory() { return clock.getAsLong() < memoryRetryAt; }

  void allocationFailed() { memoryRetryAt = clock.getAsLong() + MEMORY_RETRY_MS; }

  // Keep the rolling timeline at roughly game-tick resolution under pressure.
  boolean captureDue(long now, boolean event) {
    return event || !lowOnMemory() || lastObservation == Long.MIN_VALUE
        || now < lastObservation || now - lastObservation >= 500;
  }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim) {
    long version = modeVersion;
    boolean marker = sample.death || sample.test || pkVictim != null;
    if (!captureDue(now, marker || sample.crowdShot != null || sample.state.hit != null || sample.state.shot != null)) return false;
    boolean accepted = submit(() -> {
      if (version != modeVersion) return;
      for (ReplayRecorder pk : pkRecorders) pk.sample(now, sample);
      if (pkVictim != null && (sending || (viewerOnly() && favorites != null))
          && pkRecorders.size() < MAX_PK_RECORDINGS
          && pkRecorders.stream().noneMatch(pk -> pk.recordingPkOf(pkVictim))) {
        ReplayRecorder pk = recorder.forkForPk(now, sample, pkVictim);
        if (pk != null) pkRecorders.add(pk);
      }
      boolean marked = recorder.sample(now, sample);
      if (sample.test && reportSize) {
        listener.notice(marked ? "HCW Kill Cam test marked. Keep fighting for 7 seconds."
            : "HCW Kill Cam test unavailable. Let the current recording finish.");
      }
      finish(now, version);
    }, marker ? TaskKind.DEATH : TaskKind.CAPTURE);
    if (accepted) lastObservation = now;
    return accepted;
  }

  void pulse(long now) {
    long version = modeVersion;
    submit(() -> finish(now, version), TaskKind.CAPTURE);
  }

  boolean confirm(long now, long death) {
    long version = modeVersion;
    return submit(() -> {
      if (version != modeVersion) return;
      recorder.confirm(now, death);
      finish(now, version);
    }, TaskKind.DEATH);
  }

  void leave(long now) {
    long version = modeVersion;
    submit(() -> {
      if (version != modeVersion) return;
      recorder.leave(now);
      for (ReplayRecorder pk : pkRecorders) pk.leave(now);
      finish(now, version);
    }, TaskKind.CAPTURE);
  }

  synchronized void clear() {
    if (closed) return;
    long version = ++sessionVersion;
    activeShare = null;
    localPlayerName = null;
    if (relay != null) {
      relay.resetSubscription();
      relay.cancelUploads();
    }
    lastObservation = Long.MIN_VALUE;
    // Logout must run even when ordinary work admission is saturated.
    worker.execute(() -> {
      recorder.reset();
      pkRecorders.clear();
      recent.clear();
      pending.clear();
      manualPending = retryPending = null;
      announcements.clear();
      end();
      clearedSession = version;
    });
  }

  synchronized void clearAnnouncements() {
    if (closed) return;
    if (relay != null) relay.resetSubscription();
    worker.execute(announcements::clear);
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
    // RuneLite can deliver the announcement while a map is loading. Keep its arrival
    // order in the relay queue until tick() sees the client revision again.
    if (death == null || transport == null) return;
    long now = KillCamRuntime.now();
    boolean ownDeath = localPlayer != null
        && RecentDeaths.playerKey(localPlayer).equals(RecentDeaths.playerKey(death.player));
    long version = modeVersion;
    transport.announce(death, timestamp);
    if (ownDeath && death.killer != null) submit(() -> {
      if (version == modeVersion) recorder.nameKiller(now, death.player, death.killer);
    });
  }

  void control(int id, char op, int a, int b) {
    submit(() -> {
      if (scene == null || id != sceneId || playback == null) return;
      if (op == 'x') {
        end();
      } else {
        playback.control(op, a, b, scene, KillCamRuntime.now());
        dirty = true;
      }
    });
  }

  private boolean submit(Runnable task) {
    return submit(task, TaskKind.GENERAL);
  }

  private boolean submit(Runnable task, TaskKind kind) {
    long session = sessionVersion;
    if (closed) return false;
    // Reserve room for a death and its confirmation behind queued render work.
    if (tasks.incrementAndGet() > (kind == TaskKind.DEATH ? 264 : 256)) {
      tasks.decrementAndGet();
      return false;
    }
    try {
      worker.execute(() -> {
        try {
          if (!closed && session == sessionVersion && session == clearedSession) task.run();
        } catch (OutOfMemoryError exhausted) {
          if (kind != TaskKind.GENERAL) {
            recorder.reset();
            pkRecorders.clear();
          }
          releaseAfterExhaustion();
        } catch (RuntimeException e) {
          LOG.warn("Could not process HCW replay event", e);
        } finally {
          tasks.decrementAndGet();
        }
      });
      return true;
    } catch (RejectedExecutionException closedWorker) {
      tasks.decrementAndGet();
      return false;
    }
  }

  private void finish(long now, long version) {
    if (version != modeVersion) return;
    ReplayClip clip = recorder.finish(now);
    if (clip != null) finishClip(clip, now, version);
    var pendingPk = pkRecorders.iterator();
    while (pendingPk.hasNext()) {
      ReplayRecorder recorder = pendingPk.next();
      ReplayClip pk = recorder.finish(now);
      if (pk != null) finishClip(pk, now, version);
      if (!recorder.recordingEvent()) pendingPk.remove();
    }
  }

  private void finishClip(ReplayClip clip, long now, long version) {
    long expiresAt = now + RecentDeaths.RETENTION_MS;
    RecentDeaths.Death entry = null;
    FavoriteReplays store = favorites;
    boolean save = store != null && (clip.isOwnDeath() || (viewerOnly() && clip.isOwnRecording()));
    try {
      byte[] data = ReplayCodec.encode(clip);
      entry = new RecentDeaths.Death(UUID.randomUUID(), clip, data, System.currentTimeMillis(), expiresAt, true, save);
      if (save && automaticSharing() && version == modeVersion) entry.delivery = RecentDeaths.Delivery.SENDING;
      if (reportSize || (!clip.test && !clip.normalWorld)) recent.remember(entry);
      LOG.debug("HCW replay captured in {} event bytes", data.length);
      if (clip.localMotion && !clip.arena.frames.isEmpty()) {
        long floor = clip.arena.frames.stream().filter(frame -> !frame.snapshot.floor.isEmpty()).count();
        long tornadoes = clip.arena.frames.stream().filter(frame -> !frame.snapshot.tornadoes.isEmpty()).count();
        long impacts = clip.arena.frames.stream().filter(frame -> !frame.snapshot.impacts.isEmpty()).count();
        long objects = clip.arena.frames.stream().filter(frame -> !frame.snapshot.props.isEmpty()).count();
        LOG.info("Local arena replay: floor={}, tornado={}, impact={}, object={} snapshots",
            floor, tornadoes, impacts, objects);
      }
      if (reportSize) listener.notice(String.format(Locale.ROOT,
          "HCW Kill Cam replay: %,d bytes (%.2f kB).", data.length, data.length / 1000.0));
    } catch (IOException e) {
      // Playback still works for a scene that is too large for the compact history.
      LOG.debug("HCW replay could not be cached", e);
      if (reportSize) listener.notice("HCW Kill Cam could not measure this replay: " + e.getMessage());
    }
    if (save) {
      try {
        if (entry == null) throw new IOException("Replay too large for local storage");
        listener.ownDeathSaved(store.save(entry));
      } catch (IOException | java.io.UncheckedIOException e) {
        LOG.debug("Could not save own HCW replay", e);
        listener.notice(entry == null ? "HCW Kill Cam could not save this replay."
            : "HCW Kill Cam could not save this replay permanently. Try the star in Death replays.");
      }
    }
    // Local retention is independent of permission to upload and of the relay response.
    publish(clip, entry, version);
    if (entry != null) enqueue(entry, now);
    else if (automaticEnabled && !automaticPaused && !lowOnMemory() && scene == null && pending.isEmpty())
      pending.addLast(new PendingReplay(clip, null, expiresAt, false));
  }

  boolean canShare(FavoriteReplays.Entry entry) {
    return activeShare == null && currentOwner(entry);
  }

  private boolean currentOwner(FavoriteReplays.Entry entry) {
    if (!entry.shareable() || closed || favorites == null || relay == null
        || sessionVersion != clearedSession || clientRevision <= 0
        || !RecentDeaths.playerKey(entry.ownerName).equals(localPlayerName)) return false;
    RecentDeaths.Death live = recent.get(entry.id, KillCamRuntime.now());
    return live == null || live.delivery == RecentDeaths.Delivery.PRIVATE || live.delivery == RecentDeaths.Delivery.FAILED;
  }

  boolean sharing(UUID id) {
    SavedShare share = activeShare;
    return share != null && share.entry.id.equals(id);
  }

  synchronized SavedShare offerShare(FavoriteReplays.Entry entry) {
    return canShare(entry) ? new SavedShare(entry) : null;
  }

  // Created before the modal dialog opens. Consent cannot cross a mode switch or logout.
  final class SavedShare {
    private final FavoriteReplays.Entry entry;
    private final FavoriteReplays store = favorites;
    final boolean sharingEnabled = sending;
    private final long version = modeVersion, session = sessionVersion;
    private boolean answered;
    private ReplayUpload upload;

    private SavedShare(FavoriteReplays.Entry entry) { this.entry = entry; }

    private boolean valid() {
      return version == modeVersion && session == sessionVersion && currentOwner(entry);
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
      listener.notice("HCW Kill Cam is busy. Please try Share again.");
    }

    private void prepare() {
      boolean started = false;
      try {
        ReplayRelay transport = relay;
        if (transport == null || !valid() || !canPlay()) return;
        ReplayClip clip;
        try {
          clip = store.openForSharing(entry);
        } catch (IOException | java.io.UncheckedIOException e) {
          LOG.debug("Could not read the selected HCW replay", e);
          listener.notice("Could not open this saved replay. Nothing was uploaded.");
          return;
        }
        // An older recording may include a bank estimate from a different sharing mode.
        if (!sharingEnabled || entry.pk) clip.bank = null;
        upload = ReplayUpload.prepare(clip, version, session, transport.capabilities(), entry.id);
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
        if (activeShare == this) activeShare = null;
      }
    }
  }

  private void finishSavedShare(ReplayUpload upload, boolean accepted) {
    SavedShare share = activeShare;
    if (share != null && share.upload == upload) completeSavedShare(share, accepted);
  }

  private void completeSavedShare(SavedShare share, boolean accepted) {
    if (share != activeShare) return;
    RecentDeaths.Delivery status = accepted ? RecentDeaths.Delivery.SENT : RecentDeaths.Delivery.FAILED;
    RecentDeaths.Death recentEntry = recent.get(share.entry.id, KillCamRuntime.now());
    if (recentEntry != null) recentEntry.delivery = status;
    try {
      FavoriteReplays.Entry saved = share.store.updateOwnDelivery(share.entry, status);
      if (saved != null) {
        listener.ownDeathSaved(saved);
        if (!accepted) listener.notice(UPLOAD_FAILED);
      }
    } catch (IOException | java.io.UncheckedIOException e) {
      LOG.debug("Could not persist viewer upload status", e);
      listener.notice(accepted ? "Shared, but the saved replay status could not be updated."
          : "Upload failed. Your saved replay is still local.");
    } finally {
      share.release();
    }
  }

  private void publish(ReplayClip clip, RecentDeaths.Death entry, long version) {
    ReplayRelay transport = relay;
    long session = clearedSession;
    if (closed || version != modeVersion || transport == null || !sending || session != sessionVersion
        || !ReplayCodec.eligibleForRelay(clip)) return;
    try {
      ReplayUpload upload = ReplayUpload.prepare(clip, version, session, transport.capabilities(),
          entry == null ? UUID.randomUUID() : entry.id);
      if (entry != null) entry.upload = upload;
      startUpload(upload, entry);
    } catch (IOException e) {
      if (entry != null) setDelivery(entry, RecentDeaths.Delivery.FAILED);
      LOG.debug("HCW replay could not be encoded for sharing", e);
    }
  }

  private static final String UPLOAD_FAILED =
      "HCW Kill Cam upload failed. Your replay is saved locally. Open Death replays and select Try again.";

  private void setDelivery(RecentDeaths.Death entry, RecentDeaths.Delivery state) {
    if (entry.delivery == state) return;
    entry.delivery = state;
    FavoriteReplays store = favorites;
    if (entry.ownTotal < 0 || store == null) {
      listener.deliveryChanged(entry);
      return;
    }
    try {
      FavoriteReplays.Entry saved = store.updateDelivery(entry);
      if (saved != null) {
        listener.ownDeathSaved(saved);
        if (state == RecentDeaths.Delivery.FAILED) listener.notice(UPLOAD_FAILED);
      }
    } catch (IOException | java.io.UncheckedIOException e) {
      LOG.debug("Could not update saved replay status", e);
      listener.notice("HCW Kill Cam could not update the upload status on this device.");
    }
  }

  private boolean current(ReplayUpload upload) {
    SavedShare share = activeShare;
    return upload != null && !closed && relay != null && upload.mode == modeVersion
        && upload.session == sessionVersion && sessionVersion == clearedSession
        && (sending || share != null && share.upload == upload);
  }

  boolean canRetry(RecentDeaths.Death entry) {
    return sending && entry.delivery == RecentDeaths.Delivery.FAILED && current(entry.upload)
        && entry.expiresAt > KillCamRuntime.now();
  }

  void retry(UUID id) {
    submit(() -> {
      RecentDeaths.Death entry = recent.get(id, KillCamRuntime.now());
      if (entry != null && canRetry(entry)) startUpload(entry.upload, entry);
    });
  }

  private void startUpload(ReplayUpload upload, RecentDeaths.Death entry) {
    upload.begin(clock.getAsLong());
    if (entry != null) setDelivery(entry, RecentDeaths.Delivery.SENDING);
    advanceUpload(upload, entry);
  }

  private void advanceUpload(ReplayUpload upload, RecentDeaths.Death entry) {
    ReplayRelay transport = relay;
    if (transport == null || !current(upload)) return;
    applyUpload(upload, entry, upload.next(transport.capabilities(), clock.getAsLong()));
  }

  private void applyUpload(ReplayUpload upload, RecentDeaths.Death entry, ReplayUpload.Action action) {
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
        if (entry != null) {
          if (action != ReplayUpload.Action.FAILED) entry.upload = null;
          setDelivery(entry, action == ReplayUpload.Action.SENT
              ? RecentDeaths.Delivery.SENT : RecentDeaths.Delivery.FAILED);
        }
        break;
    }
  }

  // Serialize the final permission check and POST with mode changes and logout.
  private synchronized void send(ReplayUpload upload, RecentDeaths.Death entry) {
    if (!current(upload) || entry != null && (entry.upload != upload || entry.expiresAt <= KillCamRuntime.now())) return;
    if (!upload.publish(relay, status -> {
      try {
        worker.execute(() -> {
          if (current(upload) && (entry == null || entry.upload == upload))
            applyUpload(upload, entry, upload.response(status));
        });
      } catch (RejectedExecutionException stopped) {
        // Shutdown revoked this session.
      }
    })) {
      if (entry != null) setDelivery(entry, RecentDeaths.Delivery.FAILED);
      else finishSavedShare(upload, false);
    }
  }

  private void receive(ReplayRelay.Event event) {
    if (event.death != null) {
      showVerified(announcements.announce(event.death, event.messageTime, event.time));
      return;
    }
    try {
      ReplayClip clip = ReplayCodec.decode(event.data);
      if ((clientRevision >= 0 && clip.revision != clientRevision) || !ReplayCodec.validRelayPayload(clip)) return;
      clip.fromRelay = true;
      RecentDeaths.Death entry = new RecentDeaths.Death(UUID.randomUUID(), clip, event.data,
          event.receivedAt, event.time + RecentDeaths.RETENTION_MS, false);
      if (!entry.pk) recent.remember(entry);
      showVerified(announcements.receive(entry.displayName, entry.pk ? clip.name : null, event.time, entry));
    } catch (IOException e) {
      LOG.debug("Discarded invalid HCW relay replay", e);
    }
  }

  private void showVerified(ReplayAnnouncements.Match<RecentDeaths.Death> match) {
    if (match == null) return;
    RecentDeaths.Death entry = match.replay;
    if (entry.pk) recent.remember(entry);
    long version = modeVersion, session = clearedSession, automatic = autoVersion;
    listener.acceptsDeath(match.death).whenComplete((passes, failure) -> {
      if (failure != null || !Boolean.TRUE.equals(passes)) return;
      submit(() -> {
        if (version != modeVersion || session != sessionVersion) return;
        entry.visible = true;
        if (automatic == autoVersion) enqueue(entry, entry.expiresAt - RecentDeaths.RETENTION_MS);
      });
    });
  }

  private void enqueue(RecentDeaths.Death entry, long queuedSince) {
    if (!automaticEnabled) return;
    if (pending.size() >= MAX_PENDING) pending.removeFirst();
    pending.addLast(new PendingReplay(null, entry, queuedSince + QUEUE_RETENTION_MS, false));
  }

  private void tick() {
    if (closed || sessionVersion != clearedSession) return;
    try {
      long now = KillCamRuntime.now();
      ReplayRelay transport = relay;
      if (transport != null && clientRevision != 0) transport.poll(now);
      if (now >= nextExpirySweep) {
        recent.expire(now);
        nextExpirySweep = now + 1000;
      }
      if (scene != null && raster.get() == null) {
        releaseAfterExhaustion();
        return;
      }
      if (lowOnMemory()) {
        boolean playing = scene != null;
        if (playing) {
          retainPreparingReplay();
          end();
          listener.notice(LOW_MEMORY_NOTICE);
        }
        return;
      }
      ReplayRelay.Event event = transport == null || clientRevision == 0 ? null : transport.nextEvent();
      if (event != null) receive(event);
      else announcements.expire(now);
      if (scene != null && sceneExpiresAt <= now) end();
      pending.removeIf(replay -> replay.expiresAt <= now);
      if (manualPending != null && manualPending.expiresAt <= now) manualPending = null;
      if (retryPending != null && retryPending.expiresAt <= now) retryPending = null;
      PendingReplay ready = manualPending;
      if (ready == null && automaticEnabled && !automaticPaused)
        ready = retryPending != null ? retryPending : pending.peekFirst();
      if (playback != null && playback.finished && ready != null) end();
      if (scene == null && ready != null) {
        if (ready.manual) manualPending = null;
        else if (ready == retryPending) retryPending = null;
        else pending.removeFirst();
        preparingReplay = ready;
        ReplayClip clip;
        try {
          clip = ready.entry == null ? ready.directClip : ReplayCodec.decode(ready.entry.data);
          if (ready.entry != null) {
            clip.stats = ready.entry.stats;
            clip.fromRelay = ready.entry.fromRelay;
          }
        } catch (IOException invalid) {
          preparingReplay = null;
          LOG.debug("Could not open queued HCW replay", invalid);
          return;
        }
        ReplayScene next = new ReplayScene(clip);
        ReplayRaster buffers = new ReplayRaster();
        buffers.frame();
        raster = new SoftReference<>(buffers);
        scene = next;
        sceneExpiresAt = ready.expiresAt;
        automaticScene = !ready.manual;
        sceneId++;
        preparing = now;
        listener.loadAssets(new Assets(next), next.assets(), next.clip);
      }
      if (scene == null) return;
      if (playback == null && now - preparing > 25000) startPlaying(now);
      if (playback == null) return;
      boolean wasPlaying = playback.playing;
      playback.advance(now);
      if (playback.expired(now)) {
        LOG.debug("Replay closed after reaching {} ms", playback.duration);
        end();
      } else if (wasPlaying || dirty) {
        dirty = false;
        ReplayRaster buffers = raster.get();
        if (buffers == null) {
          releaseAfterExhaustion();
          return;
        }
        listener.frame(scene.render(buffers, sceneId, playback.time(now), playback));
        if (preparingReplay != null) {
          preparingReplay = null;
          if (automaticScene && !scene.clip.test) listener.death();
        }
      }
    } catch (OutOfMemoryError exhausted) {
      releaseAfterExhaustion();
    } catch (RuntimeException e) {
      LOG.warn("Could not display HCW replay", e);
      end();
    }
  }

  private synchronized void startPlaying(long now) {
    if (playback != null) return;
    if (closed || sessionVersion != clearedSession || (automaticScene && !automaticEnabled)) {
      end();
      return;
    }
    if (raster.get() == null) {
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
    listener.open(sceneId, scene.clip, cached);
  }

  private void retainPreparingReplay() {
    if (preparingReplay == null || ++preparingReplay.attempts > 2) return;
    // An oversized local replay may only have its in-memory clip. The same retry cap applies.
    if (preparingReplay.manual) manualPending = preparingReplay;
    else if (automaticEnabled) retryPending = preparingReplay;
  }

  private void end() {
    preparingReplay = null;
    playback = null;
    scene = null;
    if (raster != null) raster.clear();
    raster = null;
    listener.end();
  }

  private void releaseAfterExhaustion() {
    allocationFailed();
    retainPreparingReplay();
    end();
    listener.notice(LOW_MEMORY_NOTICE);
  }

  @Override public synchronized void close() {
    closed = true;
    activeShare = null;
    localPlayerName = null;
    if (relay != null) relay.close();
    recent.close();
    worker.shutdownNow();
  }

  final class Assets {
    private final ReplayScene target;
    private final ReplayMesh.FaceCache faces = new ReplayMesh.FaceCache();
    // Animation frames normally share the same packed length. Recycle only fully consumed
    // buffers from this scene and keep at most 512 KiB outside the in-flight queue.
    private final ByteBuffer[] spareModels = new ByteBuffer[4];
    private int nextSpare;
    private long assetBytes, queuedBytes;
    private final SoftReference<ReplayRaster> buffers = raster;
    private long assetLimit = ASSET_BUDGET;
    private int queuedAssets;

    Assets(ReplayScene target) { this.target = target; }

    boolean active() { return !closed && scene == target && buffers.get() != null; }

    boolean canLoad() { return active() && !lowOnMemory(); }

    // Terrain warms first. Leave room for actor poses and projectiles on dense maps.
    void loadingTerrain(boolean loading) {
      assetLimit = loading ? TERRAIN_BUDGET : ASSET_BUDGET;
    }

    void exhausted() {
      if (scene != target) return;
      allocationFailed();
      buffers.clear();
    }

    private boolean accept(Runnable task) {
      if (!active()) return true;
      return submit(() -> {
        if (active()) task.run();
      });
    }

    private synchronized AssetAdmission reserve(long bytes) {
      if (!canLoad()) return AssetAdmission.SKIP;
      if (bytes > assetLimit - assetBytes) {
        // Pending models may still release part of their reservation when duplicate faces are shared.
        return queuedAssets == 0 ? AssetAdmission.SKIP : AssetAdmission.RETRY;
      }
      // A single large model may pass when idle. Otherwise let the worker drain first.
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
      return accept(() -> {
        target.brightness = brightness;
        startPlaying(KillCamRuntime.now());
      });
    }

    boolean land(ReplayLand.Terrain map) {
      long bytes = 576L * map.heights.length + 96L * map.props.size();
      return asset(bytes, () -> target.ground[map.index] = new ReplayGround(map, target.clip.location(map.index)));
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
      return asset(ReplayMesh.Texture.estimatedBytes(side), () -> target.textures.put(id, new ReplayMesh.Texture(side, pixels)));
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
      // Exact packed size avoids resizing the buffer and copying it again on the game thread.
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
      int[] ta = model.getTexIndices1(), tb = model.getTexIndices2(), tc = model.getTexIndices3();
      for (int i = 0; i < f; i++) {
        payload.putInt(a[i]);
        payload.putInt(b[i]);
        payload.putInt(c[i]);
        payload.putInt(p[i]);
        payload.putInt(q[i]);
        payload.putInt(r[i]);
        int material = tex == null || tex[i] == -1 ? 0 : (tex[i] & 65535) + 1;
        payload.putInt((alpha == null ? 0 : alpha[i] & 255) | (material << 8));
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
