package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class ReplayRelayQueueTest {
  private static final class Receiver implements AutoCloseable {
    final CountDownLatch release = new CountDownLatch(1);
    final LinkedBlockingQueue<Integer> posts = new LinkedBlockingQueue<>();
    final OkHttpClient client;
    final ReplayRelay relay;
    volatile boolean pvp, view;
    volatile int limit;
    volatile byte[] packet;
    final LinkedBlockingQueue<Boolean> reads = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<String> cursors = new LinkedBlockingQueue<>(), uploadIds = new LinkedBlockingQueue<>();
    volatile boolean interruptPost, scenes;
    volatile String cursor = "0";
    final CountDownLatch checkReady = new CountDownLatch(1);
    volatile CountDownLatch holdCheck;

    Receiver() {
      client = new OkHttpClient.Builder().addInterceptor(chain -> {
        var request = chain.request();
        var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(204).message("OK").body(ResponseBody.create(null, new byte[0]));
        if ("POST".equals(request.method())) {
          posts.add((int)request.body().contentLength());
          uploadIds.add(request.header("HCW-Upload-Id"));
          if (interruptPost) throw new IOException("Connection closed before the rejection arrived");
          try {
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Missing receipt");
          } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
          }
        } else {
          cursors.add(request.url().queryParameter("after"));
          if (scenes) response.header(RealViewPacket.SCENE_HEADER, "1");
          if (packet != null) {
            reads.offer(true);
            response.code(200).header("HCW-PK", "1").header(RealViewPacket.SCENE_HEADER, "1")
                .body(ResponseBody.create(null, packet));
          }
          if (pvp) response.header("HCW-PK", "1");
          response.header("HCW-Cursor", cursor).header("HCW-PvP", pvp ? "1" : "0")
              .header(ReplayRelay.RICH, "1").header(ReplayRelay.ITEMS, "1")
              .header(ReplayNames.HEADER, ReplayNames.WEEK).header(ReplayDetails.HEADER, "7")
              .header(ReplayPrecision.HEADER, "1").header(ReplayPrecision.BARS_HEADER, "1")
              .header(RealViewPacket.HEADER, view ? "1" : "0")
              .header(ReplayRelay.MAX_PAYLOAD, Integer.toString(limit))
              .header(ReplayCodec.BATTLE_HEADER, Integer.toString(limit));
          var hold = holdCheck;
          if (hold != null && "-1".equals(request.url().queryParameter("after"))) {
            holdCheck = null;
            checkReady.countDown();
            try {
              if (!hold.await(3, TimeUnit.SECONDS)) throw new IOException("Check stalled");
            } catch (InterruptedException stopped) {
              Thread.currentThread().interrupt();
              throw new IOException(stopped);
            }
          }
        }
        return response.build();
      }).build();
      relay = new ReplayRelay(client, HttpUrl.get("https://relay.example.test/events"));
    }

    ReplayRelay.Capabilities offer(boolean fighters, int bytes, boolean camera) throws Exception {
      var previous = relay.capabilities();
      pvp = fighters;
      limit = bytes;
      view = camera;
      relay.poll(Long.MAX_VALUE);
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (relay.capabilities() == previous && System.nanoTime() < end) Thread.sleep(5);
      var next = relay.capabilities();
      assertNotSame(previous, next);
      assertEquals(fighters, next.pvp);
      assertEquals(bytes, next.limit);
      assertEquals(camera, next.realView);
      return next;
    }

    @Override public void close() {
      release.countDown();
      relay.close();
      client.dispatcher().executorService().shutdownNow();
      client.connectionPool().evictAll();
    }
  }

  private static ReplayUpload prepare(ReplayRelay.Capabilities caps, boolean delayed) throws Exception {
    var clip = ReplayPrecisionTest.measured(3);
    clip.pov = RealViewPacketTest.view();
    var upload = ReplayUpload.prepare(clip, 3, 5, delayed ? null : caps);
    upload.begin(0);
    assertEquals(ReplayUpload.Action.SEND, upload.next(caps, 1));
    return upload;
  }

  @Test public void interruptedLargePostRenegotiatesWithoutChangingFeedOrUploadIdentity() throws Exception {
    for (boolean changed : new boolean[]{true, false}) try (var receiver = new Receiver()) {
      receiver.release.countDown();
      receiver.packet = ReplaySceneTransferTest.largePacket();
      receiver.cursor = "17";
      var current = receiver.offer(true, ReplayCodec.LIMIT, true);
      assertEquals("-1", receiver.cursors.remove());
      var clip = ReplaySceneTransferTest.largeRecording();
      var upload = ReplayUpload.prepare(clip, 3, 5, current);
      var status = new LinkedBlockingQueue<Integer>();
      receiver.packet = null;
      receiver.scenes = !changed;
      receiver.cursor = "123";
      receiver.interruptPost = true;
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(ReplayUpload.Action.RETRY_LATER, upload.response(status.poll(3, TimeUnit.SECONDS)));
      assertEquals("-1", receiver.cursors.poll(3, TimeUnit.SECONDS));
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (receiver.relay.capabilities() == current && System.nanoTime() < end) Thread.sleep(5);
      assertNotSame(current, receiver.relay.capabilities());
      assertEquals(!changed, receiver.relay.capabilities().scene);
      receiver.interruptPost = false;
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertEquals(receiver.uploadIds.remove(), receiver.uploadIds.remove());
      assertTrue(receiver.posts.remove() > ReplayCodec.LIMIT);
      assertEquals(ReplaySceneTransferTest.upload(clip, false, !changed).length, receiver.posts.remove().intValue());
      assertArrayEquals(ReplaySceneTransferTest.largePacket(), receiver.relay.nextEvent().data);
      receiver.relay.poll(Long.MAX_VALUE);
      assertEquals("17", receiver.cursors.poll(3, TimeUnit.SECONDS));
    }
  }

  @Test public void delayedVersionCheckCannotReviveAnOldSubscriptionOrReplaceANewerReply() throws Exception {
    for (boolean reset : new boolean[]{true, false}) try (var receiver = new Receiver()) {
      receiver.packet = ReplaySceneTransferTest.largePacket();
      var current = receiver.offer(true, ReplayCodec.LIMIT, true);
      var status = new LinkedBlockingQueue<Integer>();
      var hold = new CountDownLatch(1);
      receiver.cursors.clear();
      receiver.interruptPost = true;
      receiver.packet = null;
      receiver.holdCheck = hold;
      var upload = ReplayUpload.prepare(ReplaySceneTransferTest.largeRecording(), 3, 5, current);
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(0), status.poll(3, TimeUnit.SECONDS));
      assertEquals("-1", receiver.cursors.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.checkReady.await(3, TimeUnit.SECONDS));
      if (reset) receiver.relay.resetSubscription();
      else {
        receiver.scenes = true;
        receiver.offer(true, ReplayCodec.LIMIT, true);
      }
      var expected = receiver.relay.capabilities();
      var idle = new CountDownLatch(1);
      receiver.client.dispatcher().setIdleCallback(idle::countDown);
      hold.countDown();
      if (receiver.client.dispatcher().runningCallsCount() != 0) assertTrue(idle.await(3, TimeUnit.SECONDS));
      assertSame(expected, receiver.relay.capabilities());
      if (reset) assertNull(expected);
      else assertTrue(expected.scene);
    }
  }

  @Test public void sceneDowngradeOnRetryUsesThePreparedCompatibleCopy() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.release.countDown();
      receiver.packet = ReplaySceneTransferTest.largePacket();
      var current = receiver.offer(true, ReplayCodec.LIMIT, true);
      assertTrue(current.scene);
      var clip = ReplaySceneTransferTest.recording();
      var upload = ReplayUpload.prepare(clip, 3, 5, current);
      assertTrue(RealViewPacket.expanded(ReplaySceneTransferTest.payload(upload)));
      receiver.packet = null;
      var older = receiver.offer(true, ReplayCodec.LIMIT, true);
      assertFalse(older.scene);
      assertEquals(ReplayUpload.Action.RETRY_LATER, upload.response(503));
      var status = new LinkedBlockingQueue<Integer>();
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertArrayEquals(ReplaySceneTransferTest.upload(clip, false, false), ReplaySceneTransferTest.payload(upload));
      assertEquals(ReplaySceneTransferTest.payload(upload).length, receiver.posts.remove().intValue());
    }
  }

  @Test public void largePacketsPauseReadsAtThePreviousByteBudgetAndResumeAfterDrain() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.packet = ReplaySceneTransferTest.largePacket();
      int max = 64 * ReplayCodec.LIMIT;
      int count = (max + receiver.packet.length - 1) / receiver.packet.length;
      for (int i = 0; i < count; i++) receiver.offer(true, ReplayCodec.LIMIT, true);
      assertEquals(count, receiver.reads.size());
      receiver.reads.clear();
      receiver.relay.poll(Long.MAX_VALUE);
      assertNull(receiver.reads.poll(200, TimeUnit.MILLISECONDS));
      assertArrayEquals(receiver.packet, receiver.relay.nextEvent().data);
      receiver.offer(true, ReplayCodec.LIMIT, true);
      receiver.relay.resetSubscription();
      receiver.offer(true, ReplayCodec.LIMIT, true);
      assertArrayEquals(receiver.packet, receiver.relay.nextEvent().data);
      assertNull(receiver.relay.nextEvent());
    }
  }

  @Test public void independentOfferIsBoundToOneEndpointAndNeverRevivesAResetSubscription() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.release.countDown();
      var status = new LinkedBlockingQueue<Integer>();
      var endpoint = HttpUrl.get("https://relay.example.test/events");
      for (int step = 0; step < 3; step++) {
        var url = step == 0 ? endpoint.resolve("/other") : endpoint;
        var target = url.newBuilder().addQueryParameter("after", "-1").build();
        var request = new okhttp3.Request.Builder().url(target).build();
        try (Response response = receiver.client.newCall(request).execute()) {
          var offer = new ReplayRelay.Capabilities(response);
          assertTrue(receiver.relay.publish(new byte[50], 0, java.util.UUID.randomUUID(), offer, status::add));
          assertEquals(Integer.valueOf(step == 1 ? 204 : 0), status.poll(3, TimeUnit.SECONDS));
        }
        if (step == 1) receiver.relay.resetSubscription();
      }
      assertEquals(1, receiver.posts.size());
    }
  }

  @Test public void directPublishAlsoHonorsTheOfferInEffectWhenQueued() throws Exception {
    try (var receiver = new Receiver()) {
      var first = new LinkedBlockingQueue<Integer>();
      var queued = new LinkedBlockingQueue<Integer>();
      var payload = new byte[ReplayCodec.LEGACY_RELAY_LIMIT + 1];
      assertFalse(receiver.relay.publish(payload, 0, java.util.UUID.randomUUID(), first::add));
      receiver.offer(true, 80000, true);
      assertTrue(receiver.relay.publish(payload, 0, java.util.UUID.randomUUID(), first::add));
      assertNotNull(receiver.posts.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.relay.publish(payload, 0, java.util.UUID.randomUUID(), queued::add));
      receiver.offer(false, 80000, true);
      receiver.release.countDown();
      assertEquals(Integer.valueOf(204), first.poll(3, TimeUnit.SECONDS));
      assertEquals(Integer.valueOf(0), queued.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.posts.isEmpty());
    }
  }

  @Test public void dequeueRechecksLatestOfferAndContinuesWithCompatiblePosts() throws Exception {
    try (var receiver = new Receiver()) {
      var enabled = receiver.offer(true, 80000, true);
      var first = prepare(enabled, false);
      var queued = prepare(enabled, true);
      var a = new LinkedBlockingQueue<Integer>();
      var b = new LinkedBlockingQueue<Integer>();
      var c = new LinkedBlockingQueue<Integer>();
      assertTrue(first.publish(receiver.relay, a::add));
      assertNotNull(receiver.posts.poll(3, TimeUnit.SECONDS));
      assertTrue(queued.publish(receiver.relay, b::add));
      var restricted = receiver.offer(false, 80000, true);
      assertTrue(prepare(restricted, false).publish(receiver.relay, c::add));
      receiver.release.countDown();
      assertEquals(Integer.valueOf(204), a.poll(3, TimeUnit.SECONDS));
      assertEquals(Integer.valueOf(0), b.poll(3, TimeUnit.SECONDS));
      assertEquals(Integer.valueOf(204), c.poll(3, TimeUnit.SECONDS));
      assertEquals(1, receiver.posts.size());
      assertTrue(b.isEmpty());
    }
  }

  @Test public void retriesRecheckCameraBudgetAndSubscriptionBeforeDispatch() throws Exception {
    for (int change = 0; change < 4; change++) try (var receiver = new Receiver()) {
      receiver.release.countDown();
      var enabled = receiver.offer(true, 80000, true);
      var upload = prepare(enabled, change % 2 == 0);
      assertEquals(ReplayUpload.Action.RETRY_LATER, upload.response(503));
      if (change == 0) receiver.offer(true, 80000, false);
      else if (change == 1) receiver.offer(true, 8192, false);
      else if (change == 2) receiver.relay.resetSubscription();
      else {
        receiver.offer(false, 80000, true);
        assertEquals(ReplayUpload.Action.SEND, upload.response(413));
      }
      var status = new LinkedBlockingQueue<Integer>();
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(0), status.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.posts.isEmpty());
      receiver.offer(true, 80000, true);
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertEquals(1, receiver.posts.size());
    }
  }

  @Test public void smallerLimitDistinguishesFittingStandardFromOversizedAndBattle() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.release.countDown();
      var battle = prepare(receiver.offer(true, 80000, false), false);
      var standard = receiver.offer(true, 20480, false);
      var small = prepare(standard, false);
      var large = ReplayUpload.prepare(BattleFixture.record(700), 3, 5, standard);
      receiver.offer(true, 8192, false);
      var status = new LinkedBlockingQueue<Integer>();
      assertTrue(large.publish(receiver.relay, status::add));
      assertTrue(battle.publish(receiver.relay, status::add));
      assertTrue(small.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(0), status.poll(3, TimeUnit.SECONDS));
      assertEquals(Integer.valueOf(0), status.poll(3, TimeUnit.SECONDS));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.posts.remove() <= 8192);
      assertTrue(receiver.posts.isEmpty());
      receiver.offer(true, 80000, true);
      assertTrue(large.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.posts.remove() > 8192);
    }
  }

  @Test public void smallUnnegotiatedLegacyPacketStillWorks() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.release.countDown();
      var legacy = ReplayUpload.prepare(ReplayFixture.clip(243), 3, 5, null);
      legacy.begin(0);
      assertEquals(ReplayUpload.Action.SEND, legacy.next(null, 1));
      var status = new LinkedBlockingQueue<Integer>();
      assertTrue(legacy.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertTrue(receiver.posts.remove() <= 8192);
    }
  }

  @Test public void neverPublishPendingHandshakeEvenIfRelayAppearsBetweenSteps() throws Exception {
    try (var receiver = new Receiver()) {
      receiver.release.countDown();
      var upload = ReplayUpload.prepare(ReplayPrecisionTest.measured(3), 3, 5, null);
      upload.begin(0);
      assertEquals(ReplayUpload.Action.WAIT, upload.next(null, 1));
      var restricted = receiver.offer(false, 20480, false);
      var status = new LinkedBlockingQueue<Integer>();
      assertFalse(upload.publish(receiver.relay, status::add));
      assertTrue(receiver.posts.isEmpty());
      assertEquals(ReplayUpload.Action.SEND, upload.next(restricted, 2));
      assertTrue(upload.publish(receiver.relay, status::add));
      assertEquals(Integer.valueOf(204), status.poll(3, TimeUnit.SECONDS));
      assertEquals(1, receiver.posts.size());
    }
  }
}
