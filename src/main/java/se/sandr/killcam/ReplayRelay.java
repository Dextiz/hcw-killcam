package se.sandr.killcam;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Publishes one compact record and long-polls for new records from other players. */
final class ReplayRelay implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(ReplayRelay.class);
  private static final MediaType EVENTS = MediaType.parse("application/octet-stream");
  private static final String CURSOR = "HCW-Cursor";
  private static final String PVP = "HCW-PvP";
  private static final String PK = "HCW-PK";
  private static final long TEMPORARY_ERROR_DELAY_MS = 5_000;
  private static final int MAX_UPLOADS = 8;
  private final OkHttpClient http;
  private final HttpUrl endpoint;
  private final Consumer<byte[]> receive;
  private final boolean loopback;
  private final String session = UUID.randomUUID().toString();
  private Call listening;
  private Call sending;
  private long cursor = -1, retryAt;
  private long retryDelay = 1500;
  private boolean closed;
  private boolean reportedFailure;
  private boolean connected;
  private volatile int pvpVersion;
  private final Deque<Upload> uploads = new ArrayDeque<>();

  private static final class Upload {
    final byte[] bytes;
    final Consumer<Boolean> result;

    Upload(byte[] bytes, Consumer<Boolean> result) {
      this.bytes = bytes;
      this.result = result;
    }
  }

  ReplayRelay(OkHttpClient http, HttpUrl endpoint, Consumer<byte[]> receive) {
    this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .readTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false).build();
    this.endpoint = endpoint;
    this.receive = receive;
    loopback = "127.0.0.1".equals(endpoint.host());
  }

  private Request.Builder request(HttpUrl url) {
    Request.Builder request = new Request.Builder().url(url).header("Cache-Control", "no-store");
    // The local JDK relay can close a socket after replying, before OkHttp detects it in its pool.
    if (loopback) request.header("Connection", "close");
    return request;
  }

  boolean supportsPvp() { return pvpVersion >= 1; }

  boolean supportsPk() { return pvpVersion >= 2; }

  synchronized void poll(long now) {
    if (closed || listening != null || now < retryAt) return;
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session)
        .addQueryParameter("after", Long.toString(cursor)).build();
    listening = http.newCall(request(url).header(PVP, "1").header(PK, "1").build());
    listening.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException e) {
        reportFailure(call, e.getClass().getSimpleName() + ": " + e.getMessage());
        complete(call, -1, null, true);
      }

      @Override public void onResponse(Call call, Response response) {
        try (Response value = response) {
          if (!endpoint.equals(value.request().url().newBuilder().query(null).build()))
            throw new IOException("Unexpected relay redirect");
          int status = value.code();
          if (status == 408 || status == 429 || (status >= 500 && status < 600)) {
            reportFailure(call, "HTTP " + status);
            complete(call, -1, null, true);
            return;
          }
          String header = value.header(CURSOR);
          if (header == null || !value.isSuccessful()) {
            throw new IOException("Unexpected relay response: HTTP " + status
                + (header == null ? " lacks the replay cursor" : ""));
          }
          long next = Long.parseLong(header);
          if (next < 0) throw new IOException("Invalid relay cursor");
          ResponseBody body = value.body();
          byte[] bytes = null;
          if (status == 200) {
            if (body == null) throw new IOException("Missing replay response body");
            int limit = ReplayCodec.LIMIT;
            bytes = body.byteStream().readNBytes(limit + 1);
            if (bytes.length == 0 || bytes.length > limit) throw new IOException("Invalid relay payload");
          } else if (status != 204) {
            throw new IOException("Unexpected replay response");
          }
          synchronized (ReplayRelay.this) {
            if (!closed && listening == call) {
              pvpVersion = "1".equals(value.header(PK)) ? 2 : "1".equals(value.header(PVP)) ? 1 : 0;
            }
            complete(call, next, bytes, false);
          }
        } catch (IOException | NumberFormatException e) {
          reportFailure(call, e instanceof NumberFormatException ? "Invalid replay cursor" : e.getMessage());
          complete(call, -1, null, false);
        }
      }
    });
  }

  private synchronized void reportFailure(Call call, String reason) {
    if (loopback && !closed && listening == call && !reportedFailure) {
      LOG.debug("HCW local relay subscription failed: {}", reason);
      reportedFailure = true;
    }
  }

  private synchronized void complete(Call call, long next, byte[] bytes, boolean temporaryFailure) {
    if (closed || listening != call) return;
    listening = null;
    if (loopback && !connected && next >= 0) LOG.debug("HCW local relay subscription acknowledged");
    connected = next >= 0;
    if (connected) {
      reportedFailure = false;
      cursor = next;
      retryDelay = 1500;
      retryAt = KillCamRuntime.now() + 50;
      if (bytes != null) receive.accept(bytes);
    } else if (temporaryFailure) {
      retryAt = KillCamRuntime.now() + TEMPORARY_ERROR_DELAY_MS;
    } else {
      retryAt = KillCamRuntime.now() + retryDelay + ThreadLocalRandom.current().nextLong(500);
      retryDelay = Math.min(60_000, retryDelay * 2);
    }
  }

  synchronized boolean publish(byte[] bytes, Consumer<Boolean> result) {
    if (closed || uploads.size() >= MAX_UPLOADS) return false;
    uploads.addLast(new Upload(bytes, result));
    sendNext();
    return true;
  }

  private void sendNext() {
    if (sending != null || uploads.isEmpty()) return;
    Upload upload = uploads.removeFirst();
    HttpUrl url = endpoint.newBuilder().addQueryParameter("session", session).build();
    sending = http.newCall(request(url).post(RequestBody.create(EVENTS, upload.bytes)).build());
    sending.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException e) {
        sent(call, false, upload.result);
      }

      @Override public void onResponse(Call call, Response response) {
        try (Response value = response) {
          sent(call, value.isSuccessful() && url.equals(value.request().url()), upload.result);
        }
      }
    });
  }

  private synchronized void sent(Call call, boolean ok, Consumer<Boolean> result) {
    if (!closed && sending == call) {
      sending = null;
      sendNext();
      result.accept(ok);
    }
  }

  @Override public synchronized void close() {
    closed = true;
    connected = false;
    uploads.clear();
    if (listening != null) listening.cancel();
    if (sending != null) sending.cancel();
  }
}
