package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import org.junit.Test;

public class ReplayStorageRelayLifecycleTest {
  @Test public void discardedSubscriptionCannotPublishAnOldPacketOrCapabilities() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var requests = new AtomicInteger();
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      int n = requests.incrementAndGet();
      if (n == 1) {
        entered.countDown();
        try {
          if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Waiting for reset");
        } catch (InterruptedException stopped) {
          Thread.currentThread().interrupt();
          throw new IOException(stopped);
        }
      }
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").header("HCW-Cursor", Integer.toString(n))
          .header(ReplayRelay.MAX_PAYLOAD, n == 1 ? "8192" : "20480")
          .body(ResponseBody.create(null, new byte[]{(byte) n})).build();
    }).build();
    try (var relay = new ReplayRelay(http, endpoint)) {
      relay.poll(KillCamRuntime.now());
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      relay.sources(ReplayDetails.HCIM);
      relay.poll(KillCamRuntime.now());
      ReplayRelay.Event event = null;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (event == null && System.nanoTime() < deadline) {
        event = relay.nextEvent();
        if (event == null) Thread.sleep(10);
      }
      assertNotNull(event);
      assertEquals(2, event.archiveId);
      assertArrayEquals(new byte[]{2}, event.data);
      assertEquals(ReplayCodec.STANDARD_LIMIT, relay.payloadLimit());
      release.countDown();
      awaitIdle(http);
      assertNull(relay.nextEvent());
      assertEquals(ReplayCodec.STANDARD_LIMIT, relay.payloadLimit());
    } finally {
      release.countDown();
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  @Test public void transientStatusKeepsCursorAndWaitsForFiveSecondRetry() throws Exception {
    var requests = new AtomicInteger();
    var endpoint = HttpUrl.get("https://relay.example.test/events");
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      assertEquals("-1", chain.request().url().queryParameter("after"));
      int n = requests.incrementAndGet();
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(n == 1 ? 429 : 204).message("OK").header("HCW-Cursor", "0")
          .header(ReplayRelay.MAX_PAYLOAD, "20480").body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    try(var relay = new ReplayRelay(http, endpoint)) {
      relay.poll(KillCamRuntime.now());
      awaitIdle(http);
      assertEquals(1, requests.get());
      relay.poll(KillCamRuntime.now() + 1000);
      assertEquals(1, requests.get());
      relay.poll(KillCamRuntime.now() + 6000);
      awaitIdle(http);
      assertEquals(2, requests.get());
      assertEquals(ReplayCodec.STANDARD_LIMIT, relay.payloadLimit());
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  @Test public void overloadedSubscriptionHonorsLongerRetryAfterAndResumesAtTheSameCursor() throws Exception {
    var requests = new AtomicInteger();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      int n = requests.incrementAndGet();
      assertEquals(n == 1 ? "-1" : "71", chain.request().url().queryParameter("after"));
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(n == 2 ? 503 : 204).message("OK").header("HCW-Cursor", n == 2 ? "72" : "71")
          .header("Retry-After", "12").body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    try (var relay = new ReplayRelay(http, HttpUrl.get("https://relay.example.test/events"))) {
      relay.poll(KillCamRuntime.now());
      awaitIdle(http);
      relay.poll(KillCamRuntime.now() + 100);
      awaitIdle(http);
      assertEquals(2, requests.get());
      long now = KillCamRuntime.now();
      relay.poll(now + 10000);
      awaitIdle(http);
      assertEquals(2, requests.get());
      relay.poll(now + 13000);
      awaitIdle(http);
      assertEquals(3, requests.get());
    } finally {
      http.dispatcher().executorService().shutdownNow();
      http.connectionPool().evictAll();
    }
  }

  private static void awaitIdle(OkHttpClient http) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (http.dispatcher().runningCallsCount() + http.dispatcher().queuedCallsCount() > 0
        && System.nanoTime() < deadline) Thread.sleep(10);
    assertEquals(0, http.dispatcher().runningCallsCount() + http.dispatcher().queuedCallsCount());
  }
}
