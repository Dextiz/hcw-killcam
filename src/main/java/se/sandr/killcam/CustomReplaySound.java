package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.util.Filepath;

@lombok.extern.slf4j.Slf4j
@lombok.RequiredArgsConstructor
final class CustomReplaySound implements AutoCloseable {
  static final String JINGLE = "you-are-dead.wav";
  private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final AudioPlayer player;
  private final ExecutorService audio = Executors.newSingleThreadExecutor(ReplayEngine.daemon("hcw-replay-sound"));
  private final AtomicLong playback = new AtomicLong();
  private volatile boolean closed;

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
    try (var input = selected.openInputStream()) {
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
    if (closed || volume <= 0 || file == null || !(JINGLE.equals(file) || file.matches("[0-9a-f-]{36}\\.audio"))) return;
    long id = playback.incrementAndGet();
    try {
      audio.execute(() -> play(file, id, volume));
    } catch (RejectedExecutionException stopped) {
      // Concurrent shutdown already invalidated the playback request.
    }
  }

  private void play(String file, long id, int volume) {
    try {
      float gain = (float) (20 * Math.log10(Math.min(volume, 100) / 100.0));
      if (playback.get() != id) return;
      if (JINGLE.equals(file)) player.play(CustomReplaySound.class, JINGLE, gain);
      else {
        Filepath sound = directory().joinSegment(file);
        if (playback.get() == id && sound.size() <= MAX_FILE_BYTES) player.play(sound, gain);
      }
    } catch (Exception e) {
      log.debug("Could not play the HCW replay sound", e);
    }
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("custom-sounds");
  }

  private static boolean hasSupportedHeader(byte[] data) {
    if (data.length < 24) return false;
    String header = new String(data, 0, 12, StandardCharsets.US_ASCII);
    return header.startsWith(".snd")
        || header.startsWith("RIFF") && header.endsWith("WAVE")
        || header.startsWith("FORM") && (header.endsWith("AIFF") || header.endsWith("AIFC"));
  }

  void stop() { playback.incrementAndGet(); }

  @Override public void close() {
    closed = true;
    stop();
    audio.shutdownNow();
  }
}
