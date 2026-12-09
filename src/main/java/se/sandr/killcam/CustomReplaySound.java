package se.sandr.killcam;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stores a chosen sound and plays it locally without blocking RuneLite's client thread. */
final class CustomReplaySound implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(CustomReplaySound.class);
  private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final AudioPlayer player;
  private final ExecutorService audio = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "hcw-replay-sound");
    thread.setDaemon(true);
    return thread;
  });
  private final AtomicLong playback = new AtomicLong();
  private volatile boolean closed;

  CustomReplaySound(KillCamRuntime.PluginDirectory pluginDirectory, AudioPlayer player) {
    this.pluginDirectory = pluginDirectory;
    this.player = player;
  }

  CompletableFuture<String> importFile(Filepath selected) {
    stop();
    return CompletableFuture.supplyAsync(() -> {
      try {
        return save(selected);
      } catch (IOException e) {
        throw new CompletionException(e);
      }
    }, audio);
  }

  private String save(Filepath selected) throws IOException {
    if (closed) throw new IOException("Replay sound is closed.");
    byte[] data;
    try (InputStream input = selected.openInputStream()) {
      data = input.readNBytes(MAX_FILE_BYTES + 1);
    }
    if (data.length > MAX_FILE_BYTES || !hasSupportedHeader(data)) {
      throw new IOException("The selected replay sound is unsupported or too large.");
    }
    Filepath folder = directory();
    folder.createDirectories();
    Filepath staging = folder.createTempFile("sound-", ".tmp");
    try {
      staging.write(data);
      if (closed) throw new IOException("Replay sound is closed.");
      String name = UUID.randomUUID() + ".audio";
      staging.moveTo(folder.joinSegment(name));
      return name;
    } finally {
      staging.deleteIfExists();
    }
  }

  void play(String file, int volume) {
    if (closed || volume <= 0 || file == null || !file.matches("[0-9a-f-]{36}\\.audio")) return;
    long id = playback.incrementAndGet();
    try {
      audio.execute(() -> play(file, id, volume));
    } catch (RejectedExecutionException stopped) {
      // The plugin closed before the notification could start.
    }
  }

  private void play(String file, long id, int volume) {
    try {
      Filepath sound = directory().joinSegment(file);
      if (playback.get() == id && sound.size() <= MAX_FILE_BYTES) {
        player.play(sound, (float) (20 * Math.log10(Math.min(volume, 100) / 100.0)));
      }
    } catch (Exception e) {
      LOG.debug("Could not play the custom HCW replay sound", e);
    }
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("custom-sounds");
  }

  private static boolean hasSupportedHeader(byte[] data) {
    if (data.length < 24) return false;
    String container = new String(data, 0, 4, StandardCharsets.US_ASCII);
    String format = new String(data, 8, 4, StandardCharsets.US_ASCII);
    return ".snd".equals(container)
        || ("RIFF".equals(container) && "WAVE".equals(format))
        || ("FORM".equals(container) && ("AIFF".equals(format) || "AIFC".equals(format)));
  }

  void stop() { playback.incrementAndGet(); }

  @Override public void close() {
    closed = true;
    stop();
    audio.shutdownNow();
  }
}
