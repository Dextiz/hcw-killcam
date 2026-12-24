package se.sandr.killcam;

import java.io.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.sandr.killcam.RecentDeaths.Death;

/** Bounded, device-local storage for clips fetched from Recent deaths. */
@RequiredArgsConstructor
final class DownloadedReplays {
  private static final Logger LOG = LoggerFactory.getLogger(DownloadedReplays.class);
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  private static final int LEGACY_WEEK_MAGIC = 0x48434334;
  private static final int MAGIC = 0x48434331; // HCC1
  private static final int DETAILS_MAGIC = 0x48434333;
  private static final int WEEK_MAGIC = 0x48434332; // HCC2, anchored to first publication
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final LongSupplier wallTime;

  // Only the file worker accesses the index. It never authorizes playback or deletion.
  private Map<Filepath, Entry> index = new HashMap<>();
  private long checkedAt;

  @RequiredArgsConstructor
  @EqualsAndHashCode
  static final class Entry {
    final UUID id;
    final long downloadedAt, receivedAt;
    final String player;
    final boolean pk;
    final int revision;
    final boolean week;
    boolean legacyDay, receiptTime;
    int kind = ReplayDetails.HCW, total;

    @EqualsAndHashCode.Exclude private FileTime modified;
    @EqualsAndHashCode.Exclude private long size;

    boolean available(long now) {
      return downloadedAt > 0 && downloadedAt <= now && remaining(now) > 0;
    }

    long remaining(long now) {
      if (legacyDay) return TimeUnit.DAYS.toMillis(1) - (now - downloadedAt);
      return ReplayNames.WEEK_MS - (now - Math.min(receivedAt, downloadedAt));
    }

    private Entry(Death death, long now) {
      this(death.id, now, death.receivedAt, death.displayName, death.pk, death.revision, ReplayDetails.week(death.data));
      kind = death.kind;
      total = death.filterTotal;
      receiptTime = death.estimatedTime;
    }

    ReplayArchiveClient.Entry archiveEntry() {
      return new ReplayArchiveClient.Entry(id.getLeastSignificantBits(), receivedAt, player, revision, pk, total, -1, kind);
    }

    void write(DataOutputStream out) throws IOException {
      out.writeInt(week ? DETAILS_MAGIC : LEGACY_WEEK_MAGIC);
      out.writeLong(downloadedAt);
      out.writeLong(receivedAt);
      out.writeUTF(player);
      out.writeBoolean(pk);
      out.writeShort(revision);
      // Older relays have a cursor but no publication timestamp on the live response.
      out.writeByte(kind | (receiptTime ? 128 : 0));
      out.writeShort(total);
    }

    boolean matches(ReplayArchiveClient.Entry remote) {
      return kind == remote.kind && id.equals(remote.favoriteId()) && pk == remote.pk
          && (receivedAt == remote.at || receiptTime && Math.abs(receivedAt-remote.at) <= 90_000)
          && revision == remote.revision
          && RecentDeaths.playerKey(player).equals(RecentDeaths.playerKey(remote.player));
    }
  }

  private Filepath directory() throws IOException {
    return pluginDirectory.get().joinSegment("downloaded-replays");
  }

  private static String filename(UUID id) { return id + ".hcc"; }

  private static UUID cachedId(String filename) {
    if (filename.length() != 40 || !filename.endsWith(".hcc")) return null;
    try {
      UUID id = UUID.fromString(filename.substring(0, 36));
      return filename(id).equals(filename) && id.getMostSignificantBits() == 0
          && id.getLeastSignificantBits() > 0 ? id : null;
    } catch (IllegalArgumentException ignored) {
      return null;
    }
  }

  private static Entry header(UUID id, DataInputStream input) throws IOException {
    int format = input.readInt();
    if (format != MAGIC && format != WEEK_MAGIC && format != DETAILS_MAGIC && format != LEGACY_WEEK_MAGIC) throw new InvalidClip();
    long downloadedAt = input.readLong(), receivedAt = input.readLong();
    var entry = new Entry(id, downloadedAt, receivedAt, input.readUTF(),
        input.readBoolean(), input.readUnsignedShort(), format == WEEK_MAGIC || format == DETAILS_MAGIC);
    entry.legacyDay = format == MAGIC;
    if (format == DETAILS_MAGIC || format == LEGACY_WEEK_MAGIC) {
      int flags = input.readUnsignedByte();
      entry.receiptTime = (flags & 128) != 0;
      entry.kind = flags & 127;
      entry.total = input.readUnsignedShort();
      if (!ReplayDetails.known(entry.kind) || entry.total > 3000) throw new InvalidClip();
    }
    if (receivedAt <= 0 || !ReplayArchiveClient.validPlayer(entry.player) || entry.revision == 0)
      throw new InvalidClip();
    return entry;
  }

  private static final class InvalidClip extends IOException {}

  @FunctionalInterface interface Read<T> {
    T value(Entry entry, DataInputStream input) throws IOException;
  }

  private static <T> T read(Filepath file, UUID id, Read<T> operation) throws IOException {
    if (!file.isFile()) return null;
    try (var input = new DataInputStream(file.openInputStream())) {
      return operation.value(header(id, input), input);
    } catch (InvalidClip | EOFException | UTFDataFormatException invalid) {
      // Only a known invalid format or a confirmed expiry allows automatic removal.
      file.deleteIfExists();
      return null;
    }
  }

  private Entry inspect(Filepath file, UUID id, long now) throws IOException {
    var modified = file.getLastModifiedTime();
    long size = file.size();
    Entry cached = index.get(file);
    if (cached != null && cached.available(now) && size == cached.size && modified.equals(cached.modified)) return cached;
    // Reread even an apparently expired file: a different client may have replaced it.
    return read(file, id, (entry, input) -> {
      if (!entry.available(now)) throw new InvalidClip();
      entry.modified = modified;
      entry.size = size;
      return entry;
    });
  }

  List<Entry> load() throws IOException {
    Filepath folder = directory();
    long now = wallTime.getAsLong();
    // Recover from external replacements with identical file timestamps and sizes.
    if (now < checkedAt || now - checkedAt >= TimeUnit.MINUTES.toMillis(30)) {
      index.clear();
      checkedAt = now;
    }
    Map<Filepath, Entry> next = new HashMap<>();
    ReplayFiles.scan(folder, (file, name) -> {
      UUID id = cachedId(name);
      if (id != null && file.isFile()) {
        Entry entry = inspect(file, id, now);
        if (entry != null) next.put(file, entry);
      }
      return false;
    });
    index = next;
    List<Entry> entries = new ArrayList<>(next.values());
    entries.sort(Comparator.comparingLong((Entry entry) -> entry.downloadedAt).reversed()
        .thenComparing(entry -> entry.id));
    return List.copyOf(entries);
  }

  Death open(Entry selected) throws IOException {
    return open(selected.id, null, selected);
  }

  Death open(UUID id, ReplayArchiveClient.Entry remote) throws IOException {
    return open(id, remote, null);
  }

  private Death open(UUID id, ReplayArchiveClient.Entry remote, Entry selected) throws IOException {
    if (cachedId(filename(id)) == null) return null;
    Filepath file = directory().joinSegment(filename(id));
    index.remove(file);
    return read(file, id, (entry, input) -> {
      byte[] data = input.readNBytes(ReplayCodec.LIMIT + 1);
      long now = wallTime.getAsLong();
      if (!entry.available(now) || data.length < 2 || data.length > ReplayCodec.LIMIT
          || entry.week != ReplayDetails.week(data) || entry.kind != ReplayDetails.kind(data)) throw new InvalidClip();
      if (remote != null && !entry.matches(remote) || selected != null && !entry.equals(selected)) return null;
      try {
        return entry.archiveEntry().open(data, () -> entry.remaining(now), () -> 7);
      } catch (IOException invalid) {
        throw new InvalidClip();
      }
    });
  }

  CompletableFuture<Death> getOrDownload(ReplayArchiveClient.Entry entry, Executor files,
      Supplier<CompletableFuture<Death>> fetch) {
    return CompletableFuture.supplyAsync(() -> {
      try {
        return open(entry.favoriteId(), entry);
      } catch (IOException | UncheckedIOException e) {
        LOG.debug("Could not read the replay cache", e);
        return null;
      }
    }, files).thenCompose(cached -> cached != null ? CompletableFuture.completedFuture(cached)
        : fetch.get().thenApplyAsync(death -> {
          try {
            save(death);
          } catch (IOException | UncheckedIOException e) {
            LOG.debug("Could not cache the downloaded replay", e);
          }
          return death;
        }, files));
  }

  Entry save(Death death) throws IOException {
    if (!death.fromRelay || cachedId(filename(death.id)) == null
        || death.data.length == 0 || death.data.length > ReplayCodec.LIMIT)
      throw new IOException("Not a downloaded archive replay");
    Filepath folder = directory();
    folder.createDirectories();
    String name = filename(death.id);
    // Neither playing nor downloading late may restart the shared seven-day window.
    if (death.receivedAt <= 0 || death.receivedAt <= wallTime.getAsLong() - RETENTION_MS) return null;
    if (open(death.id, new ReplayArchiveClient.Entry(death.id.getLeastSignificantBits(),
        death.receivedAt, death.displayName, death.revision, death.pk, 0, -1, death.kind)) != null) return null;
    Entry entry = new Entry(death, wallTime.getAsLong());
    var buffer = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(buffer)) {
      entry.write(out);
      out.write(death.data);
    }
    ReplayFiles.write(folder, name, buffer.toByteArray());
    return entry;
  }
}
