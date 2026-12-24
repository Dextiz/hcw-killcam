package se.sandr.killcam;

import java.io.IOException;
import java.io.Reader;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import okhttp3.*;

/** Shared direct HTTP boundary. Endpoint-specific protocol validation stays in the caller. */
final class ReplayNetwork {
  private ReplayNetwork() {}

  static OkHttpClient.Builder direct(OkHttpClient http) {
    return http.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false);
  }

  static OkHttpClient timed(OkHttpClient http, int seconds) {
    return direct(http).callTimeout(seconds, TimeUnit.SECONDS).build();
  }

  static boolean temporary(int status) {
    return status == 0 || status == 408 || status == 429 || status >= 500 && status < 600;
  }

  @FunctionalInterface interface Read<T> {
    T value(Response response) throws IOException;
  }

  static <T> CompletableFuture<T> response(Call call, Read<T> read) {
    return response(call, read, Function.identity());
  }

  /** A callback can never retain an open response or complete twice. */
  static <T> CompletableFuture<T> response(Call call, Read<T> read,
      Function<IOException, IOException> transportError) {
    var result = new CompletableFuture<T>();
    call.enqueue(new Callback() {
      @Override public void onFailure(Call failed, IOException error) {
        result.completeExceptionally(transportError.apply(error));
      }

      @Override public void onResponse(Call received, Response response) {
        T value;
        try (Response closed = response) {
          value = read.value(closed);
        } catch (IOException | RuntimeException error) {
          result.completeExceptionally(error);
          return;
        }
        result.complete(value);
      }
    });
    return result;
  }

  /** Optional JSON fields are best effort; never parse more than the service's limit. */
  static <T> T json(Response response, long limit, Function<Reader, T> parse) throws IOException {
    ResponseBody body = response.body();
    return response.isSuccessful() && body != null && body.contentLength() <= limit
        && !body.source().request(limit + 1) ? parse.apply(body.charStream()) : null;
  }

  /** Own in-flight requests and invalidate their results on cancellation. Closing is permanent. */
  static final class Scope {
    private final Set<Call> calls = new HashSet<>();
    private boolean closed;

    synchronized <T> CompletableFuture<T> request(Call call, Read<T> read,
        Function<IOException, IOException> transportError) {
      if (closed) return CompletableFuture.failedFuture(disconnected());
      calls.add(call);
      return response(call, read, transportError).handle((value, error) -> {
        synchronized (Scope.this) {
          if (!calls.remove(call)) throw new CompletionException(disconnected());
        }
        if (error != null) throw new CompletionException(error);
        return value;
      });
    }

    synchronized void cancel() {
      calls.forEach(Call::cancel);
      calls.clear();
    }

    synchronized void close() {
      closed = true;
      cancel();
    }

    private static IOException disconnected() { return new IOException("History disconnected"); }
  }
}
