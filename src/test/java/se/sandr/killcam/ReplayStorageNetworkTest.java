package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import okhttp3.*;
import org.junit.Test;

public class ReplayStorageNetworkTest {
  @Test public void optionalRequestsAreInvalidatedOnCancellationButCanBeReissued() throws Exception {
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var calls = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      if (calls.getAndIncrement() == 0) {
        entered.countDown();
        try {
          if (!finish.await(5, TimeUnit.SECONDS)) throw new IOException("Timed out waiting for cancellation");
        } catch (InterruptedException error) {
          Thread.currentThread().interrupt();
          throw new IOException(error);
        }
      }
      return response(chain.request(), "ok");
    }).build();
    var scope = new ReplayNetwork.Scope();
    Request request = new Request.Builder().url("https://relay.example.test/optional").build();
    try {
      var pending = scope.request(http.newCall(request), r -> ReplayNetwork.json(r, 8, json -> "ok"),
          Function.identity()).exceptionally(error -> null);
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      scope.cancel();
      finish.countDown();
      assertNull(pending.get(5, TimeUnit.SECONDS));
      assertEquals("ok", scope.request(http.newCall(request), r -> ReplayNetwork.json(r, 8, json -> "ok"),
          Function.identity()).get(5, TimeUnit.SECONDS));
      scope.close();
      assertThrows(ExecutionException.class, () -> scope.request(http.newCall(request),
          r -> "ignored", Function.identity()).get());
      assertEquals(2, calls.get());
    } finally {
      finish.countDown();
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  @Test public void selectedResponseLimitsAndFailuresAreNotConfusedWithConnectionFailure() throws Exception {
    var actual = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      switch (actual.getAndIncrement()) {
        case 0: return response(chain.request(), "123456789");
        case 1: throw new IOException("offline");
        default: return response(chain.request(), "ok");
      }
    }).build();
    var scope = new ReplayNetwork.Scope();
    Request request = new Request.Builder().url("https://relay.example.test/optional").build();
    try {
      assertNull(scope.request(http.newCall(request),
          r -> ReplayNetwork.json(r, 8, json -> { throw new AssertionError("oversized response parsed"); }),
          Function.identity()).get(5, TimeUnit.SECONDS));
      var failed = assertThrows(ExecutionException.class, () -> scope.request(http.newCall(request),
          r -> "unused", ReplayArchiveClient.TemporaryFailure::new).get(5, TimeUnit.SECONDS));
      assertTrue(failed.getCause() instanceof ReplayArchiveClient.TemporaryFailure);
      var invalid = assertThrows(ExecutionException.class, () -> scope.request(http.newCall(request),
          r -> { throw new IOException("Malformed response"); }, ReplayArchiveClient.TemporaryFailure::new)
          .get(5, TimeUnit.SECONDS));
      assertFalse(invalid.getCause() instanceof ReplayArchiveClient.TemporaryFailure);
    } finally {
      scope.close();
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static Response response(Request request, String value) {
    return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(ResponseBody.create(MediaType.parse("application/json"), value)).build();
  }
}
