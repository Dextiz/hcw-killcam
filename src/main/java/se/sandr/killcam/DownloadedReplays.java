package se.sandr.killcam;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import javax.swing.SwingUtilities;

@lombok.RequiredArgsConstructor
final class DownloadedReplays {
  private final ReplayFiles files;
  private final LongSupplier clock;
  private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(32), ReplayEngine.daemon("hcw-history"));

  interface Job<T> { T run() throws IOException; }

  <T> CompletableFuture<T> submit(Job<T> work) {
    var future = new CompletableFuture<T>();
    try {
      io.execute(() -> {
        try {
          T value = work.run();
          SwingUtilities.invokeLater(() -> future.complete(value));
        } catch (Exception failure) {
          SwingUtilities.invokeLater(() -> future.completeExceptionally(failure));
        }
      });
    } catch (RejectedExecutionException full) {
      future.completeExceptionally(full);
    }
    return future;
  }

  CompletableFuture<List<FavoriteReplays.Entry>> list() {
    return submit(() -> files.list(clock.getAsLong()));
  }

  void close() { io.shutdown(); }
}
