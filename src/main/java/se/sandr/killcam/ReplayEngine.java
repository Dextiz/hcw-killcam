package se.sandr.killcam;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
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
  private static final Runtime JVM = Runtime.getRuntime();
  private static final long PLAYBACK_HEADROOM = Math.min(32 * MIB, JVM.maxMemory() / 16);
  private static final long ASSET_HEADROOM = Math.min(64 * MIB, JVM.maxMemory() / 8);
  private static final long ASSET_BUDGET = Math.min(128 * MIB, JVM.maxMemory() / 6);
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
  private final ReplayRaster raster = new ReplayRaster();
  private final RecentDeaths recent = new RecentDeaths();
  private final Deque<PendingReplay> pending = new ArrayDeque<>();
  private final ReplayAnnouncements<RecentDeaths.Death> announcements = new ReplayAnnouncements<>();
  private final Listener listener;
  private final boolean reportSize;
  private final BooleanSupplier lowMemory;
  private long lastObservation = Long.MIN_VALUE; // Only accessed on the client thread.
  private volatile ReplayRelay relay;
  private volatile boolean recording = true;
  private volatile boolean automaticEnabled;
  private volatile boolean automaticPaused;
  private boolean sending;
  private volatile long modeVersion;
  private volatile long sessionVersion, clearedSession;
  private volatile int clientRevision = -1;
  private PendingReplay preparingReplay;
  private long retryAssetsAt;
  private volatile boolean closed;
  private volatile ReplayScene scene;
  private ReplayPlayback playback;
  private int sceneId;
  private long preparing, sceneExpiresAt, nextExpirySweep;
  private boolean dirty;
  private boolean automaticScene;
  private ReplayDemo nextDemo = ReplayDemo.first();

  private static final class PendingReplay {
    final ReplayClip manualClip;
    final RecentDeaths.Death entry;
    final long expiresAt;
    final boolean manual;
    final CompletableFuture<Boolean> allowed;

    PendingReplay(ReplayClip manualClip, RecentDeaths.Death entry, long expiresAt, boolean manual, CompletableFuture<Boolean> allowed) {
      this.manualClip = manualClip;
      this.entry = entry;
      this.expiresAt = expiresAt;
      this.manual = manual;
      this.allowed = allowed;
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
    default CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death) {
      return CompletableFuture.completedFuture(true);
    }
  }

  private static long availableHeap() {
    return JVM.maxMemory() - (JVM.totalMemory() - JVM.freeMemory());
  }

  ReplayEngine(Listener listener) {
    this(listener, false);
  }

  ReplayEngine(Listener listener, boolean reportSize) {
    this(listener, reportSize, () -> availableHeap() < PLAYBACK_HEADROOM);
  }

  ReplayEngine(Listener listener, boolean reportSize, BooleanSupplier lowMemory) {
    this.listener = listener;
    this.reportSize = reportSize;
    this.lowMemory = lowMemory;
    worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    worker.scheduleWithFixedDelay(this::tick, 0, 20, TimeUnit.MILLISECONDS);
  }

  synchronized void setRelayMode(OkHttpClient http, HttpUrl endpoint, boolean send, boolean record) {
    if (closed) return;
    long version = modeVersion + 1;
    ReplayRelay previous = relay;
    relay = null;
    if (previous != null) previous.close();
    sending = send;
    recording = record;
    try {
      worker.execute(() -> {
        recorder.reset();
        pkRecorders.clear();
        pending.clear();
        announcements.clear();
      });
    } catch (RejectedExecutionException stopped) {
      return;
    }
    modeVersion = version;
    if (endpoint != null) {
      relay = new ReplayRelay(http, endpoint);
    }
  }

  void setAutomaticPaused(boolean paused) { automaticPaused = paused; }

  synchronized void setAutomaticEnabled(boolean enabled) {
    if (closed || automaticEnabled == enabled) return;
    automaticEnabled = enabled;
    if (!enabled) {
      worker.execute(() -> {
        pending.removeIf(replay -> !replay.manual);
        if (scene != null && automaticScene && playback == null) end();
      });
    }
  }

  ReplayArchiveClient archive() {
    ReplayRelay transport = relay;
    return transport == null || closed ? null : transport.archive;
  }

  long session() { return sessionVersion; }

  void setClientRevision(int revision) { clientRevision = revision; }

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
      if (death.expiresAt > KillCamRuntime.now()) playAgain(death, revision);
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
      clip.stats = death.stats;
      clip.revision = revision;
      prioritize(clip, Math.min(death.expiresAt, KillCamRuntime.now() + RecentDeaths.RETENTION_MS));
    } catch (IOException e) {
      LOG.debug("Could not replay the selected HCW death", e);
    }
  }

  private boolean canPlay() {
    if (lowMemory.getAsBoolean()) {
      listener.notice(LOW_MEMORY_NOTICE);
      return false;
    }
    return true;
  }

  private void prioritize(ReplayClip clip, long expiresAt) {
    if (!canPlay()) return;
    if (scene != null) end();
    pending.removeIf(replay -> replay.manual);
    if (pending.size() >= MAX_PENDING) pending.removeLast();
    pending.addFirst(new PendingReplay(clip, null, expiresAt, true, CompletableFuture.completedFuture(true)));
  }

  boolean observe(long now, KillCamRuntime.Sample sample) {
    return observe(now, sample, null);
  }

  boolean lowOnMemory() { return lowMemory.getAsBoolean(); }

  // Keep the rolling timeline at roughly game-tick resolution under pressure.
  boolean captureDue(long now, boolean marker) {
    return recording && (marker || !lowOnMemory() || lastObservation == Long.MIN_VALUE
        || now < lastObservation || now - lastObservation >= 500);
  }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim) {
    long version = modeVersion;
    boolean marker = sample.death || sample.test || pkVictim != null;
    if (!captureDue(now, marker)) return false;
    boolean accepted = submit(() -> {
      if (version != modeVersion || !recording) return;
      for (ReplayRecorder pk : pkRecorders) pk.sample(now, sample);
      if (pkVictim != null && sending && pkRecorders.size() < MAX_PK_RECORDINGS) {
        ReplayRecorder pk = recorder.forkForPk(now, sample, pkVictim);
        if (pk != null) pkRecorders.add(pk);
      }
      boolean marked = recorder.sample(now, sample);
      if (sample.test && reportSize) {
        listener.notice(marked ? "HCW Kill Cam test marked. Keep fighting for 7 seconds."
            : "HCW Kill Cam test unavailable. Allow 7 seconds of gameplay or let the current recording finish.");
      }
      finish(now, version);
    }, marker ? TaskKind.DEATH : TaskKind.CAPTURE);
    if (accepted) lastObservation = now;
    return accepted;
  }

  void pulse(long now) {
    long version = modeVersion;
    if (recording) submit(() -> finish(now, version), TaskKind.CAPTURE);
  }

  boolean confirm(long now, long death) {
    long version = modeVersion;
    if (!recording) return false;
    return submit(() -> {
      if (version != modeVersion || !recording) return;
      recorder.confirm(now, death);
      finish(now, version);
    }, TaskKind.DEATH);
  }

  void leave(long now) {
    long version = modeVersion;
    if (!recording) return;
    submit(() -> {
      if (version != modeVersion || !recording) return;
      recorder.leave(now);
      for (ReplayRecorder pk : pkRecorders) pk.leave(now);
      finish(now, version);
    }, TaskKind.CAPTURE);
  }

  synchronized void clear() {
    if (closed) return;
    long version = ++sessionVersion;
    if (relay != null) relay.resetSubscription();
    lastObservation = Long.MIN_VALUE;
    // Logout must run even when ordinary work admission is saturated.
    worker.execute(() -> {
      recorder.reset();
      pkRecorders.clear();
      recent.clear();
      retryAssetsAt = 0;
      pending.clear();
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
    ReplayRelay transport = relay;
    if (transport == null || clientRevision == 0) return;
    String line = DeathBroadcast.announcement(event);
    DeathBroadcast.Death death = line == null ? null : DeathBroadcast.parse(line);
    if (death == null) return;
    int timestamp = event.getTimestamp();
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
    if (version != modeVersion || !recording) return;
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
    try {
      byte[] data = ReplayCodec.encode(clip);
      entry = new RecentDeaths.Death(UUID.randomUUID(), clip, data, System.currentTimeMillis(), expiresAt, true);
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
    publish(clip, version, 0);
    if (entry != null) enqueue(entry, now, CompletableFuture.completedFuture(true));
    else if (automaticEnabled && !automaticPaused && !lowOnMemory() && scene == null && pending.isEmpty())
      pending.addLast(new PendingReplay(clip, null, expiresAt, false, CompletableFuture.completedFuture(true)));
  }

  private synchronized void publish(ReplayClip clip, long version, int retryBudget) {
    if (closed || version != modeVersion || relay == null || !sending || !ReplayCodec.eligibleForRelay(clip)) return;
    long session = clearedSession;
    if (session != sessionVersion || clip.pkVictim != null && !relay.supportsPk()) return;
    try {
      int budget = retryBudget > 0 ? Math.min(relay.payloadLimit(), retryBudget) : relay.payloadLimit();
      byte[] data = ReplayCodec.encodeForRelay(clip, relay.supportsPvp(), budget);
      if (!relay.publish(data, clip.archiveTotalLevel, status -> {
        if (status >= 200 && status < 300) {
          LOG.debug("HCW replay uploaded: {} event bytes", data.length);
        } else if (status == 413 && retryBudget == 0 && data.length > 2) {
          int smallerBudget = data.length > ReplayCodec.LEGACY_RELAY_LIMIT
              ? ReplayCodec.LEGACY_RELAY_LIMIT : data.length / 2;
          LOG.debug("HCW relay rejected {} event bytes as too large, retrying at up to {} bytes",
              data.length, smallerBudget);
          submit(() -> {
            if (session == sessionVersion) publish(clip, version, smallerBudget);
          });
        } else {
          LOG.debug("HCW replay upload was rejected or failed (status {})", status);
        }
      })) LOG.debug("HCW replay upload is busy");
    } catch (IOException e) {
      LOG.debug("HCW replay could not be encoded for sharing", e);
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
    CompletableFuture<Boolean> allowed = listener.acceptsDeath(match.death).handle((passes, failure) -> {
      boolean show = failure == null && Boolean.TRUE.equals(passes);
      if (show) entry.visible = true;
      return show;
    });
    enqueue(entry, entry.expiresAt - RecentDeaths.RETENTION_MS, allowed);
  }

  private void enqueue(RecentDeaths.Death entry, long queuedSince, CompletableFuture<Boolean> allowed) {
    if (!automaticEnabled) return;
    if (pending.size() >= MAX_PENDING) pending.removeFirst();
    pending.addLast(new PendingReplay(null, entry, queuedSince + QUEUE_RETENTION_MS, false, allowed));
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
      if ((scene != null && scene.exhausted) || lowOnMemory()) {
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
      pending.removeIf(replay -> replay.expiresAt <= now || Boolean.FALSE.equals(replay.allowed.getNow(null)));
      PendingReplay ready = pending.peekFirst();
      if (ready != null && (!ready.allowed.isDone() || (!ready.manual
          && (automaticPaused || !automaticEnabled || now < retryAssetsAt || availableHeap() < ASSET_HEADROOM)))) ready = null;
      if (playback != null && playback.finished && ready != null) end();
      if (scene == null && ready != null) {
        pending.removeFirst();
        ReplayClip clip;
        try {
          clip = ready.entry == null ? ready.manualClip : ReplayCodec.decode(ready.entry.data);
          if (ready.entry != null) clip.stats = ready.entry.stats;
        } catch (IOException invalid) {
          LOG.debug("Could not open queued HCW replay", invalid);
          return;
        }
        preparingReplay = ready;
        ReplayScene next = new ReplayScene(clip);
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
        listener.frame(scene.render(raster, sceneId, playback.time(now), playback));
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
    boolean low = lowOnMemory();
    if (low || !scene.hasPlayerModel()) {
      boolean pressure = low || scene.memoryLimited || availableHeap() < ASSET_HEADROOM;
      if (pressure) retainPreparingReplay();
      String message = pressure
          ? LOW_MEMORY_NOTICE : "The player model is unavailable. Try playing this replay again shortly.";
      end();
      listener.notice(message);
      return;
    }
    preparingReplay = null;
    scene.prepareFlights();
    boolean cached = scene.cached();
    LOG.debug("Viewer opened: cache_3d={}, meshes={}, textures={}, maps={}, sprites={}, hitsplat_styles={}, projectile_poses={}",
        cached, scene.meshes.size(), scene.textures.size(), scene.ground.length, scene.sprites.size(),
        scene.hitsplats.size(), scene.meshes.keySet().stream().filter(key -> key < 0).count());
    playback = new ReplayPlayback(scene.clip, now);
    dirty = true;
    listener.open(sceneId, scene.clip, cached);
    if (automaticScene && !scene.clip.test) listener.death();
  }

  private void retainPreparingReplay() {
    if (preparingReplay != null && preparingReplay.entry != null && pending.size() < MAX_PENDING) {
      pending.addFirst(preparingReplay);
      retryAssetsAt = KillCamRuntime.now() + 2000;
    }
  }

  private void end() {
    preparingReplay = null;
    playback = null;
    scene = null;
    Arrays.fill(raster.rgb, 0);
    raster.release();
    listener.end();
  }

  private void releaseAfterExhaustion() {
    retainPreparingReplay();
    end();
    listener.notice(LOW_MEMORY_NOTICE);
  }

  @Override public synchronized void close() {
    closed = true;
    if (relay != null) relay.close();
    recent.close();
    worker.shutdownNow();
  }

  final class Assets {
    private final ReplayScene target;
    private final ReplayMesh.FaceCache faces = new ReplayMesh.FaceCache();
    private long assetBytes;
    private int queuedAssets;

    Assets(ReplayScene target) { this.target = target; }

    boolean active() { return !closed && scene == target && !target.exhausted; }

    boolean canLoad() {
      if (!active()) return false;
      if (!lowOnMemory() && availableHeap() >= ASSET_HEADROOM) return true;
      target.memoryLimited = true;
      return false;
    }

    void exhausted() { target.exhausted = true; }

    private boolean accept(Runnable task) {
      if (!active()) return true;
      return submit(() -> {
        if (active()) task.run();
      });
    }

    private synchronized AssetAdmission reserve(long bytes) {
      if (!canLoad()) return AssetAdmission.SKIP;
      if (bytes > ASSET_BUDGET - assetBytes) {
        // Pending models may still release part of their reservation when duplicate faces are shared.
        return queuedAssets == 0 ? AssetAdmission.SKIP : AssetAdmission.RETRY;
      }
      assetBytes += bytes;
      queuedAssets++;
      return AssetAdmission.LOAD;
    }

    private boolean submitReserved(long bytes, Runnable task) {
      if (accept(() -> {
        try {
          task.run();
        } finally {
          settle(0);
        }
      })) return true;
      settle(bytes);
      return false;
    }

    private synchronized void settle(long refunded) {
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
      return asset(64L + pixels.length * 4L, () -> target.textures.put(id, new ReplayMesh.Texture(side, pixels)));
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
      ByteArrayOutputStream bytes = new ByteArrayOutputStream(8 + n * 12 + f * 28);
      try {
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(n);
        out.writeInt(f);
        float[] x = model.getVerticesX(), y = model.getVerticesY(), z = model.getVerticesZ();
        float factorXZ = scaleXZ / 128f, factorY = scaleY / 128f;
        double radians = Math.toRadians(rotationDegrees);
        float sin = (float) Math.sin(radians), cos = (float) Math.cos(radians);
        for (int i = 0; i < n; i++) {
          out.writeFloat((x[i] * cos + z[i] * sin) * factorXZ);
          out.writeFloat(y[i] * factorY);
          out.writeFloat((z[i] * cos - x[i] * sin) * factorXZ);
        }
        int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
        int[] p = model.getFaceColors1(), q = model.getFaceColors2(), r = model.getFaceColors3();
        byte[] alpha = model.getFaceTransparencies(), mapping = model.getTextureFaces();
        int[] ta = model.getTexIndices1(), tb = model.getTexIndices2(), tc = model.getTexIndices3();
        for (int i = 0; i < f; i++) {
          out.writeInt(a[i]);
          out.writeInt(b[i]);
          out.writeInt(c[i]);
          out.writeInt(p[i]);
          out.writeInt(q[i]);
          out.writeInt(r[i]);
          int material = tex == null || tex[i] == -1 ? 0 : (tex[i] & 65535) + 1;
          out.writeInt((alpha == null ? 0 : alpha[i] & 255) | (material << 8));
          if (material == 0) continue;
          int t = mapping == null || mapping[i] == -1 ? -1 : mapping[i] & 255;
          boolean mapped = t >= 0 && ta != null && tb != null && tc != null
              && t < ta.length && t < tb.length && t < tc.length;
          out.writeInt(mapped ? ta[t] : a[i]);
          out.writeInt(mapped ? tb[t] : b[i]);
          out.writeInt(mapped ? tc[t] : c[i]);
        }
      } catch (IOException impossible) {
        throw new IllegalStateException(impossible);
      }
      byte[] payload = bytes.toByteArray();
      return submitReserved(estimated, () -> {
        ReplayMesh mesh = new ReplayMesh(ByteBuffer.wrap(payload), faces);
        target.meshes.put(id, mesh);
        refund(mesh.sharedFaceBytes());
      });
    }
  }
}
