package se.sandr.killcam;

import java.util.ArrayDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import lombok.RequiredArgsConstructor;

final class CaptureQueue implements AutoCloseable {
  @RequiredArgsConstructor
  enum Kind {
    MOTION(256), COMBAT(768), DEATH(832), BOUNDARY(Integer.MAX_VALUE);
    final int limit;
  }

  private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
    Thread t = new Thread(task, "hcw-kill-cam-capture");
    t.setDaemon(true);
    return t;
  });
  private final AtomicInteger depth = new AtomicInteger(), peak = new AtomicInteger();
  private final ArrayDeque<Long> waiting = new ArrayDeque<>();
  private final AtomicInteger issues = new AtomicInteger();
  private static final int COMBAT_LOSS = 1, DEATH_LOSS = 2, POV_GAP = 4;
  private final AtomicLong accepted = new AtomicLong(), processed = new AtomicLong();
  private final AtomicLong maxWait = new AtomicLong(), skippedMotion = new AtomicLong();
  private final AtomicLongArray rejected = new AtomicLongArray(Kind.values().length);
  private final AtomicLong stale = new AtomicLong(), failed = new AtomicLong(), canceled = new AtomicLong();
  private final AtomicLong marked = new AtomicLong(), markRejected = new AtomicLong();
  private final AtomicLong confirmed = new AtomicLong(), confirmRejected = new AtomicLong();
  private final AtomicLong finalizeRejected = new AtomicLong();
  private final AtomicLong combatStored = new AtomicLong(), combatDropped = new AtomicLong();

  boolean roomForMotion() { return depth.get() < Kind.MOTION.limit; }
  void skipMotion() { skippedMotion.incrementAndGet(); }
  void stale() { stale.incrementAndGet(); }
  void failure() { failed.incrementAndGet(); }
  void marker(boolean ok) { (ok ? marked : markRejected).incrementAndGet(); }
  void confirmation(boolean ok) { (ok ? confirmed : confirmRejected).incrementAndGet(); }
  void finalizationRejected() {
    finalizeRejected.incrementAndGet();
    criticalLoss(Kind.DEATH);
  }

  void criticalLoss(Kind kind) {
    if (kind == Kind.COMBAT || kind == Kind.DEATH)
      issues.getAndUpdate(value -> value | (kind == Kind.DEATH ? DEATH_LOSS : COMBAT_LOSS));
  }

  void povGap() { issues.getAndUpdate(value -> value | POV_GAP); }

  String takeWarning() {
    int flags = issues.getAndSet(0);
    if ((flags & (COMBAT_LOSS | DEATH_LOSS)) != 0)
      return "HC Kill Cam lost capture evidence. The replay may be incomplete or unavailable.";
    return (flags & POV_GAP) != 0 ? "HC Kill Cam could not retain the full Real View camera. 3D remains available." : null;
  }
  void combat(boolean stored) { (stored ? combatStored : combatDropped).incrementAndGet(); }

  boolean submit(Kind kind, Runnable task) {
    synchronized (waiting) {
      int pending = depth.incrementAndGet();
      if (pending > kind.limit) return reject(kind);
      peak.accumulateAndGet(pending, Math::max);
      long enqueued = System.nanoTime();
      waiting.addLast(enqueued);
      try {
        executor.execute(() -> {
          synchronized (waiting) {
            waiting.removeFirst();
          }
          maxWait.accumulateAndGet(System.nanoTime() - enqueued, Math::max);
          try { task.run(); }
          finally {
            processed.incrementAndGet();
            depth.decrementAndGet();
          }
        });
        accepted.incrementAndGet();
        return true;
      } catch (RejectedExecutionException stopped) {
        waiting.removeLast();
        return reject(kind);
      }
    }
  }

  private boolean reject(Kind kind) {
    depth.decrementAndGet();
    rejected.incrementAndGet(kind.ordinal());
    criticalLoss(kind);
    return false;
  }

  @RequiredArgsConstructor
  static final class Metrics {
    final int depth, peak;
    final long accepted, processed, skippedMotion, maxWaitNanos, oldestWaitingNanos;
    final long rejectedMotion, rejectedCombat, rejectedDeath, rejectedBoundary;
    final long stale, failed, canceled, marked, markRejected, confirmed, confirmRejected, finalizeRejected;
    final long combatStored, combatDropped;
  }

  Metrics metrics() {
    long oldest;
    synchronized (waiting) { oldest = waiting.isEmpty() ? 0 : System.nanoTime() - waiting.getFirst(); }
    return new Metrics(depth.get(), peak.get(), accepted.get(), processed.get(), skippedMotion.get(), maxWait.get(), oldest,
        rejected.get(0), rejected.get(1), rejected.get(2), rejected.get(3), stale.get(), failed.get(), canceled.get(),
        marked.get(), markRejected.get(), confirmed.get(), confirmRejected.get(), finalizeRejected.get(),
        combatStored.get(), combatDropped.get());
  }

  @Override public void close() {
    synchronized (waiting) {
      int removed = executor.shutdownNow().size();
      removed = Math.min(removed, waiting.size());
      for (int i = 0; i < removed; i++) waiting.removeLast();
      depth.addAndGet(-removed);
      canceled.addAndGet(removed);
    }
  }
}
