package se.sandr.killcam;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.sandr.killcam.RecentDeaths.Death;
import se.sandr.killcam.RecentDeaths.Delivery;

@RequiredArgsConstructor
final class FavoriteReplays {
  private static final Logger LOG = LoggerFactory.getLogger(FavoriteReplays.class);
  private static final String VIEWED = "viewed-v1.bin";
  static final int VIEW_LIMIT = 4096;
  private static final Object VIEW_WRITES = new Object();
  private final Set<UUID> pendingViewed = new LinkedHashSet<>();
  private final ReplayFiles files;

  FavoriteReplays(KillCamRuntime.PluginDirectory directory) { this(new ReplayFiles(directory)); }

  synchronized Set<UUID> viewed() throws IOException {
    synchronized (VIEW_WRITES) {
      return readViewed(files.saved());
    }
  }

  private static Set<UUID> readViewed(Filepath folder) throws IOException {
    Set<UUID> ids = new LinkedHashSet<>();
    var file = folder.joinSegment(VIEWED);
    if (!file.isFile()) return ids;
    byte[] data = ReplayFiles.read(file, 16 * VIEW_LIMIT);
    if (data.length % 16 != 0 || data.length > 16 * VIEW_LIMIT) return ids;
    var buffer = ByteBuffer.wrap(data);
    while (buffer.hasRemaining()) ids.add(new UUID(buffer.getLong(), buffer.getLong()));
    return ids;
  }

  synchronized void markViewed(UUID id) throws IOException {
    pendingViewed.add(id);
    if (pendingViewed.size() > VIEW_LIMIT) pendingViewed.remove(pendingViewed.iterator().next());
    synchronized (VIEW_WRITES) {
      var folder = files.saved();
      folder.createDirectories();
      var lock = lockViewed(folder);
      try {
        Set<UUID> ids = readViewed(folder);
        if (ids.addAll(pendingViewed)) {
          while (ids.size() > VIEW_LIMIT) ids.remove(ids.iterator().next());
          var data = ByteBuffer.allocate(16 * ids.size());
          for (UUID key : ids) data.putLong(key.getMostSignificantBits()).putLong(key.getLeastSignificantBits());
          files.write(folder, VIEWED, data.array());
        }
        pendingViewed.clear();
      } finally { lock.deleteIfExists(); }
    }
  }

  private static Filepath lockViewed(Filepath folder) throws IOException {
    var lock = folder.joinSegment("viewed-v1.lock");
    try {
      lock.createDirectory();
    } catch (FileAlreadyExistsException busy) {
      try {
        if (!lock.isDirectory() || System.currentTimeMillis() - lock.getLastModifiedTime().toMillis() <= 120_000L)
          throw busy;
        lock.deleteIfExists();
      } catch (NoSuchFileException released) { }
      lock.createDirectory();
    }
    return lock;
  }

  CompletableFuture<Void> markViewed(UUID id, ScheduledExecutorService worker) {
    var done = new CompletableFuture<Void>();
    worker.execute(new Runnable() {
      int lockFailures, writeFailures;

      @Override public void run() {
        try {
          markViewed(id);
          done.complete(null);
        } catch (IOException | UncheckedIOException e) {
          if (e instanceof FileAlreadyExistsException ? ++lockFailures < 20 : ++writeFailures < 2)
            worker.schedule(this, Math.min(50, (lockFailures + writeFailures) * 5), TimeUnit.MILLISECONDS);
          else done.completeExceptionally(e);
        } catch (RuntimeException e) { done.completeExceptionally(e); }
      }
    });
    return done;
  }

  static final class Entry extends ReplayFiles.Identity {
    final String displayName, ownerName;
    final boolean fromRelay;
    boolean starred = true;
    private ReplayArchiveClient.Entry archiveSelection;

    final int ownTotal, publicTotal;
    final Delivery delivery;

    Entry(UUID id, long receivedAt, String displayName, boolean pk) {
      this(id, receivedAt, displayName, pk, false, Delivery.LOCAL, -1, null, 0);
    }

    private Entry(UUID id, long receivedAt, String displayName, boolean pk, boolean fromRelay,
        Delivery delivery, int ownTotal, String ownerName, int publicTotal) {
      super(id, receivedAt, pk);
      this.ownerName = ownerName;
      this.ownTotal = ownTotal;
      this.publicTotal = publicTotal;
      this.delivery = fromRelay ? null : delivery;
      this.fromRelay = fromRelay;
      this.displayName = displayName;
    }

    boolean shareable() {
      return ownTotal >= 0 && !fromRelay && ownerName != null && displayName != null
          && (delivery == Delivery.PRIVATE || delivery == Delivery.FAILED);
    }

    Entry selected(ReplayArchiveClient.Entry row) {
      if (!fromRelay) return this;
      Entry copy = new Entry(id, receivedAt, displayName, pk, true, null, -1, null, publicTotal);
      copy.starred = starred;
      copy.archiveSelection = row;
      return copy;
    }

  }

  synchronized List<Entry> load() throws IOException {
    return load(System.currentTimeMillis());
  }

  synchronized List<Entry> load(long now) throws IOException {
    List<Entry> result = files.listSaved(now);
    result.sort(Comparator.comparingLong((Entry entry) -> entry.receivedAt).reversed());
    return result;
  }

  static Entry readLabel(Filepath folder, UUID id, long at) throws IOException {
    Entry entry = metadata(folder, id, at);
    if (entry == null) entry = new Entry(id, at, null, false);
    entry.starred = starred(folder, entry);
    return entry;
  }

  private static boolean starred(Filepath folder, Entry entry) { return !entry.file(folder, ".temporary").isFile(); }

  private static Entry metadata(Filepath folder, UUID id, long at) {
    Filepath label = folder.joinSegment(at + "_" + id + ".meta");
    try {
      if (!label.exists()) return new Entry(id, at, null, false);
      byte[] bytes = ReplayFiles.read(label, 128);
      if (bytes.length > 1 && bytes.length <= 128 && "DPdpVOK".indexOf(bytes[0]) >= 0) {
        String[] fields = new String(bytes, 1, bytes.length - 1, StandardCharsets.UTF_8).split("\n", 4);
        Delivery delivery = fields.length >= 2 ? savedDelivery(fields[1]) : Delivery.LOCAL;
        int ownTotal = -1;
        boolean ownPk = bytes[0] == 'K', ownDeath = bytes[0] == 'V' || bytes[0] == 'O';
        String owner = null;
        if ((ownPk && fields.length == 4 || ownDeath && fields.length == 3)
            && fields[2].matches("[0-9]{1,4}") && Integer.parseInt(fields[2]) <= 3000) {
          ownTotal = Integer.parseInt(fields[2]);
          owner = ownPk ? fields[3] : fields[0];
        }
        int publicTotal = (bytes[0] == 'p' || bytes[0] == 'd') && fields.length == 3 && fields[2].matches("[0-9]{1,4}")
            && Integer.parseInt(fields[2]) <= 3000 ? Integer.parseInt(fields[2]) : 0;
        return new Entry(id, at, fields[0], ownPk || bytes[0] == 'P' || bytes[0] == 'p',
            bytes[0] == 'p' || bytes[0] == 'd', delivery, ownTotal, owner, publicTotal);
      }
    } catch (IOException e) {
      LOG.debug("Could not read a saved replay label", e);
      return null;
    }
    return new Entry(id, at, null, false);
  }

  private static Delivery savedDelivery(String value) {
    for (Delivery state : Delivery.values())
      if (state != Delivery.SENDING && state.name().equals(value)) return state;
    return Delivery.LOCAL;
  }

  private static byte[] read(Filepath folder, Entry entry, String extension, int limit) throws IOException {
    return ReplayFiles.read(entry.file(folder, extension), limit);
  }

  private static byte[] optional(Filepath folder, Entry entry, String ext, int limit) {
    try {
      return entry.file(folder, ext).isFile() ? read(folder, entry, ext, limit) : null;
    } catch (IOException | UncheckedIOException e) {
      LOG.debug("Saved replay component unavailable", e);
      return null;
    }
  }

  synchronized ReplayClip open(Entry entry) throws IOException {
    return decode(entry, false, true, true);
  }

  synchronized Death openShared(Entry entry) throws IOException {
    if (!entry.fromRelay) throw new IOException("Not a shared replay");
    Filepath folder = files.saved();
    byte[] data = read(folder, entry, ".hcw", ReplayCodec.LOCAL_LIMIT);
    var packet = RealViewPacket.saved(data, optional(folder, entry, ".pov", PovTrack.MAX_FILE),
        optional(folder, entry, ".planes", SavedInstances.LIMIT));
    ReplayClip clip = ReplayArchiveClient.decodePublic(packet);
    if (entry.pk != (clip.pkVictim != null) || !clip.deceased().equals(entry.displayName))
      throw new IOException("Saved replay changed");
    clip.archiveTotalLevel = entry.publicTotal;
    long remaining = RecentDeaths.RETENTION_MS;
    if (!starred(folder, entry)) {
      remaining = Math.min(remaining, ReplayNames.WEEK_MS - (System.currentTimeMillis() - entry.receivedAt));
      if (remaining <= 0) throw new IOException("Saved replay expired");
    }
    Death death = packet.entry(entry.id, clip, entry.receivedAt, KillCamRuntime.now() + remaining, true);
    if (entry.archiveSelection != null) entry.archiveSelection.select(death);
    return death;
  }

  synchronized ReplayClip openForSharing(Entry entry) throws IOException {
    return openForSharing(entry, false);
  }

  synchronized ReplayClip openForSharing(Entry entry, boolean includeView) throws IOException {
    return openForSharing(entry, includeView, false);
  }

  synchronized ReplayClip openForSharing(Entry entry, boolean includeView, boolean includeScene) throws IOException {
    return decode(entry, true, includeView, includeScene);
  }

  private ReplayClip decode(Entry selected, boolean sharing, boolean includeView, boolean includeScene) throws IOException {
    Filepath folder = files.saved();
    Entry entry = sharing ? readLabel(folder, selected.id, selected.receivedAt) : selected;
    if (sharing && (!selected.shareable() || !entry.shareable() || !selected.displayName.equals(entry.displayName)
        || selected.pk != entry.pk || !selected.ownerName.equals(entry.ownerName)
        || selected.ownTotal != entry.ownTotal || selected.delivery != entry.delivery))
      throw new IOException("Saved replay changed");
    byte[] data = read(folder, entry, ".hcw", ReplayCodec.LOCAL_LIMIT);
    ReplayClip clip = ReplayCodec.decode(data);
    if (sharing) {
      if (!clip.isOwnRecording() || !clip.name.equals(entry.ownerName)
          || (clip.pkVictim != null) != entry.pk || !clip.deceased().equals(entry.displayName))
        throw new IOException("Not a private HCW replay");
      if (entry.pk || entry.file(folder, ".pk").exists())
        SavedTracks.restore(clip, data, read(folder, entry, ".pk", SavedTracks.LIMIT));
      clip.archiveTotalLevel = entry.ownTotal;
    } else {
      if (!entry.pk && entry.ownTotal > 0 && clip.name.equals(entry.displayName))
        clip.archiveTotalLevel = entry.ownTotal;
      clip.playedFingerprint = Arrays.hashCode(data);
      clip.fromRelay = entry.fromRelay && clip.deceased().equals(entry.displayName)
          && entry.pk == (clip.pkVictim != null) && ReplayCodec.validRelayPayload(clip);
      if (entry.displayName == null) {
        try {
          Entry current = metadata(folder, entry.id, entry.receivedAt);
          if (current != null && current.displayName == null)
            writeLabel(folder, new Entry(entry.id, entry.receivedAt, clip.deceased(), clip.pkVictim != null));
        } catch (IOException e) {
          LOG.debug("Could not cache a saved replay label", e);
        }
      }
    }
    if (includeScene) {
      byte[] scene = optional(folder, entry, ".planes", SavedInstances.LIMIT);
      if (clip.fromRelay) SavedInstances.restoreShared(clip, data, scene);
      else if (!entry.fromRelay) SavedInstances.restore(clip, data, scene);
    }
    if (includeView) readView(folder, entry, data, clip);
    return clip;
  }

  private static void readView(Filepath folder, Entry entry, byte[] data, ReplayClip clip) {
    try {
      if (entry.file(folder, ".pov").isFile()) {
        clip.pov = PovTrack.playable(read(folder, entry, ".pov", PovTrack.MAX_FILE), data);
      }
    } catch (IOException | RuntimeException invalid) {
      LOG.warn("Real View data unavailable. Playing standard replay.");
    }
  }

  synchronized Entry save(Death death) throws IOException {
    Filepath folder = files.saved();
    folder.createDirectories();
    Entry entry = label(death);
    String basename = entry.basename();
    files.write(folder, basename + ".hcw", death.data);
    if (death.playbackScene() != null) {
      try {
        files.write(folder, basename + ".planes", death.playbackScene());
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Saving replay without supplemental instance map", e);
      }
    }
    byte[] pov = death.playbackPov();
    if (pov != null) {
      try {
        files.write(folder, basename + ".pov", pov);
      } catch (IOException | UncheckedIOException e) {
        LOG.warn("Real View track could not be saved, preserving standard replay.");
        death.localPov = null;
      }
    }
    if (death.trackSelection != null) files.write(folder, basename + ".pk", death.trackSelection);
    writeLabel(folder, entry);
    folder.joinSegment(basename + ".temporary").deleteIfExists();
    return entry;
  }

  private static Entry label(Death death) {
    Delivery state = death.delivery;
    if (state == Delivery.SENDING)
      state = death.ownTotal >= 0 ? Delivery.FAILED : Delivery.LOCAL;
    return new Entry(death.id, death.receivedAt, death.displayName, death.pk, death.fromRelay,
        state, death.ownTotal, death.ownerName, death.fromRelay ? death.filterTotal : 0);
  }

  synchronized Entry updateDelivery(Death death) throws IOException {
    return updateLabel(label(death));
  }

  synchronized Entry updateOwnDelivery(Entry entry, Delivery status) throws IOException {
    if (!entry.shareable()) return null;
    return updateLabel(new Entry(entry.id, entry.receivedAt, entry.displayName, entry.pk, false,
        status, entry.ownTotal, entry.ownerName, 0));
  }

  private Entry updateLabel(Entry entry) throws IOException {
    Filepath folder = files.saved();
    if (entry.fromRelay || !entry.file(folder, ".hcw").isFile()) return null;
    entry.starred = starred(folder, entry);
    writeLabel(folder, entry);
    return entry;
  }

  private void writeLabel(Filepath folder, Entry entry) throws IOException {
    String type = entry.fromRelay ? (entry.pk ? "p" : "d") : (entry.pk ? "P" : "D");
    String status = entry.delivery == null || entry.delivery == Delivery.LOCAL
        ? "" : "\n" + entry.delivery.name();
    if (entry.ownTotal >= 0) {
      type = entry.pk ? "K" : "O";
      status += "\n" + entry.ownTotal + (entry.pk ? "\n" + entry.ownerName : "");
    } else if (entry.publicTotal > 0) status = "\n\n" + entry.publicTotal;
    files.write(folder, entry.basename() + ".meta",
        (type + entry.displayName + status).getBytes(StandardCharsets.UTF_8));
  }

  synchronized void setStarred(Entry entry, boolean keep, long now) throws IOException {
    Filepath folder = files.saved();
    if (!entry.file(folder, ".hcw").isFile()) throw new IOException("Replay no longer available");
    if (keep) entry.file(folder, ".temporary").deleteIfExists();
    else if (entry.expired(now)) remove(entry);
    else files.write(folder, entry.basename() + ".temporary", new byte[]{1});
  }

  synchronized boolean prune(long now) throws IOException { return files.pruneSaved(now); }

  synchronized void remove(Entry entry) throws IOException { files.removeSaved(files.saved(), entry); }
}
