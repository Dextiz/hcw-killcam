package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.IntSupplier;
import lombok.RequiredArgsConstructor;
import okhttp3.*;

final class ReplayArchiveClient implements AutoCloseable {
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  static final int PAGE_SIZE = 40;
  static final String HEADER = "HCW-History";
  private static final int PAGE_BYTES = PAGE_SIZE * 96;
  private final OkHttpClient http;
  private final HttpUrl endpoint;
  private final ReplayNetwork.Scope requests = new ReplayNetwork.Scope();
  volatile int sources = ReplayDetails.HCW;

  @RequiredArgsConstructor
  enum Order {
    NEWEST("newest", "Newest"), TOTAL("total", "Highest total"), BANK("bank", "Highest bank value");

    final String query;
    private final String label;

    @Override public String toString() { return label; }
  }

  @RequiredArgsConstructor
  static final class Entry {
    final long id, at;
    final String player;
    final int revision;
    final boolean pk;
    final int total;
    final long bank;
    final int kind;
    volatile boolean downloadedWithoutCamera;
    volatile boolean extended;

    Entry(long id, long at, String player, int revision, boolean pk, int total, long bank) {
      this(id,at,player,revision,pk,total,bank,ReplayDetails.HCW);
    }

    long rank(Order order) {
      switch (order) {
        case TOTAL: return total == 0 ? -1 : total;
        case BANK: return bank;
        default: return 0;
      }
    }

    RecentDeaths.Death open(byte[] data, LongSupplier expiry, IntSupplier sources, Boolean week) throws IOException {
      RealViewPacket packet = RealViewPacket.received(data);
      if (week != null && (week != ReplayDetails.week(packet.base) || kind != ReplayDetails.kind(packet.base)))
        throw new IOException("Cached replay does not match its header");
      ReplayClip clip = decodePublic(packet);
      long remaining = expiry.getAsLong();
      if (remaining <= 0 || (sources.getAsInt() & clip.kind) == 0 || clip.kind != kind || clip.revision != revision
          || pk != (clip.pkVictim != null) || !RecentDeaths.playerKey(player).equals(RecentDeaths.playerKey(clip.deceased())))
        throw new IOException("Invalid or expired archived replay");
      clip.archiveTotalLevel = total;
      return packet.entry(favoriteId(), clip, at, KillCamRuntime.now() + remaining, true);
    }

    UUID favoriteId() { return new UUID(0, id); }
    long expiresAt() { return at + RETENTION_MS; }

    void select(RecentDeaths.Death death) {
      if (death.fromRelay && death.id.equals(favoriteId()) && death.revision == revision && pk == death.pk
          && death.kind == kind && death.player.equals(RecentDeaths.playerKey(player))
          && Math.abs(at - death.receivedAt) <= RecentDeaths.MAX_CLIP_DELAY_MS) {
        death.archiveSelection = this;
        if (death.filterTotal == 0) death.filterTotal = total;
      }
    }
  }

  ReplayArchiveClient(OkHttpClient http, HttpUrl endpoint) {
    this.http = ReplayNetwork.timed(http, 10);
    this.endpoint = endpoint;
  }

  CompletableFuture<List<Entry>> nearby(Entry selected) {
    long before = Math.min(Long.MAX_VALUE - PAGE_SIZE / 2, selected.id) + PAGE_SIZE / 2;
    return page(Order.NEWEST, new Entry(before, selected.at, selected.player, selected.revision,
        selected.pk, selected.total, selected.bank));
  }

  CompletableFuture<List<Entry>> page(Order order, Entry before) {
    return listing(order, before).thenApply(page -> page.entries);
  }

  @RequiredArgsConstructor
  static final class Page {
    static final Page EMPTY = new Page(List.of(), null);
    final List<Entry> entries;
    final Entry next;
  }

  CompletableFuture<Page> listing(Order order, Entry before) {
    if (sources == 0) return CompletableFuture.completedFuture(Page.EMPTY);
    HttpUrl url = endpoint.newBuilder().addQueryParameter("history", before == null ? "0" : Long.toString(before.id))
        .addQueryParameter("sort", order.query)
        .addQueryParameter("rank", before == null ? "0" : Long.toString(before.rank(order))).build();
    return get(url, PAGE_BYTES, bytes -> {
      if (bytes.length == 0) return Page.EMPTY;
      List<Entry> page = parsePage(bytes, order, before);
      Entry next = page.size() == PAGE_SIZE ? page.get(PAGE_SIZE - 1) : null;
      return new Page(page.stream().filter(e -> (e.kind & sources) != 0)
          .collect(java.util.stream.Collectors.toList()), next);
    });
  }

  static List<Entry> parsePage(byte[] bytes, Order order, Entry before) throws IOException {
    List<Entry> entries = new ArrayList<>();
    Set<Long> ids = new HashSet<>();
    long lastId = before == null ? Long.MAX_VALUE : before.id;
    long lastRank = before == null ? Long.MAX_VALUE : before.rank(order);
    try {
      for (String line : new String(bytes, StandardCharsets.US_ASCII).split("\n")) {
        String[] field = line.split("\t", -1);
        if (field.length < 7 || field.length > 9 || field.length == 9 && !"1".equals(field[8])
            || entries.size() >= PAGE_SIZE) throw new IOException("Invalid history page");
        long id = Long.parseLong(field[0]), at = Long.parseLong(field[1]);
        int revision = Integer.parseInt(field[2]), total = Integer.parseInt(field[5]);
        long bank = Long.parseLong(field[6]);
        if (id <= 0 || !ids.add(id) || at <= 0 || at > Long.MAX_VALUE - RETENTION_MS
            || revision < 1 || revision > 65535 || !("1".equals(field[3]) || "0".equals(field[3]))
            || total < 0 || total > 3000 || bank < -1 || !validPlayer(field[4])) {
          throw new IOException("Invalid history entry");
        }
        int kind = field.length >= 8 ? ReplayDetails.mask(field[7]) : ReplayDetails.HCW;
        if (!ReplayDetails.known(kind) || kind != ReplayDetails.HCW && "1".equals(field[3]))
          throw new IOException("Invalid death category");
        Entry entry = new Entry(id, at, field[4], revision, "1".equals(field[3]), total, bank,kind);
        entry.extended = field.length == 9;
        long rank = entry.rank(order);
        if (rank > lastRank || (rank == lastRank && id >= lastId)) throw new IOException("Unsorted history page");
        entries.add(entry);
        lastId = id;
        lastRank = rank;
      }
    } catch (NumberFormatException invalid) {
      throw new IOException("Invalid history entry", invalid);
    }
    return List.copyOf(entries);
  }

  static ReplayClip decodePublic(RealViewPacket packet) throws IOException {
    return packet.publicClip();
  }

  static boolean validPlayer(String name) { return ReplayNames.valid(name); }

  static final class LowMemoryException extends IllegalStateException {}

  CompletableFuture<RecentDeaths.Death> download(Entry entry, BooleanSupplier lowMemory) {
    if (lowMemory.getAsBoolean()) return CompletableFuture.failedFuture(new LowMemoryException());
    HttpUrl url = endpoint.newBuilder().addQueryParameter("replay", Long.toString(entry.id)).build();
    return get(url, RealViewPacket.MAX_PACKET, bytes -> {
      if (lowMemory.getAsBoolean()) throw new LowMemoryException();
      var replay = entry.open(bytes, () -> Math.min(RETENTION_MS, entry.expiresAt() - System.currentTimeMillis()), () -> sources, null);
      entry.extended = RealViewPacket.expanded(bytes);
      entry.downloadedWithoutCamera = replay.playbackPov() == null
          && (replay.data.length == bytes.length || RealViewPacket.expanded(bytes) && !RealViewPacket.hasSceneCamera(bytes));
      return replay;
    });
  }

  static final class TemporaryFailure extends IOException {
    final int minimumDelay;
    TemporaryFailure(IOException cause) { this(cause, 0); }
    TemporaryFailure(IOException cause, int minimumDelay) {
      super(cause);
      this.minimumDelay = minimumDelay;
    }
  }

  @FunctionalInterface interface Parse<T> { T read(byte[] bytes) throws IOException; }

  private synchronized <T> CompletableFuture<T> get(HttpUrl url, int limit, Parse<T> parse) {
    var request = ReplayRelay.request(url, sources);
    if (url.queryParameter("history") != null) request.header(RealViewPacket.INDEX_HEADER, "1");
    return requests.request(http.newCall(request.build()), value -> {
      ResponseBody body = value.body();
      int code = value.code();
      if (code == 408 || code >= 500 && code < 600) {
        int delay = ReplayNetwork.retryAfterMillis(value);
        if (delay >= 0) throw new TemporaryFailure(new IOException("History unavailable: HTTP " + code), delay);
      }
      int allowed = limit == RealViewPacket.MAX_PACKET && !"1".equals(value.header(RealViewPacket.SCENE_HEADER))
          ? ReplayCodec.LIMIT : limit;
      if (!url.equals(value.request().url()) || code != 200
          || !"1".equals(value.header(HEADER)) || body == null || body.contentLength() > allowed)
        throw new IOException("History unavailable: HTTP " + code);
      byte[] bytes;
      try {
        bytes = body.byteStream().readNBytes(allowed + 1);
      } catch (IOException interrupted) {
        throw new TemporaryFailure(interrupted);
      }
      if (bytes.length > allowed || allowed != limit && RealViewPacket.expanded(bytes))
        throw new IOException("Invalid history response size or format");
      return bytes;
    }, TemporaryFailure::new).thenApply(bytes -> {
      try {
        return parse.read(bytes);
      } catch (IOException e) {
        throw new CompletionException(e);
      }
    });
  }

  @Override public synchronized void close() { requests.close(); }
}
