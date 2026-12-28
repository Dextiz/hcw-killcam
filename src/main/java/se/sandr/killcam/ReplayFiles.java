package se.sandr.killcam;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.regex.Pattern;

final class ReplayFiles {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayFiles.class);
  private static final Pattern SAVED = Pattern.compile("([0-9]{1,19})_([0-9a-f-]{36})\\.(hcw|temporary)");
  private final KillCamRuntime.PluginDirectory root;
  private final Map<Filepath, Snapshot> downloadHeaders = new HashMap<>();
  private long checkedAt;

  ReplayFiles(KillCamRuntime.PluginDirectory root) { this.root = root; }
  Filepath saved() throws IOException { return root.get().joinSegment("saved-replays"); }
  Filepath downloads() throws IOException { return root.get().joinSegment("downloaded-replays"); }

  @RequiredArgsConstructor
  static abstract class Identity {
    final UUID id;
    final long receivedAt;
    final boolean pk;

    String basename() { return receivedAt + "_" + id; }
    Filepath file(Filepath folder, String extension) { return folder.joinSegment(basename() + extension); }
    boolean expired(long now) { return receivedAt <= now - ReplayNames.WEEK_MS; }
  }

  @RequiredArgsConstructor
  private static final class Snapshot {
    final DownloadedReplays.Entry entry;
    final FileTime modified;
    final long size;
  }

  List<FavoriteReplays.Entry> listSaved(long now) throws IOException {
    var result = new ArrayList<FavoriteReplays.Entry>();
    scanSaved(now, result);
    return result;
  }

  boolean pruneSaved(long now) throws IOException { return scanSaved(now, null); }

  private boolean scanSaved(long now, List<FavoriteReplays.Entry> result) throws IOException {
    Filepath folder = saved();
    String extension = result == null ? ".temporary" : ".hcw";
    return scan(folder, (path, name) -> {
      if (!name.endsWith(extension)) return false;
      var match = SAVED.matcher(name);
      if (!match.matches() || !path.isFile()) return false;
      UUID id = UUID.fromString(match.group(2));
      long at = Long.parseLong(match.group(1));
      var entry = result == null ? new FavoriteReplays.Entry(id, at, null, false) : FavoriteReplays.readLabel(folder, id, at);
      if (entry.expired(now) && (result == null ? name.equals(entry.basename() + extension) : !entry.starred)) {
        removeSaved(folder, entry);
        return true;
      }
      if (result != null) result.add(entry);
      return false;
    });
  }

  void removeSaved(Filepath folder, FavoriteReplays.Entry entry) throws IOException {
    for (String extension : List.of(".pov", ".planes", ".hcw", ".meta", ".pk", ".temporary"))
      entry.file(folder, extension).deleteIfExists();
  }

  synchronized List<DownloadedReplays.Entry> listDownloaded(long now) throws IOException {
    if (now < checkedAt || now - checkedAt >= TimeUnit.MINUTES.toMillis(30)) {
      downloadHeaders.clear();
      checkedAt = now;
    }
    var result = new ArrayList<DownloadedReplays.Entry>();
    var next = new HashMap<Filepath, Snapshot>();
    scan(downloads(), (path, name) -> {
      if (!name.endsWith(".hcc") || !path.isFile()) return false;
      FileTime modified = path.getLastModifiedTime();
      long size = path.size();
      Snapshot cached = downloadHeaders.get(path);
      var entry = cached != null && size == cached.size && modified.equals(cached.modified) ? cached.entry : null;
      if (entry == null || !entry.available(now)) entry = DownloadedReplays.inspect(path, name, now);
      if (entry != null) {
        result.add(entry);
        next.put(path, new Snapshot(entry, modified, size));
      }
      return false;
    });
    downloadHeaders.clear();
    downloadHeaders.putAll(next);
    return result;
  }

  synchronized void forget(Filepath path) { downloadHeaders.remove(path); }

  static byte[] read(Filepath file, int limit) throws IOException {
    try (var input = file.openInputStream()) {
      return input.readNBytes(limit + 1);
    }
  }

  void write(Filepath folder, String name, byte[] bytes) throws IOException {
    Filepath destination = folder.joinSegment(name);
    forget(destination);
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

  private static boolean scan(Filepath folder, Visit visit) throws IOException {
    if (!folder.exists()) return false;
    boolean changed = false;
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath path = paths.next();
        try {
          changed |= visit.file(path, path.getFileName());
        } catch (IllegalArgumentException | IOException | UncheckedIOException e) {
          LOG.debug("Skipping invalid or unavailable replay until the next scan", e);
        }
      }
    }
    return changed;
  }
}
