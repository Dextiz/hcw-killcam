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
  static final long RETENTION_MS = TimeUnit.HOURS.toMillis(24);
  private static final int CAPACITY = 512;
  private static final int MAGIC = 0x48434331; // HCC1
  private final KillCamRuntime.PluginDirectory pluginDirectory;
  private final LongSupplier wallTime;

  DownloadedReplays(KillCamRuntime.PluginDirectory directory, LongSupplier wallTime) {
    this.pluginDirectory = directory;
    this.wallTime = wallTime;
  }

  static final class Entry {
    final UUID id;
    final long downloadedAt, receivedAt;
    final String player;
    final boolean pk;
    final int revision;

    Entry(UUID id, long downloadedAt, long receivedAt, String player, boolean pk, int revision) {
      this.id = id;
      this.downloadedAt = downloadedAt;
      this.receivedAt = receivedAt;
      this.player = player;
      this.pk = pk;
      this.revision = revision;
    }

    boolean available(long now) {
      return downloadedAt > 0 && downloadedAt <= now && now - downloadedAt < RETENTION_MS;
    }

    boolean matches(ReplayArchiveClient.Entry remote) {
      return id.equals(remote.favoriteId()) && receivedAt == remote.at && pk == remote.pk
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
    if (input.readInt() != MAGIC) throw new InvalidClip();
    long downloadedAt = input.readLong(), receivedAt = input.readLong();
    var entry = new Entry(id, downloadedAt, receivedAt, input.readUTF(),
        input.readBoolean(), input.readUnsignedShort());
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
    for (int i = CAPACITY; i < entries.size(); i++)
      folder.joinSegment(filename(entries.get(i).id)).deleteIfExists();
    return List.copyOf(entries.subList(0, Math.min(CAPACITY, entries.size())));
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
    if (!entry.available(now) || data.length > ReplayCodec.LIMIT) {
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
    long remaining = RETENTION_MS - (now - entry.downloadedAt);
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

  void save(RecentDeaths.Death death) throws IOException {
    if (!death.fromRelay || cachedId(filename(death.id)) == null
        || death.data.length == 0 || death.data.length > ReplayCodec.LIMIT)
      throw new IOException("Not a downloaded archive replay");
    Filepath folder = directory();
    folder.createDirectories();
    String name = filename(death.id);
    // Retention is counted from the first successful download, not the last play.
    if (open(death.id, new ReplayArchiveClient.Entry(death.id.getLeastSignificantBits(),
        death.receivedAt, death.displayName, death.revision, death.pk, 0, -1)) != null) return;
    var buffer = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(buffer)) {
      out.writeInt(MAGIC);
      out.writeLong(wallTime.getAsLong());
      out.writeLong(death.receivedAt);
      out.writeUTF(death.displayName);
      out.writeBoolean(death.pk);
      out.writeShort(death.revision);
      out.write(death.data);
    }
    FavoriteReplays.writeAtomically(folder, name, buffer.toByteArray());
  }
}
