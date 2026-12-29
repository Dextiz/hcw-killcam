package se.sandr.killcam;

import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;

final class CaptureQueue implements AutoCloseable {
  @RequiredArgsConstructor
  enum Kind {
    MOTION(256), COMBAT(768), DEATH(832), BOUNDARY(Integer.MAX_VALUE);
    final int limit;
  }

  private final ScheduledThreadPoolExecutor executor =
      new ScheduledThreadPoolExecutor(1, ReplayEngine.daemon("hcw-kill-cam-capture"));
  private int depth;
  private boolean lost, cameraGap;

  synchronized boolean roomForMotion() { return depth < Kind.MOTION.limit; }
  synchronized void criticalLoss(Kind kind) { lost |= kind == Kind.COMBAT || kind == Kind.DEATH; }
  synchronized void povGap() { cameraGap = true; }

  synchronized String takeWarning() {
    String message = lost ? "HC Kill Cam lost capture evidence. The replay may be incomplete or unavailable."
        : cameraGap ? "HC Kill Cam could not retain the full Real View camera. 3D remains available." : null;
    lost = cameraGap = false;
    return message;
  }

  synchronized boolean submit(Kind kind, Runnable task) {
    if (depth < kind.limit) {
      try {
        executor.execute(() -> {
          try { task.run(); }
          finally { synchronized (CaptureQueue.this) { depth--; } }
        });
        depth++;
        return true;
      } catch (RejectedExecutionException stopped) {
        return false;
      }
    }
    criticalLoss(kind);
    return false;
  }

  @Override public synchronized void close() {
    depth -= executor.shutdownNow().size();
  }
}
