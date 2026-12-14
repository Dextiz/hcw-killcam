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

/** Stores starred clips and the player’s own confirmed HCW deaths in RuneLite's local plugin directory. */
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
    final int ownTotal;
    final RecentDeaths.Delivery delivery;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this(id, receivedAt, displayName, pk, false);
    }

    Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay) {
      this(id, receivedAt, displayName, pk, fromRelay, RecentDeaths.Delivery.LOCAL, -1);
    }

    private Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay,
        RecentDeaths.Delivery delivery, int ownTotal) {
      this.ownTotal = ownTotal;
      this.delivery = fromRelay ? null : delivery;
      this.fromRelay = fromRelay;
      this.id = id;
      this.receivedAt = receivedAt;
      this.displayName = displayName;
      this.pk = pk;
    }

    boolean shareable() {
      return ownTotal >= 0 && !fromRelay && !pk && displayName != null
          && (delivery == RecentDeaths.Delivery.PRIVATE || delivery == RecentDeaths.Delivery.FAILED);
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
          if (bytes.length > 1 && bytes.length <= 128 && "DPdpVO".indexOf(bytes[0]) >= 0) {
            String[] fields = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8).split("\n", 3);
            RecentDeaths.Delivery delivery = RecentDeaths.Delivery.LOCAL;
            if (fields.length >= 2) {
              for (RecentDeaths.Delivery state : RecentDeaths.Delivery.values())
                if (state != RecentDeaths.Delivery.SENDING && state.name().equals(fields[1])) delivery = state;
            }
            // Old favorites and unlabelled files are playable but never gain a Share button.
            int ownTotal = -1;
            if ((bytes[0] == 'V' || bytes[0] == 'O') && fields.length == 3 && fields[2].matches("[0-9]{1,4}")
                && Integer.parseInt(fields[2]) <= 3000) ownTotal = Integer.parseInt(fields[2]);
            return new Entry(id, at, fields[0], bytes[0] == 'P' || bytes[0] == 'p',
                bytes[0] == 'p' || bytes[0] == 'd', delivery, ownTotal);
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
    if (entry.displayName == null) {
      try {
        writeLabel(folder, new Entry(entry.id, entry.receivedAt, clip.deceased(), clip.pkVictim != null));
      } catch (IOException e) {
        LOG.debug("Could not cache a saved replay label", e);
      }
    }
    return clip;
  }

  synchronized ReplayClip openForSharing(Entry entry) throws IOException {
    Entry current = readLabel(directory(), entry.id, entry.receivedAt);
    if (!entry.shareable() || !current.shareable() || !entry.displayName.equals(current.displayName)
        || entry.ownTotal != current.ownTotal) throw new IOException("Saved death changed");
    ReplayClip clip = open(current);
    if (!clip.isOwnDeath() || !clip.name.equals(current.displayName))
      throw new IOException("Not a private HCW death");
    clip.archiveTotalLevel = current.ownTotal;
    return clip;
  }

  synchronized Entry save(RecentDeaths.Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    String basename = death.receivedAt + "_" + death.id;
    writeAtomically(folder, basename + ".hcw", death.data);
    Entry entry = label(death);
    writeLabel(folder, entry);
    return entry;
  }

  private static Entry label(RecentDeaths.Death death) {
    // An interrupted upload may be retried by hand. Never resume uploads on startup.
    RecentDeaths.Delivery state = death.delivery;
    if (state == RecentDeaths.Delivery.SENDING)
      state = death.ownTotal >= 0 ? RecentDeaths.Delivery.FAILED : RecentDeaths.Delivery.LOCAL;
    return new Entry(death.id, death.receivedAt, death.displayName, death.pk, death.fromRelay,
        state, death.ownTotal);
  }

  synchronized Entry updateDelivery(RecentDeaths.Death death) throws IOException {
    Entry entry = label(death);
    Filepath folder = directory();
    if (entry.fromRelay || !folder.joinSegment(entry.basename() + ".hcw").isFile()) return null;
    writeLabel(folder, entry);
    return entry;
  }

  synchronized Entry updateOwnDelivery(Entry entry, RecentDeaths.Delivery status) throws IOException {
    Filepath folder = directory();
    if (!entry.shareable() || !folder.joinSegment(entry.basename() + ".hcw").isFile()) return null;
    Entry updated = new Entry(entry.id, entry.receivedAt, entry.displayName, false, false, status, entry.ownTotal);
    writeLabel(folder, updated);
    return updated;
  }

  private static void writeLabel(Filepath folder, Entry entry) throws IOException {
    String type = entry.fromRelay ? (entry.pk ? "p" : "d") : (entry.pk ? "P" : "D");
    String status = entry.delivery == null || entry.delivery == RecentDeaths.Delivery.LOCAL
        ? "" : "\n" + entry.delivery.name();
    if (entry.ownTotal >= 0) {
      type = "O";
      status += "\n" + entry.ownTotal;
    }
    writeAtomically(folder, entry.basename() + ".meta",
        (type + entry.displayName + status).getBytes(StandardCharsets.UTF_8));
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
