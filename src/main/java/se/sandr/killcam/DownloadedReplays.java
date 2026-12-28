package se.sandr.killcam;

import java.io.*;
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

@RequiredArgsConstructor
final class DownloadedReplays {
  private static final Logger LOG = LoggerFactory.getLogger(DownloadedReplays.class);
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  private static final int LEGACY_WEEK_MAGIC = 0x48434334;
  private static final int MAGIC = 0x48434331;
  private static final int DETAILS_MAGIC = 0x48434333;
  private static final int WEEK_MAGIC = 0x48434332;
  private final ReplayFiles files;
  private final LongSupplier wallTime;

  DownloadedReplays(KillCamRuntime.PluginDirectory directory, LongSupplier wallTime) {
    this(new ReplayFiles(directory), wallTime);
  }

  @EqualsAndHashCode(callSuper = false)
  static final class Entry extends ReplayFiles.Identity {
    final long downloadedAt;
    final String player;
    final int revision;
    final boolean week;
    boolean legacyDay, receiptTime;
    int kind = ReplayDetails.HCW, total;

    Entry(UUID id, long downloadedAt, long receivedAt, String player, boolean pk, int revision, boolean week) {
      super(id, receivedAt, pk);
      this.downloadedAt = downloadedAt;
      this.player = player;
      this.revision = revision;
      this.week = week;
    }

    @EqualsAndHashCode.Include private UUID replayId() { return id; }
    @EqualsAndHashCode.Include private long publication() { return receivedAt; }
    @EqualsAndHashCode.Include private boolean kill() { return pk; }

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
      out.writeByte(kind | (receiptTime ? 128 : 0));
      out.writeShort(total);
    }

    boolean matches(ReplayArchiveClient.Entry remote) {
      return kind == remote.kind && id.equals(remote.favoriteId()) && pk == remote.pk
          && (receivedAt == remote.at || receiptTime && Math.abs(receivedAt - remote.at) <= RecentDeaths.MAX_CLIP_DELAY_MS)
          && revision == remote.revision
          && RecentDeaths.playerKey(player).equals(RecentDeaths.playerKey(remote.player));
    }

    boolean matches(Entry selected) {
      return (selected.total == 0 || selected.total == total) && receivedAt == selected.receivedAt
          && downloadedAt == selected.downloadedAt && week == selected.week && legacyDay == selected.legacyDay
          && receiptTime == selected.receiptTime && kind == selected.kind && revision == selected.revision
          && pk == selected.pk && id.equals(selected.id) && player.equals(selected.player);
    }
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
      file.deleteIfExists();
      return null;
    }
  }

  static Entry inspect(Filepath file, String name, long now) throws IOException {
    UUID id = cachedId(name);
    if (id == null) return null;
    return read(file, id, (entry, input) -> {
      if (!entry.available(now)) throw new InvalidClip();
      return entry;
    });
  }

  List<Entry> load() throws IOException {
    long now = wallTime.getAsLong();
    List<Entry> entries = files.listDownloaded(now);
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
    Filepath file = files.downloads().joinSegment(filename(id));
    files.forget(file);
    return read(file, id, (entry, input) -> {
      byte[] data = input.readNBytes(RealViewPacket.MAX_PACKET + 1);
      long now = wallTime.getAsLong();
      if (!entry.available(now) || data.length < 2 || data.length > RealViewPacket.MAX_PACKET) throw new InvalidClip();
      if (remote != null && !entry.matches(remote) || selected != null && !entry.matches(selected)) return null;
      try {
        Death death = entry.archiveEntry().open(data, () -> entry.remaining(now), () -> 7, entry.week);
        death.estimatedTime = entry.receiptTime;
        if (remote != null && death.filterTotal == 0) death.filterTotal = remote.total;
        return death;
      } catch (IOException invalid) {
        throw new InvalidClip();
      }
    });
  }

  CompletableFuture<Death> getOrDownload(ReplayArchiveClient.Entry entry, Executor files,
      Supplier<CompletableFuture<Death>> fetch) {
    return getOrDownload(entry, files, false, fetch);
  }

  CompletableFuture<Death> getOrDownload(ReplayArchiveClient.Entry entry, Executor files, boolean needCamera,
      Supplier<CompletableFuture<Death>> fetch) {
    return getOrDownload(entry, files, needCamera, null, fetch);
  }

  private static boolean extended(Death d) {
    byte[] view = d.playbackPov();
    return d.playbackScene() != null
        || d.data.length + (view == null ? 0 : RealViewPacket.PREFIX + view.length) > ReplayCodec.LIMIT;
  }

  static Death bestCopy(Death kept, Death other) {
    if (kept == null) return other;
    if (other == null || !kept.fromRelay || !other.fromRelay || !kept.id.equals(other.id)
        || Math.abs(kept.receivedAt - other.receivedAt) > RecentDeaths.MAX_CLIP_DELAY_MS) return kept;
    byte[] view = kept.playbackPov(), scene = kept.playbackScene();
    byte[] nextView = other.playbackPov(), nextScene = other.playbackScene();
    try {
      if (!Arrays.equals(kept.data, other.data)) {
        if (extended(kept) || !extended(other) || view != null && nextView == null) return kept;
        var packet = RealViewPacket.saved(other.data, nextView, nextScene);
        return Arrays.equals(kept.data, packet.compatibleBase()) ? other : kept;
      }
      boolean addsScene = scene == null && nextScene != null;
      boolean addsView = view == null && nextView != null;
      if (!addsScene && !addsView && (extended(kept) || !extended(other))) return kept;
      if ((scene == null || nextScene != null) && (view == null || nextView != null)) return other;
      var packet = RealViewPacket.saved(kept.data, addsView ? nextView : view, addsScene ? nextScene : scene);
      var merged = packet.entry(kept.id, packet.publicClip(), kept.receivedAt, kept.expiresAt, kept.visible);
      merged.filterTotal = kept.filterTotal == 0 ? other.filterTotal : kept.filterTotal;
      merged.estimatedTime = kept.estimatedTime;
      return merged;
    } catch (IOException invalid) {
      return kept;
    }
  }

  Death localCopy(ReplayArchiveClient.Entry entry, Death favorite) {
    if (favorite != null && favorite.playbackPov() != null && favorite.playbackScene() != null) return favorite;
    try {
      return bestCopy(favorite, open(entry.favoriteId(), entry));
    } catch (IOException | UncheckedIOException e) {
      LOG.debug("Could not read the replay cache", e);
    }
    return favorite;
  }

  CompletableFuture<Death> getOrDownload(ReplayArchiveClient.Entry entry, Executor files, boolean needCamera,
      Death favorite, Supplier<CompletableFuture<Death>> fetch) {
    return CompletableFuture.supplyAsync(() -> localCopy(entry, favorite), files).thenCompose(local -> {
      if (local != null) {
        boolean camera = needCamera && !entry.downloadedWithoutCamera && local.playbackPov() == null;
        boolean scene = entry.extended && !extended(local);
        if (!ReplayDetails.week(local.data) || !camera && !scene) return CompletableFuture.completedFuture(local);
      }
      var download = fetch.get().thenApplyAsync(received -> {
        Death death = bestCopy(local, received);
        if (local != null && death == local) return local;
        try {
          save(death);
        } catch (IOException | UncheckedIOException e) {
          LOG.debug("Could not cache the downloaded replay", e);
        }
        return death;
      }, files);
      return local == null ? download : download.exceptionally(error -> {
        if (error instanceof IOException || error.getCause() instanceof IOException) return local;
        throw new CompletionException(error);
      });
    });
  }

  Entry save(Death death) throws IOException {
    if (!death.fromRelay || cachedId(filename(death.id)) == null
        || death.data.length == 0 || death.data.length > ReplayCodec.LOCAL_LIMIT)
      throw new IOException("Not a downloaded archive replay");
    Filepath folder = files.downloads();
    folder.createDirectories();
    String name = filename(death.id);
    if (death.receivedAt <= 0 || death.receivedAt <= wallTime.getAsLong() - RETENTION_MS) return null;
    Entry entry = new Entry(death, wallTime.getAsLong());
    Death previous = open(death.id, entry.archiveEntry());
    if (previous != null) {
      Death best = bestCopy(previous, death);
      if (best == previous && !Arrays.equals(previous.data, death.data)) return null;
      Entry original = inspect(folder.joinSegment(name), name, wallTime.getAsLong());
      if (original == null || original.legacyDay || !original.matches(entry.archiveEntry())) return null;
      boolean upgrade = original.week && best != previous;
      if (original.total == 0 && entry.total > 0 && entry.total <= 3000) original.total = entry.total;
      else if (!upgrade) return null;
      death = upgrade ? best : previous;
      entry = original;
    }
    var buffer = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(buffer)) {
      entry.write(out);
      out.write(RealViewPacket.join(death.data, death.playbackPov(), death.playbackScene()));
    }
    files.write(folder, name, buffer.toByteArray());
    return entry;
  }
}
