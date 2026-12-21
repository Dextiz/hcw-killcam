package se.sandr.killcam;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;

/** Stores starred clips and personal HCW replays in RuneLite's local plugin directory. */
@RequiredArgsConstructor
final class FavoriteReplays {
  private static final Logger LOG = LoggerFactory.getLogger(FavoriteReplays.class);
  private static final Pattern FILE = Pattern.compile("([0-9]{1,19})_([0-9a-f-]{36})\\.(hcw|temporary)");
  private final KillCamRuntime.PluginDirectory pluginDirectory;

  static final class Entry {
    final UUID id;
    final long receivedAt;
    final String displayName, ownerName;
    final boolean pk, fromRelay;
    boolean starred = true;

    boolean expired(long now) { return receivedAt <= now - ReplayNames.WEEK_MS; }
    final int ownTotal;
    final Delivery delivery;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this(id, receivedAt, displayName, pk, false);
    }

    Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay) {
      this(id, receivedAt, displayName, pk, fromRelay, Delivery.LOCAL, -1, null);
    }

    private Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay,
        Delivery delivery, int ownTotal, String ownerName) {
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
          && (delivery == Delivery.PRIVATE || delivery == Delivery.FAILED);
    }

    private String basename() { return receivedAt + "_" + id; }
  }

  synchronized List<Entry> load() throws IOException {
    return load(System.currentTimeMillis());
  }

  synchronized List<Entry> load(long now) throws IOException {
    Filepath folder = directory();
    if (!folder.exists()) return List.of();
    List<Entry> result = new ArrayList<>();
    scan(folder, now, result);
    result.sort(Comparator.comparingLong((Entry entry) -> entry.receivedAt).reversed());
    return result;
  }

  private static Entry readLabel(Filepath folder, UUID id, long at) throws IOException {
    Entry entry = metadata(folder, id, at);
    if (entry == null) entry = new Entry(id, at, null, false);
    entry.starred = !folder.joinSegment(entry.basename()+".temporary").isFile();
    return entry;
  }

  private static Entry metadata(Filepath folder, UUID id, long at) {
    Filepath label = folder.joinSegment(at + "_" + id + ".meta");
    try {
      if (label.exists()) {
        try (var input = label.openInputStream()) {
          byte[] bytes = input.readNBytes(129);
          if (bytes.length > 1 && bytes.length <= 128 && "DPdpVOK".indexOf(bytes[0]) >= 0) {
            String[] fields = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8).split("\n", 4);
            Delivery delivery = Delivery.LOCAL;
            if (fields.length >= 2) {
              for (Delivery state : Delivery.values())
                if (state != Delivery.SENDING && state.name().equals(fields[1])) delivery = state;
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
      return null; // Unreadable, not a missing or malformed legacy label.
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
    byte[] data = read(folder, entry, ".hcw", ReplayCodec.LOCAL_LIMIT);
    ReplayClip clip = ReplayCodec.decode(data);
    if (!entry.pk && entry.ownTotal > 0 && clip.name.equals(entry.displayName))
      clip.archiveTotalLevel = entry.ownTotal;
    clip.playedFingerprint = java.util.Arrays.hashCode(data);
    clip.fromRelay = entry.fromRelay && clip.deceased().equals(entry.displayName)
        && entry.pk == (clip.pkVictim != null) && ReplayCodec.validRelayPayload(clip);
    if (entry.displayName == null) {
      try {
        // The label may only have been locked during the sidebar scan.
        Entry current = metadata(folder, entry.id, entry.receivedAt);
        if (current != null && current.displayName == null)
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

  synchronized Entry save(Death death) throws IOException {
    Filepath folder = directory();
    folder.createDirectories();
    Entry entry = label(death);
    String basename = entry.basename();
    writeAtomically(folder, basename + ".hcw", death.data);
    if (death.trackSelection != null) writeAtomically(folder, basename + ".pk", death.trackSelection);
    writeLabel(folder, entry);
    folder.joinSegment(basename + ".temporary").deleteIfExists();
    return entry;
  }

  private static Entry label(Death death) {
    // An interrupted upload may be retried by hand. Never resume uploads on startup.
    Delivery state = death.delivery;
    if (state == Delivery.SENDING)
      state = death.ownTotal >= 0 ? Delivery.FAILED : Delivery.LOCAL;
    return new Entry(death.id, death.receivedAt, death.displayName, death.pk, death.fromRelay,
        state, death.ownTotal, death.ownerName);
  }

  synchronized Entry updateDelivery(Death death) throws IOException {
    return updateLabel(label(death));
  }

  synchronized Entry updateOwnDelivery(Entry entry, Delivery status) throws IOException {
    if (!entry.shareable()) return null;
    return updateLabel(new Entry(entry.id, entry.receivedAt, entry.displayName, entry.pk, false,
        status, entry.ownTotal, entry.ownerName));
  }

  private Entry updateLabel(Entry entry) throws IOException {
    Filepath folder = directory();
    if (entry.fromRelay || !folder.joinSegment(entry.basename() + ".hcw").isFile()) return null;
    entry.starred = !folder.joinSegment(entry.basename() + ".temporary").isFile();
    writeLabel(folder, entry);
    return entry;
  }

  private static void writeLabel(Filepath folder, Entry entry) throws IOException {
    String type = entry.fromRelay ? (entry.pk ? "p" : "d") : (entry.pk ? "P" : "D");
    String status = entry.delivery == null || entry.delivery == Delivery.LOCAL
        ? "" : "\n" + entry.delivery.name();
    if (entry.ownTotal >= 0) {
      type = entry.pk ? "K" : "O";
      status += "\n" + entry.ownTotal + (entry.pk ? "\n" + entry.ownerName : "");
    }
    writeAtomically(folder, entry.basename() + ".meta",
        (type + entry.displayName + status).getBytes(StandardCharsets.UTF_8));
  }

  static void writeAtomically(Filepath folder, String name, byte[] bytes) throws IOException {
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

  // Absence of the expiry marker means permanent. Pre-existing favorites stay permanent.
  synchronized void setStarred(Entry entry, boolean keep, long now) throws IOException {
    Filepath folder = directory();
    String base = entry.basename();
    if (!folder.joinSegment(base + ".hcw").isFile()) throw new IOException("Replay no longer available");
    if (keep) folder.joinSegment(base + ".temporary").deleteIfExists();
    else if (entry.expired(now)) remove(entry);
    else writeAtomically(folder, base + ".temporary", new byte[]{1});
  }

  synchronized boolean prune(long now) throws IOException {
    Filepath folder = directory();
    return folder.exists() && scan(folder, now, null);
  }

  // A prune-only pass needs the expiry markers, not every favorite's metadata.
  private boolean scan(Filepath folder, long now, List<Entry> result) throws IOException {
    boolean prune = result == null, changed = false;
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath path = paths.next();
        String name = path.getFileName();
        if (!name.endsWith(prune ? ".temporary" : ".hcw")) continue;
        var match = FILE.matcher(name);
        if (!match.matches()) continue;
        try {
          if (!path.isFile()) continue;
          UUID id = UUID.fromString(match.group(2));
          long at = Long.parseLong(match.group(1));
          if (prune) {
            Entry entry = new Entry(id, at, null, false);
            if (entry.expired(now) && name.equals(entry.basename() + ".temporary")) {
              remove(entry);
              changed = true;
            }
          } else {
            Entry entry = readLabel(folder, id, at);
            if (!entry.starred && entry.expired(now)) remove(entry);
            else result.add(entry);
          }
        } catch (IllegalArgumentException | IOException | UncheckedIOException e) {
          LOG.debug("Skipping invalid or unavailable saved replay", e);
        }
      }
    }
    return changed;
  }

  synchronized void remove(Entry entry) throws IOException {
    Filepath folder = directory();
    // A missing label may hide a PK. Always remove its tracks and delete the marker last.
    for (String extension : List.of(".hcw", ".meta", ".pk", ".temporary"))
      folder.joinSegment(entry.basename() + extension).deleteIfExists();
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("saved-replays");
  }

}
