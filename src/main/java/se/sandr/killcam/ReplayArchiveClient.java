package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Requests archive metadata and fetches playable clips only on user action. */
final class ReplayArchiveClient implements AutoCloseable {
  static final long RETENTION_MS = ReplayNames.WEEK_MS;
  static final int PAGE_SIZE = 40;
  static final String HEADER = "HCW-History";
  private static final int PAGE_BYTES = PAGE_SIZE * 88;
  private static final Pattern PLAYER = Pattern.compile("[A-Za-z0-9 _-]{1,12}");
  private final OkHttpClient http;
  private final HttpUrl endpoint;
  private final Set<Call> requests = new HashSet<>();
  volatile int sources = ReplayDetails.HCW;
  private boolean closed;

  enum Order {
    NEWEST("newest", "Newest"), TOTAL("total", "Highest total"), BANK("bank", "Highest bank value");

    final String query;
    private final String label;

    Order(String query, String label) {
      this.query = query;
      this.label = label;
    }

    @Override public String toString() { return label; }
  }

  static final class Entry {
    final long id, at;
    final String player;
    final int revision, total, kind;
    final long bank;
    final boolean pk;

    Entry(long id, long at, String player, int revision, boolean pk, int total, long bank) {
      this(id,at,player,revision,pk,total,bank,ReplayDetails.HCW);
    }

    Entry(long id, long at, String player, int revision, boolean pk, int total, long bank,int kind) {
      this.kind = kind;
      this.id = id;
      this.at = at;
      this.player = player;
      this.revision = revision;
      this.pk = pk;
      this.total = total;
      this.bank = bank;
    }

    long rank(Order order) {
      switch (order) {
        case TOTAL: return total == 0 ? -1 : total;
        case BANK: return bank;
        default: return 0;
      }
    }

    UUID favoriteId() { return new UUID(0, id); }
    long expiresAt() { return at + RETENTION_MS; }
  }

  ReplayArchiveClient(OkHttpClient http, HttpUrl endpoint) {
    this.http = http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build();
    this.endpoint = endpoint;
  }

  CompletableFuture<List<Entry>> page(Order order, Entry before) {
    if (sources == 0) return CompletableFuture.completedFuture(List.of());
    HttpUrl url = endpoint.newBuilder().addQueryParameter("history", before == null ? "0" : Long.toString(before.id))
        .addQueryParameter("sort", order.query)
        .addQueryParameter("rank", before == null ? "0" : Long.toString(before.rank(order))).build();
    return get(url, PAGE_BYTES).thenApply(bytes -> {
      if (bytes.length == 0) return List.of();
      try {
        List<Entry> page = parsePage(bytes, order, before);
        return page.stream().filter(e -> (e.kind & sources) != 0).collect(java.util.stream.Collectors.toList());
      } catch (IOException e) {
        throw new java.util.concurrent.CompletionException(e);
      }
    });
  }

  static List<Entry> parsePage(byte[] bytes, Order order, Entry before) throws IOException {
    List<Entry> entries = new ArrayList<>();
    long lastId = before == null ? Long.MAX_VALUE : before.id;
    long lastRank = before == null ? Long.MAX_VALUE : before.rank(order);
    try {
      for (String line : new String(bytes, StandardCharsets.US_ASCII).split("\n")) {
        String[] field = line.split("\t", -1);
        if ((field.length != 7 && field.length != 8) || entries.size() >= PAGE_SIZE) throw new IOException("Invalid history page");
        long id = Long.parseLong(field[0]), at = Long.parseLong(field[1]);
        int revision = Integer.parseInt(field[2]), total = Integer.parseInt(field[5]);
        long bank = Long.parseLong(field[6]);
        if (id <= 0 || at <= 0 || at > Long.MAX_VALUE - RETENTION_MS
            || revision < 1 || revision > 65535 || !("1".equals(field[3]) || "0".equals(field[3]))
            || total < 0 || total > 3000 || bank < -1 || !PLAYER.matcher(field[4]).matches()) {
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

  static final class LowMemoryException extends IllegalStateException {}

  CompletableFuture<RecentDeaths.Death> download(Entry entry, BooleanSupplier lowMemory) {
    if (lowMemory.getAsBoolean()) return CompletableFuture.failedFuture(new LowMemoryException());
    HttpUrl url = endpoint.newBuilder().addQueryParameter("replay", Long.toString(entry.id)).build();
    return get(url, ReplayCodec.LIMIT).thenApply(bytes -> {
      if (lowMemory.getAsBoolean()) throw new LowMemoryException();
      try {
        ReplayClip clip = ReplayCodec.decode(bytes);
        long remaining = Math.min(RETENTION_MS, entry.expiresAt() - System.currentTimeMillis());
        if (remaining <= 0 || entry.kind != clip.kind || (sources & clip.kind) == 0 || !ReplayCodec.validRelayPayload(clip) || clip.revision != entry.revision
            || entry.pk != (clip.pkVictim != null)
            || !RecentDeaths.playerKey(entry.player).equals(RecentDeaths.playerKey(clip.deceased()))) {
          throw new IOException("Invalid or expired archived replay");
        }
        clip.fromRelay = true;
        clip.archiveTotalLevel = entry.total;
        return new RecentDeaths.Death(entry.favoriteId(), clip, bytes, entry.at,
            KillCamRuntime.now() + remaining, true);
      } catch (IOException e) {
        throw new java.util.concurrent.CompletionException(e);
      }
    });
  }

  private synchronized CompletableFuture<byte[]> get(HttpUrl url, int limit) {
    if (closed) return CompletableFuture.failedFuture(new IOException("History disconnected"));
    Request.Builder request = new Request.Builder().url(url).header("Cache-Control", "no-store")
        .header(ReplayPrecision.HEADER, "1").header(ReplayDetails.HEADER,Integer.toString(sources))
        .header(ReplayNames.HEADER, ReplayNames.WEEK)
        .header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
        .header(ReplayRelay.MAX_PAYLOAD, Integer.toString(ReplayCodec.STANDARD_LIMIT))
        .header(ReplayCodec.BATTLE_HEADER, Integer.toString(ReplayCodec.LIMIT));
    if ("127.0.0.1".equals(endpoint.host())) request.header("Connection", "close");
    var result = new CompletableFuture<byte[]>();
    Call call = http.newCall(request.build());
    requests.add(call);
    call.enqueue(new Callback() {
      @Override public void onFailure(Call failed, IOException error) {
        complete(failed, result, null, error);
      }

      @Override public void onResponse(Call received, Response response) {
        try (Response value = response) {
          ResponseBody body = value.body();
          if (!url.equals(value.request().url()) || value.code() != 200
              || !"1".equals(value.header(HEADER)) || body == null || body.contentLength() > limit) {
            throw new IOException("History unavailable: HTTP " + value.code());
          }
          byte[] bytes = body.byteStream().readNBytes(limit + 1);
          if (bytes.length > limit) throw new IOException("History response too large");
          complete(received, result, bytes, null);
        } catch (IOException e) {
          complete(received, result, null, e);
        }
      }
    });
    return result;
  }

  private void complete(Call call, CompletableFuture<byte[]> result, byte[] bytes, IOException failure) {
    synchronized (this) {
      requests.remove(call);
      if (closed) failure = new IOException("History disconnected");
    }
    if (failure == null) result.complete(bytes);
    else result.completeExceptionally(failure);
  }

  @Override public synchronized void close() {
    closed = true;
    requests.forEach(Call::cancel);
    requests.clear();
  }
}
