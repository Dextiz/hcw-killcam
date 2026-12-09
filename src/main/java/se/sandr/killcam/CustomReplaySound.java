package se.sandr.killcam;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stores a chosen sound and plays it locally without blocking RuneLite's client thread. */
final class CustomReplaySound implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(CustomReplaySound.class);
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final ExecutorService audio = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "hcw-replay-sound");
    thread.setDaemon(true);
    return thread;
  });
  private final AtomicLong playback = new AtomicLong();
  private volatile boolean closed;

  CustomReplaySound(KillCamRuntime.PluginDirectory pluginDirectory) {
    this.pluginDirectory = pluginDirectory;
  }

  CompletableFuture<String> importFile(Filepath selected) {
    stop();
    return CompletableFuture.supplyAsync(() -> {
      try {
        return save(selected);
      } catch (IOException | UnsupportedAudioFileException e) {
        throw new CompletionException(e);
      }
    }, audio);
  }

  private String save(Filepath selected) throws IOException, UnsupportedAudioFileException {
    if (closed) throw new IOException("Replay sound is closed.");
    Filepath folder = directory();
    folder.createDirectories();
    Filepath staging = folder.createTempFile("sound-", ".tmp");
    try {
      selected.copyTo(staging, StandardCopyOption.REPLACE_EXISTING);
      try (AudioInputStream stream = decode(staging)) {
        int frameSize = stream.getFormat().getFrameSize();
        if (frameSize <= 0 || stream.readNBytes(frameSize).length != frameSize) {
          throw new UnsupportedAudioFileException("The selected file contains no audio.");
        }
      }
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
    if (playback.get() != id) return;
    try (AudioInputStream stream = decode(directory().joinSegment(file))) {
      AudioFormat format = stream.getFormat();
      try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
        line.open(format);
        line.start();
        byte[] buffer = new byte[4096];
        int read;
        while (playback.get() == id && (read = stream.read(buffer)) != -1) {
          applyVolume(buffer, read, volume);
          line.write(buffer, 0, read);
        }
        if (playback.get() == id) line.drain();
      }
    } catch (IOException | UnsupportedAudioFileException | LineUnavailableException | IllegalArgumentException e) {
      LOG.warn("Could not play the custom HCW replay sound", e);
    }
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("custom-sounds");
  }

  private static AudioInputStream decode(Filepath file) throws IOException, UnsupportedAudioFileException {
    BufferedInputStream input = new BufferedInputStream(file.openInputStream());
    try {
      AudioInputStream sound = AudioSystem.getAudioInputStream(input);
      AudioFormat source = sound.getFormat();
      AudioFormat pcm = new AudioFormat(source.getSampleRate(), 16, source.getChannels(), true, false);
      if (source.matches(pcm)) return sound;
      if (!AudioSystem.isConversionSupported(pcm, source)) {
        throw new UnsupportedAudioFileException("The selected audio format cannot be decoded.");
      }
      return AudioSystem.getAudioInputStream(pcm, sound);
    } catch (IOException | UnsupportedAudioFileException | RuntimeException e) {
      try {
        input.close();
      } catch (IOException error) {
        e.addSuppressed(error);
      }
      throw e;
    }
  }

  private static void applyVolume(byte[] buffer, int length, int volume) {
    for (int i = 0; i + 1 < length; i += 2) {
      int sample = (short) ((buffer[i] & 255) | buffer[i + 1] << 8);
      int quiet = sample * volume / 100;
      buffer[i] = (byte) quiet;
      buffer[i + 1] = (byte) (quiet >> 8);
    }
  }

  void stop() { playback.incrementAndGet(); }

  @Override public void close() {
    closed = true;
    stop();
    audio.shutdown();
  }
}
