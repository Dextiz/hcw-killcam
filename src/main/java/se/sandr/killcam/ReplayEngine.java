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
  private final ReplayAnnouncements<IncomingReplay> announcements = new ReplayAnnouncements<>();
  private final Listener listener;
  private final boolean reportSize;
  private volatile ReplayRelay relay;
  private volatile boolean recording = true;
  private volatile boolean automaticEnabled;
  private volatile boolean automaticPaused;
  private boolean sending;
  private volatile long modeVersion;
  private volatile boolean closed;
  private volatile ReplayScene scene;
  private ReplayPlayback playback;
  private int sceneId;
  private long preparing, sceneExpiresAt, nextExpirySweep;
  private boolean dirty;
  private boolean announcePlayback;
  private ReplayDemo nextDemo = ReplayDemo.first();

  private static final class PendingReplay {
    final ReplayClip clip;
    final long expiresAt;
    final boolean manual;
    final CompletableFuture<Boolean> allowed;

    PendingReplay(ReplayClip clip, long expiresAt, boolean manual, CompletableFuture<Boolean> allowed) {
      this.clip = clip;
      this.expiresAt = expiresAt;
      this.manual = manual;
      this.allowed = allowed;
    }
  }

  private static final class IncomingReplay {
    final ReplayClip clip;
    final byte[] data;
    final long receivedAt, receivedAtMonotonic;
    final RecentDeaths.Death entry;

    IncomingReplay(ReplayClip clip, byte[] data, long receivedAt, long receivedAtMonotonic,
        RecentDeaths.Death entry) {
      this.clip = clip;
      this.data = data;
      this.receivedAt = receivedAt;
      this.receivedAtMonotonic = receivedAtMonotonic;
      this.entry = entry;
    }
  }

  interface Listener {
    void loadAssets(Assets assets, CacheRequest request, ReplayClip clip);
    void open(int id, ReplayClip replay, boolean cached);
    void frame(byte[] frame);
    void end();
    void death();
    void notice(String message);
    default void incoming(ReplayClip clip, Runnable accept) { accept.run(); }
    default CompletableFuture<Boolean> acceptsDeath(DeathBroadcast.Death death) {
      return CompletableFuture.completedFuture(true);
    }
  }

  ReplayEngine(Listener listener) {
    this(listener, false);
  }

  ReplayEngine(Listener listener, boolean reportSize) {
    this.listener = listener;
    this.reportSize = reportSize;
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
      relay = new ReplayRelay(http, endpoint, data -> submit(() -> receive(data, version)));
    }
  }

  void setAutomaticPaused(boolean paused) { automaticPaused = paused; }

  void setAutomaticEnabled(boolean enabled) {
    automaticEnabled = enabled;
    if (!enabled) submit(() -> pending.removeIf(replay -> !replay.manual));
  }

  ReplayArchiveClient archive() {
    ReplayRelay transport = relay;
    return transport == null || closed ? null : transport.archive;
  }

  boolean hasRecentDeaths() { return !closed && recent.available(); }

  List<RecentDeaths.Death> visibleDeaths() {
    return recent.visibleDeaths(KillCamRuntime.now());
  }

  RecentDeaths.Death findDeath(String player, long announcedAt, int revision) {
    return recent.find(player, announcedAt, revision, KillCamRuntime.now());
  }

  void playRecentDeath(UUID id) {
    submit(() -> playAgain(recent.get(id, KillCamRuntime.now())));
  }

  void playHistoryDeath(RecentDeaths.Death death, int revision) {
    submit(() -> {
      if (death.expiresAt > KillCamRuntime.now()) playAgain(death, revision);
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
    try {
      ReplayClip clip = ReplayCodec.decode(death.data);
      clip.stats = death.stats;
      clip.revision = revision;
      prioritize(clip, Math.min(death.expiresAt, KillCamRuntime.now() + RecentDeaths.RETENTION_MS));
    } catch (IOException e) {
      LOG.debug("Could not replay the selected HCW death", e);
    }
  }

  private void prioritize(ReplayClip clip, long expiresAt) {
    if (scene != null) end();
    if (pending.size() >= MAX_PENDING) pending.removeLast();
    pending.addFirst(new PendingReplay(clip, expiresAt, true, CompletableFuture.completedFuture(true)));
  }

  boolean observe(long now, KillCamRuntime.Sample sample) {
    return observe(now, sample, null);
  }

  boolean observe(long now, KillCamRuntime.Sample sample, String pkVictim) {
    long version = modeVersion;
    if (!recording) return false;
    return submit(() -> {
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
    });
  }

  void pulse(long now) {
    long version = modeVersion;
    if (recording) submit(() -> finish(now, version));
  }

  boolean confirm(long now, long death) {
    long version = modeVersion;
    if (!recording) return false;
    return submit(() -> {
      if (version != modeVersion || !recording) return;
      recorder.confirm(now, death);
      finish(now, version);
    });
  }

  void leave(long now) {
    long version = modeVersion;
    if (!recording) return;
    submit(() -> {
      if (version != modeVersion || !recording) return;
      recorder.leave(now);
      for (ReplayRecorder pk : pkRecorders) pk.leave(now);
      finish(now, version);
    });
  }

  void clear() {
    submit(() -> {
      recorder.reset();
      pkRecorders.clear();
      recent.clear();
      pending.clear();
      announcements.clear();
      end();
    });
  }

  void clearAnnouncements() { submit(announcements::clear); }

  void onBroadcast(ChatMessage event) {
    onBroadcast(event, null);
  }

  void onBroadcast(ChatMessage event, String localPlayer) {
    if (relay == null) return;
    String line = DeathBroadcast.announcement(event);
    DeathBroadcast.Death death = line == null ? null : DeathBroadcast.parse(line);
    if (death == null) return;
    int timestamp = event.getTimestamp();
    long now = KillCamRuntime.now();
    boolean ownDeath = localPlayer != null
        && RecentDeaths.playerKey(localPlayer).equals(RecentDeaths.playerKey(death.player));
    long version = modeVersion;
    submit(() -> {
      if (version != modeVersion) return;
      if (ownDeath && death.killer != null) recorder.nameKiller(now, death.player, death.killer);
      showVerified(announcements.announce(death, timestamp, now));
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
    if (closed) return false;
    if (tasks.incrementAndGet() > 256) {
      tasks.decrementAndGet();
      return false;
    }
    try {
      worker.execute(() -> {
        try {
          if (!closed) task.run();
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
    try {
      byte[] data = ReplayCodec.encode(clip);
      if (reportSize || (!clip.test && !clip.normalWorld))
        recent.remember(clip, data, System.currentTimeMillis(), expiresAt);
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
    enqueue(clip, now, CompletableFuture.completedFuture(true));
  }

  private synchronized void publish(ReplayClip clip, long version, int retryBudget) {
    if (closed || version != modeVersion || relay == null || !sending || !ReplayCodec.eligibleForRelay(clip)) return;
    if (clip.pkVictim != null && !relay.supportsPk()) return;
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
          submit(() -> publish(clip, version, smallerBudget));
        } else {
          LOG.debug("HCW replay upload was rejected or failed (status {})", status);
        }
      })) LOG.debug("HCW replay upload is busy");
    } catch (IOException e) {
      LOG.debug("HCW replay could not be encoded for sharing", e);
    }
  }

  private void receive(byte[] data, long version) {
    if (version != modeVersion) return;
    try {
      ReplayClip clip = ReplayCodec.decode(data);
      if (!ReplayCodec.validRelayPayload(clip)) return;
      listener.incoming(clip, () -> submit(() -> {
        if (version != modeVersion) return;
        long now = KillCamRuntime.now();
        long received = System.currentTimeMillis();
        RecentDeaths.Death entry = clip.pkVictim == null
            ? recent.remember(clip, data, received, now + RecentDeaths.RETENTION_MS, false) : null;
        showVerified(announcements.receive(clip.deceased(), clip.pkVictim == null ? null : clip.name,
            now, new IncomingReplay(clip, data, received, now, entry)));
      }));
    } catch (IOException e) {
      LOG.debug("Discarded invalid HCW relay replay", e);
    }
  }

  private void showVerified(ReplayAnnouncements.Match<IncomingReplay> match) {
    if (match == null) return;
    IncomingReplay replay = match.replay;
    RecentDeaths.Death entry = replay.clip.pkVictim == null ? replay.entry
        : recent.remember(replay.clip, replay.data, replay.receivedAt,
            replay.receivedAtMonotonic + RecentDeaths.RETENTION_MS, false);
    CompletableFuture<Boolean> allowed = listener.acceptsDeath(match.death).handle((passes, failure) -> {
      boolean show = failure == null && Boolean.TRUE.equals(passes);
      if (entry != null && show) entry.visible = true;
      return show;
    });
    enqueue(replay.clip, replay.receivedAtMonotonic, allowed);
  }

  private void enqueue(ReplayClip clip, long queuedSince, CompletableFuture<Boolean> allowed) {
    if (!automaticEnabled) return;
    if (pending.size() >= MAX_PENDING) pending.removeFirst();
    pending.addLast(new PendingReplay(clip, queuedSince + QUEUE_RETENTION_MS, false, allowed));
  }

  private void tick() {
    if (closed) return;
    try {
      long now = KillCamRuntime.now();
      ReplayRelay transport = relay;
      if (transport != null) transport.poll(now);
      if (now >= nextExpirySweep) {
        recent.expire(now);
        announcements.expire(now);
        nextExpirySweep = now + 1000;
      }
      if (scene != null && sceneExpiresAt <= now) end();
      pending.removeIf(replay -> replay.expiresAt <= now || Boolean.FALSE.equals(replay.allowed.getNow(null)));
      PendingReplay ready = pending.peekFirst();
      if (ready != null && (!ready.allowed.isDone()
          || (!ready.manual && (automaticPaused || !automaticEnabled)))) ready = null;
      if (playback != null && playback.finished && ready != null) end();
      if (scene == null && ready != null) {
        pending.removeFirst();
        ReplayScene next = new ReplayScene(ready.clip);
        scene = next;
        sceneExpiresAt = ready.expiresAt;
        announcePlayback = !ready.manual && !ready.clip.test;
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
    } catch (RuntimeException e) {
      LOG.warn("Could not display HCW replay", e);
      end();
    }
  }

  private void startPlaying(long now) {
    if (playback != null) return;
    scene.prepareFlights();
    boolean cached = scene.cached();
    LOG.debug("Viewer opened: cache_3d={}, meshes={}, textures={}, maps={}, sprites={}, hitsplat_styles={}, projectile_poses={}",
        cached, scene.meshes.size(), scene.textures.size(), scene.ground.length, scene.sprites.size(),
        scene.hitsplats.size(), scene.meshes.keySet().stream().filter(key -> key < 0).count());
    playback = new ReplayPlayback(scene.clip, now);
    dirty = true;
    listener.open(sceneId, scene.clip, cached);
    if (announcePlayback) listener.death();
  }

  private void end() {
    playback = null;
    scene = null;
    Arrays.fill(raster.rgb, 0);
    listener.end();
  }

  @Override public synchronized void close() {
    closed = true;
    if (relay != null) relay.close();
    recent.close();
    worker.shutdownNow();
  }

  final class Assets {
    private final ReplayScene target;

    Assets(ReplayScene target) { this.target = target; }

    boolean active() { return !closed && scene == target; }

    private boolean accept(Runnable task) {
      if (!active()) return true;
      return submit(() -> {
        if (scene == target) task.run();
      });
    }

    boolean ready() { return ready(ReplayRaster.DEFAULT_BRIGHTNESS); }

    boolean ready(double brightness) {
      return accept(() -> {
        target.brightness = brightness;
        startPlaying(KillCamRuntime.now());
      });
    }

    boolean land(ReplayLand.Terrain map) {
      return accept(() -> target.ground[map.index] = new ReplayGround(map, target.clip.location(map.index)));
    }

    boolean style(ReplaySprites.Style style) {
      return accept(() -> target.hitsplats.put(style.id, style));
    }

    boolean sprite(int id, int width, int height, int x, int y, int advance, int[] pixels) {
      if (!active()) return true;
      ReplayDecoration.Sprite sprite = new ReplayDecoration.Sprite(width, height, x, y, advance, pixels);
      return accept(() -> target.sprites.put(id, sprite));
    }

    boolean texture(int id, int side, int[] pixels) {
      return accept(() -> target.textures.put(id, new ReplayMesh.Texture(side, pixels)));
    }

    boolean model(int id, Model model) {
      return model(id, model, 128, 128, 0);
    }

    boolean model(int id, Model model, int scaleXZ, int scaleY, int rotationDegrees) {
      if (!active() || model == null) return true;
      int n = model.getVerticesCount(), f = model.getFaceCount();
      if (n > 65536 || f > 100000) return true;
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
        short[] tex = model.getFaceTextures();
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
      return accept(() -> target.meshes.put(id, new ReplayMesh(ByteBuffer.wrap(payload))));
    }
  }
}
