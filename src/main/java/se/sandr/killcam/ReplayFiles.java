package se.sandr.killcam;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import net.runelite.client.util.Filepath;
import org.slf4j.LoggerFactory;

/** The common local file boundary; headers, expiry and authorization stay with each file type. */
final class ReplayFiles {
  private ReplayFiles() {}

  static byte[] read(Filepath file, int limit) throws IOException {
    try (var input = file.openInputStream()) {
      return input.readNBytes(limit + 1);
    }
  }

  static void write(Filepath folder, String name, byte[] bytes) throws IOException {
    Filepath destination = folder.joinSegment(name);
    Filepath staging = folder.createTempFile("replay-", ".tmp");
    try {
      staging.write(bytes);
      try {
        staging.moveTo(destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        staging.moveTo(destination, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      staging.deleteIfExists();
    }
  }

  @FunctionalInterface interface Visit {
    boolean file(Filepath path, String name) throws IOException;
  }

  static boolean scan(Filepath folder, Visit visit) throws IOException {
    if (!folder.exists()) return false;
    boolean changed = false;
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath path = paths.next();
        try {
          changed |= visit.file(path, path.getFileName());
        } catch (IllegalArgumentException | IOException | UncheckedIOException e) {
          LoggerFactory.getLogger(ReplayFiles.class).debug("Skipping invalid or unavailable replay until the next scan", e);
        }
      }
    }
    return changed;
  }
}
