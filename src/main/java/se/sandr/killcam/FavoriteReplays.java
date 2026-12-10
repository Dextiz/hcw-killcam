package se.sandr.killcam;

import java.io.IOException;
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

  List<RecentDeaths.Death> load() throws IOException {
    Filepath folder = directory();
    if (!folder.exists()) return List.of();
    List<RecentDeaths.Death> result = new ArrayList<>();
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath path = paths.next();
        var name = FILE.matcher(path.getFileName());
        if (!name.matches() || !path.isFile()) continue;
        try (var input = path.openInputStream()) {
          byte[] bytes = input.readNBytes(ReplayCodec.CROWD_LIMIT + 1);
          ReplayClip clip = ReplayCodec.decode(bytes);
          result.add(new RecentDeaths.Death(UUID.fromString(name.group(2)), clip, bytes,
              Long.parseLong(name.group(1)), Long.MAX_VALUE, true));
        } catch (IOException | IllegalArgumentException e) {
          LOG.debug("Could not read a saved HCW replay", e);
        }
      }
    }
    result.sort(Comparator.comparingLong((RecentDeaths.Death death) -> death.receivedAt).reversed());
    return result;
  }

  void save(RecentDeaths.Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    Filepath destination = folder.joinSegment(filename(death));
    Filepath staging = folder.createTempFile("replay-", ".tmp");
    try {
      staging.write(death.data);
      try {
        staging.moveTo(destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        staging.moveTo(destination, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      staging.deleteIfExists();
    }
  }

  void remove(RecentDeaths.Death death) throws IOException {
    directory().joinSegment(filename(death)).deleteIfExists();
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("saved-replays");
  }

  private static String filename(RecentDeaths.Death death) {
    return death.receivedAt + "_" + death.id + ".hcw";
  }
}
