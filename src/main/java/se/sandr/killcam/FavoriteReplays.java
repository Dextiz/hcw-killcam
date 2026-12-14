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
    final boolean pk, fromRelay;
    final RecentDeaths.Delivery delivery;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this(id, receivedAt, displayName, pk, false);
    }

    Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay) {
      this(id, receivedAt, displayName, pk, fromRelay, RecentDeaths.Delivery.LOCAL);
    }

    private Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay,
        RecentDeaths.Delivery delivery) {
      this.delivery = fromRelay ? null : delivery;
      this.fromRelay = fromRelay;
      this.id = id;
      this.receivedAt = receivedAt;
      this.displayName = displayName;
      this.pk = pk;
    }

    private String basename() { return receivedAt + "_" + id; }
  }

  synchronized List<Entry> load() throws IOException {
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
          if (bytes.length > 1 && bytes.length <= 128 && "DPdp".indexOf(bytes[0]) >= 0) {
            String[] fields = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8).split("\n", 2);
            RecentDeaths.Delivery delivery = RecentDeaths.Delivery.LOCAL;
            if (fields.length == 2) {
              for (RecentDeaths.Delivery state : RecentDeaths.Delivery.values())
                if (state != RecentDeaths.Delivery.SENDING && state.name().equals(fields[1])) delivery = state;
            }
            return new Entry(id, at, fields[0], bytes[0] == 'P' || bytes[0] == 'p',
                bytes[0] == 'p' || bytes[0] == 'd', delivery);
          }
        }
      }
    } catch (IOException e) {
      LOG.debug("Could not read a saved replay label", e);
    }
    return new Entry(id, at, null, false);
  }

  synchronized ReplayClip open(Entry entry) throws IOException {
    Filepath folder = directory();
    ReplayClip clip;
    try (var input = folder.joinSegment(entry.basename() + ".hcw").openInputStream()) {
      clip = ReplayCodec.decode(input.readNBytes(ReplayCodec.LOCAL_LIMIT + 1));
    }
    clip.fromRelay = entry.fromRelay && clip.deceased().equals(entry.displayName)
        && entry.pk == (clip.pkVictim != null) && ReplayCodec.validRelayPayload(clip);
    if (entry.displayName == null)
      writeLabel(folder, new Entry(entry.id, entry.receivedAt, clip.deceased(), clip.pkVictim != null));
    return clip;
  }

  synchronized void save(RecentDeaths.Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    String basename = death.receivedAt + "_" + death.id;
    writeAtomically(folder, basename + ".hcw", death.data);
    writeLabel(folder, label(death));
  }

  private static Entry label(RecentDeaths.Death death) {
    // A favorite is a local copy. Never restore an in-flight upload or its retry token.
    RecentDeaths.Delivery state = death.delivery;
    return new Entry(death.id, death.receivedAt, death.displayName, death.pk, death.fromRelay,
        state == RecentDeaths.Delivery.SENDING ? RecentDeaths.Delivery.LOCAL : state);
  }

  synchronized Entry updateDelivery(RecentDeaths.Death death) throws IOException {
    Entry entry = label(death);
    Filepath folder = directory();
    if (entry.fromRelay || !folder.joinSegment(entry.basename() + ".hcw").isFile()) return null;
    writeLabel(folder, entry);
    return entry;
  }

  private static void writeLabel(Filepath folder, Entry entry) {
    try {
      String type = entry.fromRelay ? (entry.pk ? "p" : "d") : (entry.pk ? "P" : "D");
      String status = entry.delivery == null || entry.delivery == RecentDeaths.Delivery.LOCAL
          ? "" : "\n" + entry.delivery.name();
      writeAtomically(folder, entry.basename() + ".meta",
          (type + entry.displayName + status).getBytes(StandardCharsets.UTF_8));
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

  synchronized void remove(Entry entry) throws IOException {
    Filepath folder = directory();
    folder.joinSegment(entry.basename() + ".hcw").deleteIfExists();
    folder.joinSegment(entry.basename() + ".meta").deleteIfExists();
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("saved-replays");
  }

}
