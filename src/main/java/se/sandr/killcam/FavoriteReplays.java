package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stores explicitly starred clips in RuneLite's local plugin directory. */
final class FavoriteReplays {
  private static final Logger LOG = LoggerFactory.getLogger(FavoriteReplays.class);
  private static final Pattern FILE = Pattern.compile("([0-9]{1,19})_([0-9a-f-]{36})\\.hcw");
  private final KillCamRuntime.PluginDirectory pluginDirectory;

  FavoriteReplays(KillCamRuntime.PluginDirectory pluginDirectory) {
    this.pluginDirectory = pluginDirectory;
  }

  static final class Entry {
    final UUID id;
    final long receivedAt;
    final String displayName;
    final boolean pk;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this.id = id;
      this.receivedAt = receivedAt;
      this.displayName = displayName;
      this.pk = pk;
    }

    private String basename() { return receivedAt + "_" + id; }
  }

  List<Entry> load() throws IOException {
    Filepath folder = directory();
    if (!folder.exists()) return List.of();
    List<Entry> result = new ArrayList<>();
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath path = paths.next();
        var name = FILE.matcher(path.getFileName());
        if (!name.matches() || !path.isFile()) continue;
        try {
          UUID id = UUID.fromString(name.group(2));
          long at = Long.parseLong(name.group(1));
          result.add(readLabel(folder, id, at));
        } catch (IllegalArgumentException e) {
          LOG.debug("Ignoring invalid saved replay filename", e);
        }
      }
    }
    result.sort(Comparator.comparingLong((Entry entry) -> entry.receivedAt).reversed());
    return result;
  }

  private static Entry readLabel(Filepath folder, UUID id, long at) {
    Filepath label = folder.joinSegment(at + "_" + id + ".meta");
    try {
      if (label.exists()) {
        try (var input = label.openInputStream()) {
          byte[] bytes = input.readNBytes(129);
          if (bytes.length > 1 && bytes.length <= 128 && (bytes[0] == 'D' || bytes[0] == 'P')) {
            return new Entry(id, at, new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8), bytes[0] == 'P');
          }
        }
      }
    } catch (IOException e) {
      LOG.debug("Could not read a saved replay label", e);
    }
    return new Entry(id, at, null, false);
  }

  ReplayClip open(Entry entry) throws IOException {
    Filepath folder = directory();
    ReplayClip clip;
    try (var input = folder.joinSegment(entry.basename() + ".hcw").openInputStream()) {
      clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LOCAL_LIMIT + 1));
    }
    if (entry.displayName == null) writeLabel(folder, entry.basename(), clip.deceased(), clip.pkVictim != null);
    return clip;
  }

  void save(RecentDeaths.Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    String basename = death.receivedAt + "_" + death.id;
    writeAtomically(folder, basename + ".hcw", death.data);
    writeLabel(folder, basename, death.displayName, death.pk);
  }

  private static void writeLabel(Filepath folder, String basename, String player, boolean pk) {
    try {
      writeAtomically(folder, basename + ".meta", ((pk ? "P" : "D") + player).getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      // The replay remains playable if its sidebar label could not be cached.
      LOG.debug("Could not cache a saved replay label", e);
    }
  }

  private static void writeAtomically(Filepath folder, String name, byte[] bytes) throws IOException {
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

  void remove(Entry entry) throws IOException {
    Filepath folder = directory();
    folder.joinSegment(entry.basename() + ".hcw").deleteIfExists();
    folder.joinSegment(entry.basename() + ".meta").deleteIfExists();
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("saved-replays");
  }

}
