package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.IntSupplier;
import lombok.RequiredArgsConstructor;
import okhttp3.*;

/** Requests archive metadata and fetches playable clips only on user action. */
final class ReplayArchiveClient implements AutoCloseable {
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  static final int PAGE_SIZE = 40;
  static final String HEADER = "HCW-History";
  private static final int PAGE_BYTES = PAGE_SIZE * 88;
  private static final Pattern PLAYER = Pattern.compile("[A-Za-z0-9 _-]{1,12}");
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

    /** Decode a published packet once; both network playback and disk playback use this boundary. */
    RecentDeaths.Death open(byte[] data, LongSupplier expiry, IntSupplier sources) throws IOException {
      ReplayClip clip = decodePublic(data);
      long remaining = expiry.getAsLong();
      if (remaining <= 0 || (sources.getAsInt() & clip.kind) == 0 || clip.kind != kind || clip.revision != revision
          || pk != (clip.pkVictim != null) || !RecentDeaths.playerKey(player).equals(RecentDeaths.playerKey(clip.deceased())))
        throw new IOException("Invalid or expired archived replay");
      clip.fromRelay = true;
      clip.archiveTotalLevel = total;
      return new RecentDeaths.Death(favoriteId(), clip, data, at, KillCamRuntime.now() + remaining, true);
    }

    UUID favoriteId() { return new UUID(0, id); }
    long expiresAt() { return at + RETENTION_MS; }
  }

  ReplayArchiveClient(OkHttpClient http, HttpUrl endpoint) {
    this.http = ReplayNetwork.timed(http, 10);
    this.endpoint = endpoint;
  }

  CompletableFuture<List<Entry>> page(Order order, Entry before) {
    if (sources == 0) return CompletableFuture.completedFuture(List.of());
    HttpUrl url = endpoint.newBuilder().addQueryParameter("history", before == null ? "0" : Long.toString(before.id))
        .addQueryParameter("sort", order.query)
        .addQueryParameter("rank", before == null ? "0" : Long.toString(before.rank(order))).build();
    return get(url, PAGE_BYTES, bytes -> bytes.length == 0 ? List.of()
        : parsePage(bytes, order, before).stream().filter(e -> (e.kind & sources) != 0)
            .collect(java.util.stream.Collectors.toList()));
  }

  static List<Entry> parsePage(byte[] bytes, Order order, Entry before) throws IOException {
    List<Entry> entries = new ArrayList<>();
    Set<Long> ids = new HashSet<>();
    long lastId = before == null ? Long.MAX_VALUE : before.id;
    long lastRank = before == null ? Long.MAX_VALUE : before.rank(order);
    try {
      for (String line : new String(bytes, StandardCharsets.US_ASCII).split("\n")) {
        String[] field = line.split("\t", -1);
        if ((field.length != 7 && field.length != 8) || entries.size() >= PAGE_SIZE) throw new IOException("Invalid history page");
        long id = Long.parseLong(field[0]), at = Long.parseLong(field[1]);
        int revision = Integer.parseInt(field[2]), total = Integer.parseInt(field[5]);
        long bank = Long.parseLong(field[6]);
        if (id <= 0 || !ids.add(id) || at <= 0 || at > Long.MAX_VALUE - RETENTION_MS
            || revision < 1 || revision > 65535 || !("1".equals(field[3]) || "0".equals(field[3]))
            || total < 0 || total > 3000 || bank < -1 || !validPlayer(field[4])) {
          throw new IOException("Invalid history entry");
        }
        int kind = field.length == 8 ? ReplayDetails.mask(field[7]) : ReplayDetails.HCW;
        if (!ReplayDetails.known(kind) || kind != ReplayDetails.HCW && "1".equals(field[3]))
          throw new IOException("Invalid death category");
        Entry entry = new Entry(id, at, field[4], revision, "1".equals(field[3]), total, bank,kind);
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

  static ReplayClip decodePublic(byte[] data) throws IOException {
    ReplayClip clip = ReplayCodec.decode(data);
    if (!ReplayCodec.validRelayPayload(clip)) throw new IOException("Invalid public replay payload");
    return clip;
  }

  static boolean validPlayer(String name) { return PLAYER.matcher(name).matches(); }

  static final class LowMemoryException extends IllegalStateException {}

  CompletableFuture<RecentDeaths.Death> download(Entry entry, BooleanSupplier lowMemory) {
    if (lowMemory.getAsBoolean()) return CompletableFuture.failedFuture(new LowMemoryException());
    HttpUrl url = endpoint.newBuilder().addQueryParameter("replay", Long.toString(entry.id)).build();
    return get(url, ReplayCodec.LIMIT, bytes -> {
      if (lowMemory.getAsBoolean()) throw new LowMemoryException();
      return entry.open(bytes, () -> Math.min(RETENTION_MS, entry.expiresAt() - System.currentTimeMillis()), () -> sources);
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

  private synchronized <T> CompletableFuture<T> get(HttpUrl url, int limit, Parse<T> parser) {
    return requests.request(http.newCall(ReplayRelay.request(url, sources).build()), value -> {
      ResponseBody body = value.body();
      int code = value.code();
      if (code == 408 || code >= 500 && code < 600) {
        String seconds = value.header("Retry-After", "0");
        // Leave nonnumeric or out-of-range server deadlines to a manual refresh.
        if (seconds.matches("[0-9]{1,6}"))
          throw new TemporaryFailure(new IOException("History unavailable: HTTP " + code),
              Integer.parseInt(seconds) * 1000);
      }
      if (!url.equals(value.request().url()) || code != 200
          || !"1".equals(value.header(HEADER)) || body == null || body.contentLength() > limit)
        throw new IOException("History unavailable: HTTP " + code);
      byte[] bytes;
      try {
        bytes = body.byteStream().readNBytes(limit + 1);
      } catch (IOException interrupted) {
        throw new TemporaryFailure(interrupted);
      }
      if (bytes.length > limit) throw new IOException("History response too large");
      return parser.read(bytes);
    }, TemporaryFailure::new);
  }

  @Override public synchronized void close() { requests.close(); }
}
