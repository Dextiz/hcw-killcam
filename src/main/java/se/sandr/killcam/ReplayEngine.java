package se.sandr.killcam;

import static se.sandr.killcam.KillCamRuntime.now;
import static se.sandr.killcam.RecentDeaths.RETENTION_MS;
import java.io.*;
import java.lang.ref.SoftReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.events.ChatMessage;
import okhttp3.*;
import org.slf4j.*;
import se.sandr.killcam.CaptureQueue.Kind;
import se.sandr.killcam.FavoriteReplays.Entry;
import se.sandr.killcam.KillCamConfig.Display;
import se.sandr.killcam.KillCamConfig.ReplayStyle;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;
import static java.lang.Math.*;
import static se.sandr.killcam.ReplayRaster.*;

final class ReplayEngine implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayEngine.class);
  private static final int MAX_PENDING = 64;
  private static final long QUEUE_RETENTION_MS = TimeUnit.HOURS.toMillis(3);
  private static final int MAX_PK_RECORDINGS = 8;
  private static final long MIB = 1024L * 1024, ASSET_BUDGET = 32 * MIB, MEMORY_RETRY_MS = 5000;
  static final String LOW_MEMORY_NOTICE = "RuneLite is low on memory. Try playing this replay again shortly.";
  static ThreadFactory daemon(String name) {
    return action -> {
      var thread = new Thread(action, name);
      thread.setDaemon(true);
      return thread;
    };
  }

  private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, daemon("hcw-kill-cam")) {
    @Override protected void terminated() { releaseScene(); }
  };
  private final Semaphore tasks = new Semaphore(256), finalizations = new Semaphore(32);
  private final CaptureQueue capture = new CaptureQueue();
  private final Object finalizationGate = new Object();
  private final ThreadPoolExecutor rankingWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
      new ArrayBlockingQueue<>(16), daemon("hcw-kill-cam-ranking"));
  private volatile Epoch epoch = new Epoch(0, 0, null, null, false);
  private Epoch recording;
  private final ReplayRecorder recorder = new ReplayRecorder();
  private final List<ReplayRecorder> pkRecorders = new ArrayList<>();
  private volatile RasterBuffers raster;
  private final RecentDeaths recent = new RecentDeaths();
  private final List<Screening> pending = new ArrayList<>(MAX_PENDING + 2);
  private volatile ReplayAnnouncements<Death> announcements = new ReplayAnnouncements<>();
  private final Listener listener;
  private final LongSupplier clock;
  private volatile long memoryRetryAt = Long.MIN_VALUE;
  private long lastObservation = Long.MIN_VALUE;
  private volatile String localPlayerName;
  private volatile long ownerVersion;
  private volatile Epoch.Transmission activeShare;
  private volatile boolean automaticEnabled;
  private volatile Display display = Display.CAMERA;
  private volatile Epoch active = epoch;
  private volatile int clientRevision = -1;
  private Screening showing;
  private volatile long query, autoVersion;
  private volatile boolean closed;
  private volatile ReplayScene scene;
  private volatile ReplayPair pair;
  private Death primaryEntry;
  private final AtomicReference<ArchiveLookup> archiveLookup = new AtomicReference<>();
  private long spareAssetBytes;
  private ReplayPlayback playback;
  private volatile int sceneId;
  private long nextExpirySweep;
  private boolean dirty;
  volatile IntPredicate smoothing;
  private IntPredicate displayedFilter;

  @RequiredArgsConstructor
  private final class Screening {
    final ReplayClip directClip;
    final Death entry;
    final long expiresAt;
    final boolean manual;
    int attempts;
    long started;
    boolean shown, search;

    boolean priority() { return manual || attempts > 0; }
    boolean excluded() { return !manual && entry != null && !allowed(entry); }

    void open(long now) throws IOException {
      started = now;
      search = manual;
      var clip = directClip != null ? directClip : playbackClip(entry);
      scene = new ReplayScene(clip);
      raster = new RasterBuffers(clip.pov, listener.replayWidth() >= 0);
      sceneId++;
      primaryEntry = !clip.localOnly() && clip.kind == ReplayDetails.HCW ? entry : null;
      spareAssetBytes = 0;
      load(scene, ASSET_BUDGET);
    }

    void firstFrame() {
      played(scene.clip.playedId, scene.clip);
      shown = true;
      if (!manual && automaticEnabled && !scene.clip.test) listener.death();
      findPerspective();
    }

    void retry() { if (!shown && (manual || automaticEnabled) && ++attempts <= 2) pending.add(0, this); }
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

  private boolean contributing() {
    return worldKnown && !regularWorld && clientRevision > 0 && automaticSharing();
  }

  private void updateNoticeRole() {
    var relay = epoch.relay;
    if (relay != null) {
      relay.notices(regularWorld && notices);
      relay.contributing(contributing());
    }
  }

  synchronized void forwardAnnouncement(ChatMessage event) {
    if (contributing()) epoch.relay.forwardAnnouncement(event);
  }

  synchronized void notices(boolean enabled) {
    if (notices == enabled) return;
    notices = enabled;
    if (regularWorld) announcements = new ReplayAnnouncements<>();
    if (epoch.relay != null) epoch.relay.notices(regularWorld && enabled);
  }

  void filters(int kinds,int minimum) {
    sources = kinds;
    inbox.configure(kinds,minimum);
    var r = epoch.relay;
    if (r != null) r.sources(kinds);
    prunePending();
  }

  boolean audience(Set<String> players) {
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
      pending.removeIf(Screening::excluded);
      if (showing != null && !showing.shown && showing.excluded()) end();
      if (pair != null && !eligiblePair()) removeAlternate();
      if (playback != null && primaryEntry != null && pair == null) {
        var loading = archiveLookup.get();
        if (loading != null && loading.getAsBoolean()) return;
        query++;
        showing.search = showing.manual;
        findPerspective();
      }
    }, null);
  }

  private boolean visible(Death entry) { return !entry.fromRelay || allowed(entry); }
  private boolean allowed(Death entry) { return !inbox.removed(entry.id) && inbox.allowed(entry.kind,entry.filterTotal,entry.player); }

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

  ArchiveLookup beginArchiveLookup(Death primary, ReplayArchiveClient.Entry other, BooleanSupplier current) {
    var lookup = new ArchiveLookup(primary, other, current);
    if (lookup.eligible() && current.getAsBoolean()) archiveLookup.set(lookup);
    return lookup;
  }

  private void cacheIncoming(Death entry) {
    if (!entry.fromRelay || entry.cacheQueued || !allowed(entry)) return;
    entry.cacheQueued = true;
    listener.received(entry);
  }

  private void remember(Death entry) { if (recent.remember(entry)) listener.historyChanged(); }

  private boolean notifyReady(Death entry) {
    cacheIncoming(entry);
    matchActive(entry);
    if (!inbox.offer(entry)) return false;
    Display mode = display;
    if (!automaticEnabled && (mode == Display.CAMERA || mode == Display.SOUND))
      listener.death();
    listener.newDeath(entry);
    return true;
  }

  interface Listener {
    default void moderated(String ids) {}
    void historyChanged();
    void received(Death entry);
    void newDeath(Death entry);
    ReplayStyle replayStyle();
    void announcement(HcwNotice notice);
    void loadAssets(Assets assets);
    void open(int id, ReplayClip replay, boolean cached);
    void perspective(int id, ReplayClip clip);
    void findPerspective(Death primary, BooleanSupplier current, Consumer<Death> result);
    void frame(ReplayRaster source);
    int replayWidth();
    void end();
    void death();
    void notice(String message);
    void deliveryChanged(Death entry);
    void ownDeathSaved(Entry entry);
    CompletableFuture<ReplayStats> atDeath(String name);
    CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death);
  }

  ReplayEngine(Listener listener) { this(listener, KillCamRuntime::now); }

  ReplayEngine(Listener listener, LongSupplier clock) {
    this.listener = listener;
    this.clock = clock;
    worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    worker.execute(this::pump);
  }

  synchronized void setRelayMode(OkHttpClient http, HttpUrl endpoint, boolean send, FavoriteReplays store) {
    if (closed) return;
    synchronized (finalizationGate) {
      var old = epoch;
      if (old.relay != null) old.relay.close();
      ReplayRelay client = null;
      try {
        if (endpoint != null) {
          client = new ReplayRelay(http, endpoint);
          client.sources(sources);
        }
      } finally {
        new Epoch(old.mode + 1, old.session, store, client, send).start(false);
      }
    }
  }

  synchronized void setAutomaticEnabled(boolean enabled) {
    if (closed || automaticEnabled == enabled) return;
    autoVersion++;
    automaticEnabled = enabled;
    if (!enabled) {
      worker.execute(() -> {
        pending.removeIf(p -> !p.manual);
        if (showing != null && !showing.manual && playback == null) end();
      });
    }
  }

  String uploadMode() {
    var run = epoch;
    if (closed || run.relay == null) return "Local only";
    return run.sending ? "Sharing on" : "Viewer only";
  }

  ReplayArchiveClient archive() {
    var transport = epoch.relay;
    return transport == null || closed ? null : transport.archive;
  }

  long session() { return epoch.session; }
  long account() { return ownerVersion; }
  Epoch captureEpoch() { return epoch; }

  synchronized void setClientRevision(int revision) {
    clientRevision = revision;
    if (revision == 0) localPlayerName(null);
    updateNoticeRole();
  }

  synchronized void localPlayerName(String name) {
    String key = epoch.store == null || name == null ? null : RecentDeaths.playerKey(name);
    if (Objects.equals(key, localPlayerName)) return;
    var share = activeShare;
    if (share != null && share.cancel()) activeShare = null;
    ownerVersion++;
    localPlayerName = key;
    listener.historyChanged();
  }

  boolean automaticSharing() { return epoch.sharing(); }

  boolean hasRecentDeaths() { return !closed && active.session == epoch.session && recent.available(); }

  List<Death> visibleDeaths() {
    if (active.session != epoch.session) return List.of();
    var entries = recent.visibleDeaths(now());
    entries.removeIf(entry -> !visible(entry));
    return entries;
  }

  Death findDeath(String player, long announcedAt, int revision) {
    Death entry = active.session == epoch.session ? recent.find(player, announcedAt, revision, now()) : null;
    return entry != null && visible(entry) ? entry : null;
  }

  void playRecentDeath(UUID id) {
    submit(() -> {
      var entry = recent.get(id, now());
      if (entry == null) inbox.dismiss(id);
      else if (visible(entry)) replay(entry, entry.revision);
    });
  }

  void playHistoryDeath(Death entry, int revision) {
    submit(() -> {
      if (entry.visible && entry.expiresAt > now() && visible(entry)) replay(entry, revision);
    });
  }

  void playFavorite(FavoriteReplays store, Entry entry, int revision) {
    submit(() -> open("open this saved replay", () -> {
      if (entry.fromRelay) replay(entry.replay(store), revision);
      else {
        var file = store.decode(entry, false, true, true);
        file.clip.playedId = entry.id;
        prioritize(file.clip, revision, entry.live(recent, now(), file.base), Long.MAX_VALUE);
      }
    }));
  }

  void playLatestDeath(String player, int revision) {
    submit(() -> {
      var entry = recent.latest(player, revision, now(), this::visible);
      if (entry == null) listener.notice("No recent death replay available.");
      else replay(entry, entry.revision);
    });
  }

  private void replay(Death entry, int revision) {
    if (inbox.removed(entry.id)) return;
    open(null, () -> {
      recent.applyNotice(entry, now());
      var clip = playbackClip(entry);
      clip.playedFingerprint = Arrays.hashCode(entry.data);
      prioritize(clip, revision, entry, entry.expiresAt);
    });
  }

  private interface Selection { void load() throws IOException; }

  private void open(String action, Selection selection) {
    if (!canPlay()) return;
    try {
      selection.load();
    } catch (IOException e) {
      LOG.debug("Could not open HCW replay", e);
      if (action != null) listener.notice("HC Kill Cam could not " + action + ".");
    }
  }

  private void prioritize(ReplayClip clip, int revision, Death entry, long deadline) {
    if (!canPlay()) return;
    clip.revision = revision;
    deadline = min(deadline, now() + RETENTION_MS);
    if (scene != null) end();
    pending.removeIf(p -> p.manual);
    pending.add(0, new Screening(clip, entry, deadline, true));
  }

  private ReplayClip playbackClip(Death death) throws IOException {
    var clip = ReplayCodec.decode(death.data);
    clip.playedId = death.id;
    PovTrack.attach(clip,death);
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

  private ReplayScene activeScene() { return pair != null && pair.selected ? pair.scene : scene; }

  private boolean isAlternate(ReplayScene target) {
    ReplayPair current = pair;
    return current != null && current.scene == target;
  }

  private void matchActive(Death arrival) {
    if (primaryEntry == null || playback == null || !primaryEntry.player.equals(arrival.player)) return;
    if (pair != null) {
      Death view = ReplayPair.shared(arrival);
      if (!eligiblePair() || view != null && !view.id.equals(pair.other.id)
          && ReplayPair.matches(ReplayPair.shared(primaryEntry), view)) removeAlternate();
    } else findPerspective();
  }

  private boolean eligiblePair() { return matched(ReplayPair.shared(primaryEntry), pair.other, now()); }

  private boolean available(Death entry, long time) { return entry.expiresAt > time && allowed(entry); }

  private boolean matched(Death base, Death other, long time) {
    return ReplayPair.matches(base, other) && available(base, time) && available(other, time);
  }

  private void findPerspective() {
    if (pair != null || spareAssetBytes <= 0 || lowOnMemory()) return;
    Death base = ReplayPair.shared(primaryEntry);
    recent.applyNotice(base, now());
    if (base == null || !available(base, now()) || ReplayPair.killer(base) == null) return;
    Death other = null;
    for (Death entry : visibleDeaths()) {
      Death view = ReplayPair.shared(entry);
      if (!ReplayPair.matches(base, view) || !allowed(view)) continue;
      if (other == null) query++;
      if (other != null && !other.id.equals(view.id)) return;
      other = view;
    }
    if (other != null) {
      loadAlternate(base, other);
    } else if (showing.search) {
      showing.search = false;
      long lookup = ++query;
      Epoch requestedIn = epoch;
      BooleanSupplier current = () -> requestedIn.current()
          && scene != null && pair == null && query == lookup
          && !lowOnMemory() && available(base, now());
      listener.findPerspective(base, current, candidate -> submit(() -> {
        if (current.getAsBoolean() && base == ReplayPair.shared(primaryEntry)) {
          query++;
          loadAlternate(base, candidate);
        }
      }));
    }
  }

  private void loadAlternate(Death base, Death other) {
    long time = now();
    recent.applyNotice(base, time);
    recent.applyNotice(other, time);
    if (pair != null || lowOnMemory() || !matched(base, other, time)) return;
    try {
      ReplayClip clip = playbackClip(other);
      if (!ReplayCodec.validRelayPayload(clip) || !ReplayPair.sameScene(scene.clip, clip)) return;
      clip.playedFingerprint = Arrays.hashCode(other.data);
      clip.revision = scene.clip.revision;
      clip.stats = ReplayStats.forClip(clip);
      pair = new ReplayPair(other, clip, scene);
      load(pair.scene, spareAssetBytes);
    } catch (IOException | RuntimeException | OutOfMemoryError error) {
      cameraFailed(error);
    }
  }

  private void load(ReplayScene view, long budget) { listener.loadAssets(new Assets(view, budget)); }

  private void finishAlternate(ReplayScene target) {
    if (pair.ready) return;
    if (lowOnMemory() || !target.hasPlayerModel() || !eligiblePair()) {
      removeAlternate();
      return;
    }
    raster.capacity = max(raster.capacity, capacity(target.clip.pov, raster.resolution != null));
    pair.ready = true;
    if (pair.partner(false) != null) dirty = true;
    listener.perspective(sceneId, target.clip);
  }

  private void selectPerspective(int view) {
    if (pair == null || !pair.ready) return;
    if (!eligiblePair()) {
      removeAlternate();
      return;
    }
    boolean split = view == ReplayPlayback.SPLIT_SCREEN;
    if (split && (!scene.clip.hasRealView() || !pair.scene.clip.hasRealView())) return;
    boolean next = split ? pair.selected : (view == ReplayPlayback.PK_CAM) != (scene.clip.pkVictim != null);
    if (split == pair.split && next == pair.selected) return;
    boolean in3d = playback.camera != null || !activeScene().clip.hasRealView();
    pair.split = split;
    pair.selected = next;
    long now = now();
    var other = pair.visible() ? pair.scene.clip : scene.clip;
    playback.switchRecording(scene.clip.startWith(other), scene.clip.endWith(other), now);
    var target = activeScene();
    if (!split && in3d && target.clip.hasRealView())
      playback.camera = target.camera(playback.time(now) + target.clip.playbackOffset);
    dirty = true;
  }

  private void leaveSplitFor3D() {
    if (pair != null && pair.split && playback.camera != null) {
      pair.split = false;
      if (!pair.selected) playback.range(scene.clip.availableFrom, scene.clip.availableUntil(), now());
    }
  }

  private void removeAlternate() {
    ReplayPair previous = pair;
    if (previous == null) return;
    pair = null;
    if (previous.visible()) playback.switchRecording(scene.clip, now());
    if (previous.ready) {
      dirty = true;
      listener.perspective(sceneId, null);
    }
  }

  private void cameraFailed(Throwable error) {
    if (error instanceof OutOfMemoryError) abandonCamera();
    else {
      removeAlternate();
      LOG.debug("Second replay camera unavailable", error);
    }
  }

  private void abandonCamera() {
    spareAssetBytes = 0;
    removeAlternate();
  }

  boolean lowOnMemory() { return clock.getAsLong() < memoryRetryAt; }

  void allocationFailed() { memoryRetryAt = clock.getAsLong() + MEMORY_RETRY_MS; }

  boolean captureDue(long now, boolean event) {
    return event || capture.roomForMotion() && (!lowOnMemory() || lastObservation == Long.MIN_VALUE
        || now < lastObservation || now - lastObservation >= 500);
  }

  String takeCaptureWarning() { return capture.takeWarning(); }

  void pulse(long now) {
    var run = epoch;
    run.queue(Kind.MOTION, () -> run.finish(now));
  }

  boolean confirm(long now, long death, Consumer<Boolean> acknowledgement) {
    return epoch.confirm(now, death, acknowledgement);
  }

  void leave(long now, boolean loading) {
    var run = epoch;
    run.queue(Kind.BOUNDARY, () -> {
      if (loading) recorder.loading(now);
      else recorder.leave(now);
      for (ReplayRecorder pk : pkRecorders) pk.leave(now);
      run.finish(now);
    });
  }

  private void resetOwner() {
    ownerVersion++;
    activeShare = null;
    localPlayerName = null;
  }

  synchronized void clear() {
    if (closed) return;
    synchronized (finalizationGate) {
      new Epoch(epoch.mode, epoch.session + 1, epoch.store, epoch.relay, epoch.sending).start(true);
    }
  }

  synchronized void clearAnnouncements() {
    if (closed) return;
    worldKnown = false;
    updateNoticeRole();
    if (epoch.relay != null) epoch.relay.resetSubscription();
    announcements = new ReplayAnnouncements<>();
  }

  void onBroadcast(DeathBroadcast.Death death, int timestamp, String localPlayer) {
    var run = epoch;
    if (death == null || run.relay == null || closed) return;
    long now = now();
    boolean ownDeath = localPlayer != null
        && RecentDeaths.playerKey(localPlayer).equals(RecentDeaths.playerKey(death.player));
    run.relay.announce(death, timestamp);
    if (ownDeath && death.killer != null) {
      run.queue(Kind.DEATH, () -> {
        recorder.nameKiller(now, death.player, death.killer);
        submit(() -> {
          if (run.current()) confirmOwnOpponent(death, now);
        }, null);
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
        nextPump = schedule(this::pump, 0, TimeUnit.NANOSECONDS);
    }, op == 'x' ? null : tasks);
    if (!accepted && queued != null) queued.decrementAndGet();
  }

  private boolean submit(Runnable task) { return submit(task, tasks); }

  private boolean submit(Runnable task, Semaphore slots) {
    long ticket = session();
    if (closed || slots != null && !slots.tryAcquire()) return false;
    boolean clip = slots == finalizations;
    if (schedule(() -> {
      try {
        if (!closed && ticket == session() && ticket == active.session) task.run();
      } catch (RuntimeException | OutOfMemoryError error) {
        if (clip) capture.criticalLoss(Kind.DEATH);
        if (error instanceof OutOfMemoryError) releaseAfterExhaustion();
        else LOG.warn("Could not process HCW replay event", error);
      } finally {
        if (slots != null) slots.release();
      }
    }, 0, TimeUnit.NANOSECONDS) != null) return true;
    if (slots != null) slots.release();
    return false;
  }

  @RequiredArgsConstructor
  final class Epoch {
    final long mode, session;
    final FavoriteReplays store;
    final ReplayRelay relay;
    final boolean sending;

    boolean sharing() { return sending && relay != null && current(); }

    boolean current() { return !closed && epoch == this; }

    boolean ready() { return current() && active == this; }

    void start(boolean logout) {
      epoch = this;
      resetOwner();
      if (logout) worldKnown = false;
      updateNoticeRole();
      if (logout) {
        listener.historyChanged();
        if (relay != null) {
          relay.resetSubscription();
          relay.cancelUploads();
        }
        lastObservation = Long.MIN_VALUE;
      }
      worker.execute(() -> {
        pending.clear();
        inbox.clear();
        announcements.clear();
        if (logout) recent.clear();
        else for (var entry : recent.visibleDeaths(now())) {
          entry.upload = null;
          entry.shared = null;
          if (entry.delivery == Delivery.SENDING) {
            try { delivery(entry, null, Delivery.PRIVATE); }
            catch (RuntimeException error) { LOG.warn("Could not update replay status", error); }
          }
        }
        try {
          if (logout || showing != null && !showing.manual) end();
          else if (primaryEntry != null) removeAlternate();
        } finally {
          primaryEntry = null;
          active = this;
        }
        if (logout) listener.historyChanged();
      });
      queue(Kind.BOUNDARY, () -> {});
    }

    private boolean queue(Kind kind, Runnable action) {
      if (closed) return false;
      return capture.submit(kind, () -> {
        if (!current()) return;
        if (recording != this) {
          if (recording != null && recording.store == store)
            complete(recorder.takePending("session or mode changed"), now());
          recorder.reset();
          pkRecorders.clear();
          recording = this;
        }
        try {
          action.run();
        } catch (RuntimeException | OutOfMemoryError error) {
          capture.criticalLoss(kind);
          if (error instanceof OutOfMemoryError) {
            recorder.reset();
            pkRecorders.clear();
            allocationFailed();
            submit(ReplayEngine.this::releaseAfterExhaustion, null);
          } else LOG.warn("Could not process HCW capture event", error);
        }
      });
    }

    private CompletableFuture<ReplayStats> rank(String player) {
      try {
        return CompletableFuture.supplyAsync(() -> {
          synchronized (finalizationGate) {
            return sharing() ? listener.atDeath(player) : CompletableFuture.<ReplayStats>completedFuture(null);
          }
        }, rankingWorker).thenCompose(request -> request).exceptionally(failure -> null);
      } catch (RejectedExecutionException stopped) {
        return CompletableFuture.completedFuture(null);
      }
    }

    boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim, Consumer<Boolean> acknowledgement) {
      if (!current()) return false;
      boolean marker = sample.death || pkVictim != null || sample.fallenOpponent != null;
      boolean combat = sample.crowdShot != null || sample.state.hit != null || sample.state.shot != null;
      if (!captureDue(now, marker || combat)) return false;
      var kind = marker ? Kind.DEATH : combat ? Kind.COMBAT : Kind.MOTION;
      boolean accepted = queue(kind, () -> {
        boolean marked = false;
        try {
          if (sample.death) {
            if (recorder.recordingEvent()) complete(recorder.finish(now, true), now);
            complete(recorder.takePending("new death signal"), now);
          }
          marked = append(sample.at(now), pkVictim, combat);
        } finally {
          if (acknowledgement != null) acknowledgement.accept(marked);
        }
        finish(now);
      });
      if (accepted) lastObservation = now;
      return accepted;
    }

    private boolean append(KillCamRuntime.Sample frame, String victim, boolean combat) {
      for (ReplayRecorder pk : pkRecorders) pk.sample(frame);
      if (victim != null && (sending || relay != null && store != null)
          && pkRecorders.size() < MAX_PK_RECORDINGS && pkRecorders.stream().noneMatch(pk -> pk.recordingPkOf(victim))) {
        var pk = recorder.forkForPk(frame, victim);
        if (pk != null) {
          pkRecorders.add(pk);
          if (sharing()) pk.requestRanking(this::rank);
        }
      }
      var result = recorder.append(frame);
      if (combat && result == ReplayRecorder.Recorded.CAPACITY) capture.criticalLoss(Kind.COMBAT);
      if (frame.death && !result.marked) capture.criticalLoss(Kind.DEATH);
      return result.marked;
    }

    boolean confirm(long now, long death, Consumer<Boolean> acknowledgement) {
      return queue(Kind.DEATH, () -> {
        boolean confirmed = false;
        try {
          confirmed = recorder.confirm(now, death);
          if (!confirmed) capture.criticalLoss(Kind.DEATH);
        } finally {
          if (acknowledgement != null) acknowledgement.accept(confirmed);
        }
        if (confirmed && sharing()) recorder.requestRanking(this::rank);
        finish(now);
      });
    }

    private void finish(long now) {
      if (!current()) return;
      complete(recorder.finish(now), now);
      pkRecorders.removeIf(pk -> {
        complete(pk.finish(now), now);
        return !pk.recordingEvent();
      });
    }

    private void complete(ReplayClip clip, long now) {
      if (clip == null) return;
      if (clip.incompletePov) capture.povGap();
      synchronized (finalizationGate) {
        if (current() && !submit(new Recording(clip, now), finalizations)) {
          capture.criticalLoss(Kind.DEATH);
          LOG.warn("Completed replay exceeded finalization queue capacity.");
        }
      }
    }

    @RequiredArgsConstructor
    private final class Recording implements Runnable {
      final ReplayClip clip;
      final long when;
      Death row;
      boolean camera;

      @Override public void run() {
        if (!current()) return;
        boolean persist = store != null && (clip.isOwnDeath() || !sending && relay != null && clip.isOwnRecording());
        encode(persist);
        synchronized (finalizationGate) {
          if (!current()) return;
          if (row != null) {
            if (row.delivery == Delivery.PRIVATE && sharing()) row.delivery = Delivery.SENDING;
            if (clip.localOnly() || ReplayCodec.eligibleForRelay(clip)) remember(row);
          }
        }
        if (persist && current()) save();
        if (!current()) return;
        if (clip.localOnly()) {
          if (clip.unconfirmed && row != null) listener.notice("Hardcore loss unconfirmed. Replay kept locally only.");
          return;
        }
        if (sharing()) new Transmission(null, row).encode(clip);
        synchronized (finalizationGate) {
          if (!current()) return;
          if (row != null) {
            if (notifyReady(row)) enqueue(row, when);
          } else if (automaticEnabled && !lowOnMemory() && scene == null
              && pending.stream().allMatch(Screening::priority)) {
            pending.add(new Screening(clip, null, when + RETENTION_MS, false));
          }
        }
      }

      private void encode(boolean persist) {
        try {
          var bytes = ReplayCodec.encodePrivate(clip);
          row = new Death(UUID.randomUUID(), clip, bytes, System.currentTimeMillis(), when + RETENTION_MS, true, persist);
          LOG.debug("HCW replay captured in {} event bytes", bytes.length);
          camera = clip.pov != null && (clip.isOwnRecording() || persist && clip.localOnly());
          if (camera) {
            try {
              byte[] extra = clip.pov.encode(bytes);
              PovTrack.playable(extra, bytes);
              row.localPov = extra;
            } catch (IOException | RuntimeException error) {
              LOG.debug("Skipping unavailable Real View data", error);
              clip.pov = null;
            }
          }
        } catch (IOException e) {
          LOG.debug("HCW replay could not be cached", e);
        }
      }

      private void save() {
        Entry saved = null;
        String message = null;
        if (row == null) message = "HC Kill Cam could not save this replay.";
        else try {
          saved = store.save(row);
          if (camera && row.localPov == null) message = "HC Kill Cam saved this replay in 3D only.";
        } catch (IOException | UncheckedIOException e) {
          LOG.debug("Could not save own HCW replay", e);
          message = "HC Kill Cam could not save this replay permanently. Try the star in Death replays.";
        }
        synchronized (finalizationGate) {
          if (!current()) return;
          if (saved != null) listener.ownDeathSaved(saved);
          if (message != null) listener.notice(message);
        }
      }
    }

    boolean accepts(ReplayUpload upload) {
      return upload != null && ready() && sending && relay != null && session == upload.session && mode == upload.mode;
    }

    @RequiredArgsConstructor
    final class Transmission implements IntConsumer {
      final Entry choice;
      final Death original;
      final long owner = ownerVersion;
      final boolean sharingEnabled = sending;
      private boolean answered, published;
      private ReplayUpload packet;
      private byte[] approved;

      boolean cancel() { return !published || relay.cancelQueued(this); }

      private boolean authorized() { return current() && owner == ownerVersion && currentOwner(choice); }

      void answer(boolean consent) {
        synchronized (ReplayEngine.this) {
          if (answered) return;
          answered = true;
          if (!consent || activeShare != null || !authorized()) return;
          activeShare = this;
          if (submit(() -> encode(null))) return;
          activeShare = null;
        }
        listener.notice("HC Kill Cam is busy. Please try Share again.");
      }

      private void release() {
        synchronized (ReplayEngine.this) {
          if (activeShare != this) return;
          activeShare = null;
        }
        listener.historyChanged();
      }

      private boolean valid() {
        return choice != null ? activeShare == this && current() && owner == ownerVersion
            : accepts(packet) && (original == null || original.upload == packet);
      }

      private ReplayClip selected(ReplayRelay.Capabilities known) {
        if (!authorized() || !canPlay()) return null;
        try {
          var file = store.decode(choice, true, sending, known == null || known.scene);
          approved = file.base;
          if (!sending || choice.pk) file.clip.bank = null;
          return file.clip;
        } catch (IOException | UncheckedIOException e) {
          LOG.debug("Could not read the selected HCW replay", e);
          listener.notice("Could not open this saved replay. Nothing was uploaded.");
          return null;
        }
      }

      void encode(ReplayClip clip) {
        boolean started = false;
        try {
          if (!ready() || relay == null) return;
          var known = relay.capabilities();
          if (choice != null) {
            clip = selected(known);
            if (clip == null) return;
          } else if (!sending || !ReplayCodec.eligibleForRelay(clip)) return;
          var key = choice != null ? choice.id : original == null ? UUID.randomUUID() : original.id;
          var data = ReplayUpload.prepare(clip, mode, session, known, key);
          if (choice == null) {
            synchronized (finalizationGate) {
              if (!accepts(data)) return;
              if (original != null) original.upload = data;
            }
          } else if (!authorized()) return;
          begin(data);
          started = true;
        } catch (IOException e) {
          LOG.debug("Could not prepare replay for sharing", e);
          if (current()) complete(ReplayUpload.Action.FAILED);
        } finally {
          if (!started && choice != null) release();
        }
      }

      void begin(ReplayUpload data) {
        packet = data;
        if (!valid()) return;
        packet.begin(clock.getAsLong());
        if (original != null) delivery(original, null, Delivery.SENDING);
        poll();
      }

      private void poll() { if (valid()) advance(packet.next(relay.capabilities(), clock.getAsLong())); }

      private void advance(ReplayUpload.Action action) {
        if (!valid()) return;
        switch (action) {
          case WAIT: schedule(this::poll, ReplayUpload.POLL_MS, TimeUnit.MILLISECONDS); break;
          case RETRY_LATER: schedule(this::send, ReplayUpload.RETRY_MS, TimeUnit.MILLISECONDS); break;
          case SEND: send(); break;
          default: complete(action);
        }
      }

      private void send() {
        synchronized (ReplayEngine.this) {
          if (!valid() || original != null && original.expiresAt <= now()) return;
          published = packet.publish(relay, this);
        }
        if (!published) advance(ReplayUpload.Action.FAILED);
      }

      @Override public void accept(int status) {
        schedule(() -> {
          if (choice != null) {
            if (status == 204) {
              complete(ReplayUpload.Action.SENT);
              return;
            }
            synchronized (ReplayEngine.this) {
              published = false;
              if (owner != ownerVersion) {
                release();
                return;
              }
            }
          }
          if (valid()) advance(packet.response(status));
        }, 0, TimeUnit.MILLISECONDS);
      }

      private void complete(ReplayUpload.Action action) {
        if (choice == null ? original == null : activeShare != this) return;
        if (original != null && action != ReplayUpload.Action.FAILED) original.upload = null;
        try {
          Death row = choice == null ? original : choice.live(recent, now(), approved);
          boolean sent = action == ReplayUpload.Action.SENT;
          delivery(row, choice, sent ? Delivery.SENT : Delivery.FAILED);
          if (sent && row != null && (choice == null || owner == ownerVersion)) {
            row.upload = null;
            row.shared = packet.sharedView(row);
            if (row.shared != null) matchActive(row);
          }
        } catch (IOException e) {
          LOG.debug("Shared camera unavailable", e);
        } finally {
          if (choice != null) release();
        }
      }
    }

    private void delivery(Death row, Entry choice, Delivery state) {
      if (choice == null && row.delivery == state) return;
      if (row != null) row.delivery = state;
      if (choice == null && (row.ownTotal < 0 || store == null)) {
        listener.deliveryChanged(row);
        return;
      }
      try {
        Entry saved = choice != null ? store.updateOwnDelivery(choice, state) : store.updateDelivery(row);
        if (saved != null) {
          listener.ownDeathSaved(saved);
          if (state == Delivery.FAILED) listener.notice(UPLOAD_FAILED);
        } else if (choice == null) listener.historyChanged();
      } catch (IOException | UncheckedIOException e) {
        if (choice == null) listener.historyChanged();
        LOG.debug("Could not persist replay upload status", e);
        listener.notice(choice == null ? "HC Kill Cam could not update the upload status on this device."
            : state == Delivery.SENT ? "Shared, but the saved replay status could not be updated."
            : "Upload failed. Your saved replay is still local.");
      }
    }
  }

  boolean canShare(Entry entry) { return activeShare == null && currentOwner(entry); }

  private boolean currentOwner(Entry entry) {
    if (!entry.shareable() || closed || epoch.store == null || epoch.relay == null
        || epoch.session != active.session || clientRevision <= 0
        || !RecentDeaths.playerKey(entry.ownerName).equals(localPlayerName)) return false;
    Death live = recent.get(entry.id, now());
    return live == null || live.delivery == Delivery.PRIVATE || live.delivery == Delivery.FAILED;
  }

  synchronized Epoch.Transmission offerShare(Entry entry) {
    return canShare(entry) ? epoch.new Transmission(entry, null) : null;
  }

  private static final String UPLOAD_FAILED =
      "HC Kill Cam upload failed. Your replay is saved locally. Open Death replays and select Try again.";

  boolean canRetry(Death entry) {
    return entry.delivery == Delivery.FAILED && entry.expiresAt > now() && epoch.accepts(entry.upload);
  }

  void retry(UUID id) {
    boolean queued = submit(() -> {
      Death entry = recent.get(id, now());
      if (entry != null && canRetry(entry)) epoch.new Transmission(null, entry).begin(entry.upload);
      else listener.historyChanged();
    });
    if (!queued) listener.historyChanged();
  }

  private void receive(ReplayRelay.Event event) {
    var matcher = announcements;
    var notice = event.notice;
    var death = event.death;
    if (notice != null) {
      if (!regularWorld || !notices) return;
      death = DeathBroadcast.parse(notice.text);
      if (death == null || !death.player.equals(notice.victim)) return;
      listener.announcement(notice);
    } else if (death != null && regularWorld) return;
    if (death != null) {
      verify(matcher, matcher.announce(death, event.messageTime, event.time));
      return;
    }

    long deadline = publicDeadline(event.receivedAt, event.time + RETENTION_MS);
    if (deadline <= now()) return;
    try {
      var packet = RealViewPacket.received(event.data);
      var clip = ReplayArchiveClient.decodePublic(packet);
      if (clientRevision >= 0 && clip.revision != clientRevision || (sources & clip.kind) == 0) return;
      var id = event.archiveId > 0 ? new UUID(0, event.archiveId) : UUID.randomUUID();
      if (inbox.removed(id)) return;
      var entry = packet.entry(id, clip, event.receivedAt, deadline, false);
      if (entry.kind == ReplayDetails.HCW) {
        cacheIncoming(entry);
        if (!active.current()) return;
        if (regularWorld || !entry.pk) remember(entry);
        if (regularWorld) checkAudience(entry);
        if (!regularWorld || notices)
          verify(matcher, matcher.receive(entry.displayName, entry.pk ? clip.name : null, event.time, entry));
      } else checkAudience(entry);
    } catch (IOException e) {
      LOG.debug("Discarded invalid HCW relay replay", e);
    }
  }

  private void verify(ReplayAnnouncements<Death> matcher, ReplayAnnouncements.Match<Death> match) {
    if (match == null || matcher != announcements) return;
    checkAudience(match.replay, matcher, match.death);
    if (match.also != null) checkAudience(match.also, matcher, match.death);
  }

  private void checkAudience(Death entry) { checkAudience(entry, null, null); }

  private void checkAudience(Death entry, ReplayAnnouncements<Death> matcher, DeathBroadcast.Death observed) {
    if (observed != null) {
      if (entry.pk) {
        if (!regularWorld) remember(entry);
      } else {
        entry.confirmOpponent(observed.killer);
        if (primaryEntry != null && primaryEntry.id.equals(entry.id)) primaryEntry.confirmOpponent(observed.killer);
        if (pair != null && pair.other.id.equals(entry.id)) pair.other.confirmOpponent(observed.killer);
        if (pair != null && !eligiblePair()) removeAlternate();
      }
    }

    var run = active;
    if (!run.current()) return;
    boolean regularHcw = observed == null && entry.kind == ReplayDetails.HCW;
    long automatic = autoVersion;
    DeathBroadcast.Death recorded = observed != null && entry.filterTotal <= 0 ? observed
        : new DeathBroadcast.Death(observed == null ? entry.displayName : observed.player,
            observed == null ? null : observed.killer, Integer.toString(entry.filterTotal));
    listener.acceptsDeath(recorded).thenAccept(pass -> {
      if (!Boolean.TRUE.equals(pass)) return;
      submit(() -> {
        if (!run.ready() || entry.expiresAt <= now()
            || (matcher != null && matcher != announcements) || (regularHcw && !regularWorld)) return;
        if (observed != null && entry.filterTotal == 0 && observed.totalLevel > 0 && observed.totalLevel <= 3000) {
          entry.filterTotal = observed.totalLevel;
          entry.cacheQueued = false;
        }
        if (!allowed(entry)) return;
        entry.visible = true;
        if (observed == null && !regularHcw) remember(entry);
        else listener.historyChanged();
        if (notifyReady(entry) && automatic == autoVersion) enqueue(entry, entry.expiresAt - RETENTION_MS);
      });
    });
  }

  private static long publicDeadline(long published, long deadline) {
    long tick = now(), age = max(0, System.currentTimeMillis() - published);
    return min(deadline, tick + ReplayNames.WEEK_MS - age);
  }

  private void enqueue(Death entry, long queuedSince) {
    if (!automaticEnabled) return;
    int oldest = pending.size() - MAX_PENDING;
    if (oldest >= 0 && !pending.get(oldest).priority()) pending.remove(oldest);
    long until = queuedSince + QUEUE_RETENTION_MS;
    if (entry.fromRelay) until = publicDeadline(entry.receivedAt, until);
    pending.add(new Screening(null, entry, until, false));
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
      capacity = capacity(tape, interactive);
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
      var value = storage.get();
      if (value == null) {
        if (now < retryAt) return null;
        retryAt = now + MEMORY_RETRY_MS;
        value = reserve();
      } else if (value.rgb.length < capacity) {
        storage.clear();
        value = reserve();
      }
      return released ? null : value;
    }

    void clear() {
      released = true;
      storage.clear();
    }

  }

  private ScheduledFuture<?> schedule(Runnable action, long delay, TimeUnit unit) {
    if (closed) return null;
    try {
      return worker.schedule(action, delay, unit);
    } catch (RejectedExecutionException stopped) {
      if (!closed) throw stopped;
      return null;
    }
  }

  private void pump() {
    long start = System.nanoTime();
    try {
      update(now());
    } catch (IOException invalid) {
      showing = null;
      LOG.debug("Could not open queued HCW replay", invalid);
    } catch (OutOfMemoryError exhausted) {
      releaseAfterExhaustion();
    } catch (RuntimeException error) {
      LOG.warn("Could not display HCW replay", error);
      end();
    } finally {
      long delay = pacer.delay(start, System.nanoTime(), playback != null && playback.playing);
      nextPump = schedule(this::pump, delay, TimeUnit.NANOSECONDS);
    }
  }

  private void update(long now) throws IOException {
    if (!active.current()) return;
    var relay = active.relay;
    if (relay != null && clientRevision != 0) relay.poll(now);
    String removed = relay == null ? null : relay.removed;
    if (inbox.moderate(removed)) {
      listener.moderated(removed);
      pending.removeIf(s -> s.entry != null && inbox.removed(s.entry.id));
      if (showing != null && showing.entry != null && inbox.removed(showing.entry.id)) end();
      listener.historyChanged();
    }
    if (now >= nextExpirySweep) {
      nextExpirySweep = now + 1000;
      recent.expire(now);
      inbox.expire(now);
    }
    if (stalled()) {
      if (scene != null) interrupted();
      return;
    }
    var event = relay == null || clientRevision == 0 ? null : relay.nextEvent();
    if (!active.current()) return;
    if (event == null) announcements.expire(now);
    else receive(event);

    if (showing != null && showing.expiresAt <= now) end();
    if (pair != null && pair.other != null && (!available(primaryEntry, now) || !available(pair.other, now)))
      removeAlternate();
    pending.removeIf(item -> item.expiresAt <= now);
    var first = pending.isEmpty() ? null : pending.get(0);
    boolean ready = first != null && (first.manual || automaticEnabled);
    if (playback != null && playback.expired(now, ready)) {
      LOG.debug("Replay closed after reaching {} ms", playback.duration);
      end();
    }
    if (scene == null && ready) {
      showing = pending.remove(0);
      showing.open(now);
    }
    if (scene != null && playback == null && now - showing.started > 25000) startPlaying(now);
    if (playback != null) present(now);
  }

  private void present(long now) {
    boolean advancing = playback.playing;
    playback.advance(now);
    if (raster.resolution != null && raster.resolution.update(listener.replayWidth(), !playback.playing, now))
      dirty = true;
    if (!advancing && !dirty && smoothing == displayedFilter) return;
    var buffers = raster.frame(clock.getAsLong());
    if (buffers == null) {
      releaseAfterExhaustion();
      return;
    }
    dirty = false;
    long start = System.nanoTime();
    renderFrame(buffers, playback.time(now));
    if (advancing && playback.finished) playback.finalFrameRendered(now());
    if (buffers.resolution != null) buffers.resolution.rendered(now, System.nanoTime() - start);
    if (!showing.shown) showing.firstFrame();
    else if (pair != null && pair.visible() && !pair.played) {
      played(pair.other.id, pair.scene.clip);
      pair.played = true;
    }
  }

  void renderFrame(ReplayRaster buffers, int time) {
    buffers.smoothing = displayedFilter = smoothing;
    if (pair != null && pair.visible()) {
      try {
        if (pair.split) {
          renderPass(buffers, time, !pair.selected, Pass.COMPANION);
          renderPass(buffers, time, pair.selected, Pass.FOCUS);
        } else renderPass(buffers, time, true, Pass.SINGLE);
        return;
      } catch (RuntimeException | OutOfMemoryError error) {
        cameraFailed(error);
      }
      time = max(playback.start, min(time, playback.duration));
    }
    renderPass(buffers, time, false, Pass.SINGLE);
  }

  private void renderPass(ReplayRaster buffers, int time, boolean alternate, Pass pass) {
    buffers.pass = pass;
    buffers.alternate = alternate;
    var partner = pair == null ? null : pair.partner(alternate);
    var target = alternate ? pair.scene : scene;
    target.renderPixels(buffers, sceneId, time + target.clip.playbackOffset, playback, partner);
    listener.frame(buffers);
  }

  private void played(UUID id, ReplayClip clip) {
    inbox.played(id, clip);
    if (id == null) return;
    pending.removeIf(p -> !p.manual && p.entry != null && id.equals(p.entry.id));
  }

  private synchronized void startPlaying(long now) {
    if (playback != null) return;
    if (closed || epoch.session != active.session || !showing.manual && !automaticEnabled) {
      end();
      return;
    }
    if (stalled()) {
      interrupted();
      return;
    }
    if (!scene.hasPlayerModel()) {
      end();
      listener.notice("The player model is unavailable. Try playing this replay again shortly.");
      return;
    }
    boolean cached = scene.world.complete;
    playback = new ReplayPlayback(scene.clip, now, listener.replayStyle());
    dirty = true;
    scene.clip.stats = ReplayStats.forClip(scene.clip);
    listener.open(sceneId, scene.clip, cached);
  }

  private void releaseScene() {
    archiveLookup.set(null);
    query++;
    showing = null;
    playback = null;
    scene = null;
    primaryEntry = null;
    pair = null;
    if (raster != null) raster.clear();
    raster = null;
  }

  private void end() {
    releaseScene();
    listener.end();
  }

  private void releaseAfterExhaustion() {
    allocationFailed();
    interrupted();
  }

  private boolean stalled() {
    if (scene == null || !raster.released) return lowOnMemory();
    allocationFailed();
    return true;
  }

  private void interrupted() {
    if (showing != null) showing.retry();
    end();
    listener.notice(LOW_MEMORY_NOTICE);
  }

  @Override public synchronized void close() {
    synchronized (finalizationGate) {
      closed = true;
      resetOwner();
      if (epoch.relay != null) epoch.relay.close();
      recent.close();
      capture.close();
      rankingWorker.shutdownNow();
      worker.shutdownNow();
    }
  }

  final class Assets {
    private final ReplayScene target;
    private final RasterBuffers buffers = raster;
    private final boolean optional;
    final ReplayClip clip;
    final long budget;

    Assets(ReplayScene view, long limit) {
      target = view;
      clip = view.clip;
      optional = view != scene;
      budget = limit;
    }

    boolean active() {
      return !closed && !buffers.released && (optional ? isAlternate(target) : scene == target);
    }

    boolean ready(ReplayScene.World world) {
      return !active() || submit(() -> {
        if (!active()) return;
        target.world = world;
        if (optional) finishAlternate(target);
        else {
          spareAssetBytes = ASSET_BUDGET - world.bytes;
          startPlaying(now());
        }
      });
    }

    boolean exhausted() {
      if (!optional) {
        allocationFailed();
        buffers.clear();
        return true;
      }
      return submit(() -> { if (isAlternate(target)) abandonCamera(); }, null);
    }
  }
}
