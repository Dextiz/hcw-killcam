package se.sandr.killcam;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.runelite.client.util.Filepath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded, device-local storage for clips fetched from Recent deaths. */
final class DownloadedReplays {
  private static final Logger LOG = LoggerFactory.getLogger(DownloadedReplays.class);
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  private static final int LEGACY_WEEK_MAGIC = 0x48434334;
  private static final int MAGIC = 0x48434331; // HCC1
  private static final int DETAILS_MAGIC = 0x48434333;
  private static final int WEEK_MAGIC = 0x48434332; // HCC2, anchored to first publication
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final LongSupplier wallTime;

  DownloadedReplays(KillCamRuntime.PluginDirectory directory, LongSupplier wallTime) {
    this.pluginDirectory = directory;
    this.wallTime = wallTime;
  }

  static final class Entry {
    final UUID id;
    final long downloadedAt, receivedAt;
    final boolean week;
    boolean legacyDay, receiptTime;
    final String player;
    final boolean pk;
    final int revision;
    int kind = ReplayDetails.HCW, total;

    Entry(UUID id, long downloadedAt, long receivedAt, String player, boolean pk, int revision, boolean week) {
      this.week = week;
      this.id = id;
      this.downloadedAt = downloadedAt;
      this.receivedAt = receivedAt;
      this.player = player;
      this.pk = pk;
      this.revision = revision;
    }

    boolean available(long now) {
      return downloadedAt > 0 && downloadedAt <= now && remaining(now) > 0;
    }

    long remaining(long now) {
      if (legacyDay) return TimeUnit.DAYS.toMillis(1) - (now - downloadedAt);
      return ReplayNames.WEEK_MS - (now - Math.min(receivedAt, downloadedAt));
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
    if (receivedAt <= 0 || !entry.player.matches("[A-Za-z0-9 _-]{1,12}") || entry.revision == 0)
      throw new InvalidClip();
    return entry;
  }

  private static final class InvalidClip extends IOException {}

  List<Entry> load() throws IOException {
    Filepath folder = directory();
    if (!folder.exists()) return List.of();
    long now = wallTime.getAsLong();
    List<Entry> entries = new ArrayList<>();
    try (var files = folder.walk(1)) {
      for (var paths = files.iterator(); paths.hasNext(); ) {
        Filepath file = paths.next();
        UUID id = cachedId(file.getFileName());
        if (id == null || !file.isFile()) continue;
        Entry entry = null;
        try (var input = new DataInputStream(file.openInputStream())) {
          entry = header(id, input);
        } catch (InvalidClip | EOFException | java.io.UTFDataFormatException ignored) {
          // A partial or invalid cache file should not appear in the sidebar.
        }
        if (entry == null || !entry.available(now)) file.deleteIfExists();
        else entries.add(entry);
      }
    }
    entries.sort(Comparator.comparingLong((Entry entry) -> entry.downloadedAt).reversed()
        .thenComparing(entry -> entry.id));
    return List.copyOf(entries);
  }

  RecentDeaths.Death open(UUID id, ReplayArchiveClient.Entry remote) throws IOException {
    if (cachedId(filename(id)) == null) return null;
    Filepath file = directory().joinSegment(filename(id));
    if (!file.isFile()) return null;
    Entry entry;
    byte[] data;
    try (var input = new DataInputStream(file.openInputStream())) {
      entry = header(id, input);
      data = input.readNBytes(ReplayCodec.LIMIT + 1);
    } catch (InvalidClip | EOFException | java.io.UTFDataFormatException e) {
      file.deleteIfExists();
      return null;
    }
    long now = wallTime.getAsLong();
    if (!entry.available(now) || data.length < 2 || data.length > ReplayCodec.LIMIT
        || entry.week != ReplayDetails.week(data) || entry.kind != ReplayDetails.kind(data)) {
      file.deleteIfExists();
      return null;
    }
    if (remote != null && !entry.matches(remote)) return null;
    ReplayClip clip;
    try {
      clip = ReplayCodec.decode(data);
    } catch (IOException e) {
      file.deleteIfExists();
      return null;
    }
    if (!ReplayCodec.validRelayPayload(clip) || clip.revision != entry.revision
        || (clip.pkVictim != null) != entry.pk
        || !RecentDeaths.playerKey(clip.deceased()).equals(RecentDeaths.playerKey(entry.player))) {
      file.deleteIfExists();
      return null;
    }
    clip.fromRelay = true;
    clip.archiveTotalLevel = entry.total;
    long remaining = entry.remaining(now);
    return new RecentDeaths.Death(id, clip, data, entry.receivedAt, KillCamRuntime.now() + remaining, true);
  }

  CompletableFuture<RecentDeaths.Death> getOrDownload(ReplayArchiveClient.Entry entry, Executor files,
      Supplier<CompletableFuture<RecentDeaths.Death>> fetch) {
    return CompletableFuture.supplyAsync(() -> {
      try {
        return open(entry.favoriteId(), entry);
      } catch (IOException | java.io.UncheckedIOException e) {
        LOG.debug("Could not read the replay cache", e);
        return null;
      }
    }, files).thenCompose(cached -> cached != null ? CompletableFuture.completedFuture(cached)
        : fetch.get().thenApplyAsync(death -> {
          try {
            save(death);
          } catch (IOException | java.io.UncheckedIOException e) {
            LOG.debug("Could not cache the downloaded replay", e);
          }
          return death;
        }, files));
  }

  Entry save(RecentDeaths.Death death) throws IOException {
    if (!death.fromRelay || cachedId(filename(death.id)) == null
        || death.data.length == 0 || death.data.length > ReplayCodec.LIMIT)
      throw new IOException("Not a downloaded archive replay");
    Filepath folder = directory();
    folder.createDirectories();
    String name = filename(death.id);
    // Neither playing nor downloading late may restart the shared seven-day window.
    boolean week = ReplayDetails.week(death.data);
    if (death.receivedAt <= 0 || death.receivedAt <= wallTime.getAsLong() - RETENTION_MS) return null;
    if (open(death.id, new ReplayArchiveClient.Entry(death.id.getLeastSignificantBits(),
        death.receivedAt, death.displayName, death.revision, death.pk, 0, -1,death.kind)) != null) return null;
    long now = wallTime.getAsLong();
    var buffer = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(buffer)) {
      out.writeInt(week ? DETAILS_MAGIC : LEGACY_WEEK_MAGIC);
      out.writeLong(now);
      out.writeLong(death.receivedAt);
      out.writeUTF(death.displayName);
      out.writeBoolean(death.pk);
      out.writeShort(death.revision);
      // Older relays have a cursor but no publication timestamp on the live response.
      out.writeByte(death.kind | (death.estimatedTime ? 128 : 0));
      out.writeShort(death.filterTotal);
      out.write(death.data);
    }
    FavoriteReplays.writeAtomically(folder, name, buffer.toByteArray());
    Entry entry = new Entry(death.id,now,death.receivedAt,death.displayName,death.pk,death.revision,week);
    entry.kind = death.kind;
    entry.total = death.filterTotal;
    entry.receiptTime = death.estimatedTime;
    return entry;
  }
}
