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

/** Stores starred clips and personal HCW replays in RuneLite's local plugin directory. */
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
    final String displayName, ownerName;
    final boolean pk, fromRelay;
    final int ownTotal;
    final RecentDeaths.Delivery delivery;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this(id, receivedAt, displayName, pk, false);
    }

    Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay) {
      this(id, receivedAt, displayName, pk, fromRelay, RecentDeaths.Delivery.LOCAL, -1, null);
    }

    private Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay,
        RecentDeaths.Delivery delivery, int ownTotal, String ownerName) {
      this.ownerName = ownerName;
      this.ownTotal = ownTotal;
      this.delivery = fromRelay ? null : delivery;
      this.fromRelay = fromRelay;
      this.id = id;
      this.receivedAt = receivedAt;
      this.displayName = displayName;
      this.pk = pk;
    }

    boolean shareable() {
      return ownTotal >= 0 && !fromRelay && ownerName != null && displayName != null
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
          if (bytes.length > 1 && bytes.length <= 128 && "DPdpVOK".indexOf(bytes[0]) >= 0) {
            String[] fields = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8).split("\n", 4);
            RecentDeaths.Delivery delivery = RecentDeaths.Delivery.LOCAL;
            if (fields.length >= 2) {
              for (RecentDeaths.Delivery state : RecentDeaths.Delivery.values())
                if (state != RecentDeaths.Delivery.SENDING && state.name().equals(fields[1])) delivery = state;
            }
            // Old favorites and unlabelled files are playable but never gain a Share button.
            int ownTotal = -1;
            // K labels keep the victim as the display name and add the recording character last.
            boolean ownPk = bytes[0] == 'K';
            boolean ownDeath = bytes[0] == 'V' || bytes[0] == 'O';
            String owner = null;
            if ((ownPk && fields.length == 4 || ownDeath && fields.length == 3)
                && fields[2].matches("[0-9]{1,4}") && Integer.parseInt(fields[2]) <= 3000) {
              ownTotal = Integer.parseInt(fields[2]);
              owner = ownPk ? fields[3] : fields[0];
            }
            return new Entry(id, at, fields[0], ownPk || bytes[0] == 'P' || bytes[0] == 'p',
                bytes[0] == 'p' || bytes[0] == 'd', delivery, ownTotal, owner);
          }
        }
      }
    } catch (IOException e) {
      LOG.debug("Could not read a saved replay label", e);
    }
    return new Entry(id, at, null, false);
  }

  private static byte[] read(Filepath folder, Entry entry, String extension, int limit) throws IOException {
    try (var input = folder.joinSegment(entry.basename() + extension).openInputStream()) {
      return input.readNBytes(limit + 1);
    }
  }

  synchronized ReplayClip open(Entry entry) throws IOException {
    Filepath folder = directory();
    ReplayClip clip = ReplayCodec.decode(read(folder, entry, ".hcw", ReplayCodec.LOCAL_LIMIT));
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
    Filepath folder = directory();
    Entry current = readLabel(folder, entry.id, entry.receivedAt);
    if (!entry.shareable() || !current.shareable() || !entry.displayName.equals(current.displayName)
        || entry.pk != current.pk || !entry.ownerName.equals(current.ownerName)
        || entry.ownTotal != current.ownTotal || entry.delivery != current.delivery)
      throw new IOException("Saved replay changed");
    byte[] data = read(folder, current, ".hcw", ReplayCodec.LOCAL_LIMIT);
    ReplayClip clip = ReplayCodec.decode(data);
    if (!clip.isOwnRecording() || !clip.name.equals(current.ownerName)
        || (clip.pkVictim != null) != current.pk || !clip.deceased().equals(current.displayName))
      throw new IOException("Not a private HCW replay");
    // Keep the existing sidecar format. Older personal deaths have no selection file.
    if (current.pk || folder.joinSegment(current.basename() + ".pk").exists())
      SavedTracks.restore(clip, data, read(folder, current, ".pk", SavedTracks.LIMIT));
    clip.archiveTotalLevel = current.ownTotal;
    return clip;
  }

  synchronized Entry save(RecentDeaths.Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    String basename = death.receivedAt + "_" + death.id;
    writeAtomically(folder, basename + ".hcw", death.data);
    if (death.trackSelection != null) writeAtomically(folder, basename + ".pk", death.trackSelection);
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
        state, death.ownTotal, death.ownerName);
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
    Entry updated = new Entry(entry.id, entry.receivedAt, entry.displayName, entry.pk, false,
        status, entry.ownTotal, entry.ownerName);
    writeLabel(folder, updated);
    return updated;
  }

  private static void writeLabel(Filepath folder, Entry entry) throws IOException {
    String type = entry.fromRelay ? (entry.pk ? "p" : "d") : (entry.pk ? "P" : "D");
    String status = entry.delivery == null || entry.delivery == RecentDeaths.Delivery.LOCAL
        ? "" : "\n" + entry.delivery.name();
    if (entry.ownTotal >= 0) {
      type = entry.pk ? "K" : "O";
      status += "\n" + entry.ownTotal + (entry.pk ? "\n" + entry.ownerName : "");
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
    // A missing label may have hidden the fact that this was a PK.
    folder.joinSegment(entry.basename() + ".pk").deleteIfExists();
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("saved-replays");
  }

}
