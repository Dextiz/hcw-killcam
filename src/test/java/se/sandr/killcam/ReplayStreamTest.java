package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import org.junit.Test;

/** Run the actual asynchronous client, with no external network dependency. */
public class ReplayStreamTest {
  private final HttpUrl endpoint = HttpUrl.get("https://example.invalid/api/killcam/events");
  private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<Boolean> idle = new LinkedBlockingQueue<>();
  private final ByteArrayOutputStream wire = new ByteArrayOutputStream();
  private final DataOutputStream out = new DataOutputStream(wire);

  private ReplayRelay relay(boolean legacy) {
    return relay(legacy ? 204 : 200,null);
  }

  private ReplayRelay relay(int firstStatus,String retryAfter) {
    return relay(firstStatus,retryAfter,1);
  }

  private ReplayRelay relay(int firstStatus,String retryAfter,int attempts) {
    return relay(firstStatus,retryAfter,attempts,false);
  }

  private ReplayRelay relay(int firstStatus,String retryAfter,int attempts,boolean terrain) {
    var count = new AtomicInteger();
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      requests.add(req);
      var response = new Response.Builder().protocol(Protocol.HTTP_1_1).request(req)
          .message("test").headers(ReplayRelay.request(endpoint, 7).build().headers())
          .header("HCW-PK","1").header("HCW-Cursor","20").header("HCW-Removed","10,12");
      if ("0".equals(req.header("HCW-Death-Types"))) response.removeHeader("HCW-Battle-Max-Payload");
      if (count.getAndIncrement()<attempts && firstStatus!=204) {
        if (firstStatus==0) throw new IOException("connection reset");
        if (firstStatus!=200) {
          if (retryAfter!=null) response.header("Retry-After",retryAfter);
          return response.code(firstStatus).body(ResponseBody.create(null,new byte[0])).build();
        }
        if (terrain) response.header("HCW-Terrain","1");
        return response.code(200).header("HCW-Stream","1")
            .header("Content-Type","application/vnd.hcw.stream-v1")
            .body(ResponseBody.create(null,wire.toByteArray())).build();
      }
      return response.code(204).body(ResponseBody.create(null,new byte[0])).build();
    }).build();
    client.dispatcher().setIdleCallback(() -> idle.add(true));
    return new ReplayRelay(client,endpoint);
  }

  private Request poll(ReplayRelay relay) throws Exception {
    for (int i=0; i<200; i++) {
      relay.poll(KillCamRuntime.now()+10_000);
      Request req = requests.poll(10,TimeUnit.MILLISECONDS);
      if (req!=null) return req;
    }
    throw new AssertionError("subscription did not resume");
  }

  private void frame(int type, long cursor, byte[] bytes) throws IOException {
    out.writeByte(type);
    out.writeLong(cursor);
    out.writeLong(System.currentTimeMillis());
    out.writeInt(bytes.length);
    out.write(bytes);
  }

  private void waitForIdle() throws InterruptedException {
    assertEquals("response did not finish",Boolean.TRUE,idle.poll(3,TimeUnit.SECONDS));
  }

  private Request after(ReplayRelay relay,long delay) throws Exception {
    relay.poll(KillCamRuntime.now()+delay);
    var request=requests.poll(2,TimeUnit.SECONDS);
    assertNotNull(request);
    waitForIdle();
    return request;
  }

  @Test public void receivedAgeHandlesUnknownTimeAndClockSkew(){
    assertEquals(6,ReplayRelay.receptionBucket(0,100));
    assertEquals(6,ReplayRelay.receptionBucket(100,99));
    int[] ms={0,250,251,500,501,1000,1001,2000,2001,5000,5001,32000};
    for(int i=0;i<ms.length;i++) assertEquals(i/2,ReplayRelay.receptionBucket(123456,123456+ms[i]));
  }

  @Test public void busyRetriesSpreadEvenAfterIdenticalServerDelays(){
    int early=0,late=0;
    for(int i=0;i<1000;i++){
      var retry=new Retry();
      retry.failed(0,true,Retry.Failure.BUSY,12000);
      assertFalse(retry.ready(11999));
      assertTrue(retry.ready(21999));
      if(retry.ready(14000)) early++;
      if(!retry.ready(20000)) late++;
    }
    assertTrue(early>0 && late>0);
  }

  @Test public void brokenConnectionRetriesStreamFromLastCompleteFrame() throws Exception {
    out.writeByte(0);
    frame(1,21,new byte[]{1,2});
    for (int status : new int[]{0,200}) {
      try (var relay=relay(status,null)) {
        long start=KillCamRuntime.now();
        after(relay,0);
        relay.poll(start+1499);
        assertTrue(requests.isEmpty());
        var retry=after(relay,6000);
        assertEquals("1",retry.header("HCW-Stream"));
        assertEquals(status==0 ? "-1" : "21",retry.url().queryParameter("after"));
        if (status==200) assertArrayEquals(new byte[]{1,2},relay.nextEvent().data);
        assertNull(relay.nextEvent());
      }
    }
  }

  @Test public void repeatedFirstHeartbeatsDoNotResetBackoff() throws Exception {
    out.writeByte(0);
    try (var relay=relay(200,null,3)) {
      after(relay,0);
      long start=KillCamRuntime.now();
      assertEquals("1",after(relay,6000).header("HCW-Stream"));
      relay.poll(start+2999);
      assertTrue(requests.isEmpty());
      start=KillCamRuntime.now();
      assertEquals("1",after(relay,12000).header("HCW-Stream"));
      relay.poll(start+5999);
      assertTrue(requests.isEmpty());
      var fallback=after(relay,24000);
      assertNull(fallback.header("HCW-Stream"));
      assertEquals("20",fallback.url().queryParameter("after"));
      assertEquals("1",after(relay,120000).header("HCW-Stream"));
    }
  }

  @Test public void subscriptionChangeHonorsServerBackoff() throws Exception {
    try (var relay=relay(429,"75")) {
      long start=KillCamRuntime.now();
      after(relay,0);
      relay.notices(true);
      relay.poll(start+74999);
      assertTrue(requests.isEmpty());
      assertNull(after(relay,85000).header("HCW-Stream"));
      assertEquals("1",after(relay,175000).header("HCW-Stream"));
    }
  }

  @Test public void proxyLimitWithoutRetryAfterBacksOffAndUsesClassic() throws Exception {
    try (var relay=relay(429,null)) {
      long start=KillCamRuntime.now();
      after(relay,0);
      relay.poll(start+4999);
      assertTrue(requests.isEmpty());
      assertNull(after(relay,15000).header("HCW-Stream"));
      assertEquals("1",after(relay,105000).header("HCW-Stream"));
    }
  }

  @Test public void brokenHandshakeDoesNotAdvanceTheSubscription() throws Exception {
    for (byte[] opening : new byte[][]{{}, {4}, {3,97}, {1}, {0,4}}) {
      wire.reset();
      out.write(opening);
      try (var relay=relay(false)) {
        poll(relay);
        waitForIdle();
        if (opening.length<1 || opening[0]!=0) {
          assertNull(relay.capabilities);
          assertNull(relay.removed);
        }
        var retry=poll(relay);
        assertNull(retry.header("HCW-Stream"));
        assertEquals(opening.length>0 && opening[0]==0 ? "20" : "-1",retry.url().queryParameter("after"));
        assertNull(relay.nextEvent());
        waitForIdle();
      }
    }
  }

  @Test public void fullQueueResumesPreciselyAfterLastQueuedReplay() throws Exception {
    out.writeByte(0);
    for (int i=21;i<=85;i++) frame(1,i,new byte[]{1,(byte)i});
    try (var relay=relay(false)) {
      poll(relay);
      waitForIdle();
      relay.poll(KillCamRuntime.now()+10_000);
      assertTrue(requests.isEmpty());
      assertEquals(21,relay.nextEvent().archiveId);
      var next=poll(relay);
      assertEquals("1",next.header("HCW-Stream"));
      assertEquals("84",next.url().queryParameter("after"));
      for (int i=22;i<=84;i++) assertEquals(i,relay.nextEvent().archiveId);
      assertNull(relay.nextEvent());
    }
  }

  @Test public void serverBackoffPrecedesClassicFallbackAndLaterRenegotiation() throws Exception {
    for (int status : new int[]{503,429}) {
      int minimum=status==503 ? 5 : 12;
      try (var relay=relay(status,status==503 ? "1" : "12")) {
        long start=KillCamRuntime.now();
        poll(relay);
        waitForIdle();
        relay.poll(start+minimum*1000-1);
        assertTrue(requests.isEmpty());
        relay.poll(KillCamRuntime.now()+minimum*1000+10000);
        var retry=requests.poll(2,TimeUnit.SECONDS);
        assertNotNull(retry);
        assertNull(retry.header("HCW-Stream"));
        assertEquals("-1",retry.url().queryParameter("after"));
        waitForIdle();
        relay.poll(KillCamRuntime.now()+TimeUnit.MINUTES.toMillis(6));
        var probe=requests.poll(2,TimeUnit.SECONDS);
        assertNotNull(probe);
        assertEquals("1",probe.header("HCW-Stream"));
        assertEquals("20",probe.url().queryParameter("after"));
        waitForIdle();
      }
    }
  }

  @Test public void changeOfSourcesDropsQueuedReplaysAndPriorCursor() throws Exception {
    out.writeByte(0);
    frame(1,21,new byte[]{1,2});
    out.writeByte(4);
    try (var relay=relay(false)) {
      poll(relay);
      waitForIdle();
      relay.sources(7);
      assertNull(relay.nextEvent());
      assertNull(relay.capabilities);
      var next=poll(relay);
      assertEquals("-1",next.url().queryParameter("after"));
      assertEquals("7",next.header("HCW-Death-Types"));
    }
  }

  @Test public void noViewingStillAllowsSharingAndKeepsWitnessFeedFiltered() throws Exception {
    try (var relay=relay(true)) {
      relay.sources(0);
      relay.contributing(true);
      var probe=poll(relay);
      assertEquals("-1",probe.url().queryParameter("after"));
      assertNull(probe.header("HCW-Stream"));
      assertNull(probe.header("HCW-Terrain"));
      assertNull(probe.header(HcwNotice.HEADER));
      waitForIdle();
      assertTrue(relay.capabilities.uploads);
      var filtered=poll(relay);
      assertEquals("0",filtered.header("HCW-Death-Types"));
      assertEquals(HcwNotice.OFFER,filtered.header(HcwNotice.HEADER));
      waitForIdle();
      assertTrue(relay.capabilities.realView);
      assertTrue(relay.capabilities.impacts);
      assertNull(relay.nextEvent());
      relay.contributing(false);
      relay.poll(KillCamRuntime.now()+10_000);
      assertTrue(requests.isEmpty());
    }
  }

  @Test public void capabilityProbeRejectsClipsAndStreams() throws Exception {
    out.writeByte(0);
    frame(1,21,new byte[]{1,2});
    out.writeByte(4);
    try (var relay=relay(false)) {
      relay.sources(0);
      poll(relay);
      waitForIdle();
      assertNull(relay.nextEvent());
      assertNull(relay.capabilities);
      var retry=poll(relay);
      assertEquals("-1",retry.url().queryParameter("after"));
      assertNull(retry.header("HCW-Stream"));
    }
  }

  @Test public void multiFrameNoticeAndCleanRollover() throws Exception {
    byte[] clip = ReplayPairTest.packet(ReplayPairTest.recording(false));
    out.writeByte(0);
    frame(1,21,clip);
    out.writeByte(0);
    frame(2,22,HcwNotice.parse("Demo (50) was killed in Lumbridge.",(int)(System.currentTimeMillis()/1000)).bytes());
    frame(1,24,clip);
    out.writeByte(4);
    try (var relay=relay(false)) {
      relay.notices(true);
      assertEquals("1",poll(relay).header("HCW-Stream"));
      var next=poll(relay);
      assertEquals("1",next.header("HCW-Stream"));
      assertEquals("24",next.url().queryParameter("after"));
      assertEquals("10,12",relay.removed);
      assertTrue(relay.capabilities.impacts);
      var first=relay.nextEvent();
      assertEquals(21,first.archiveId);
      assertArrayEquals(clip,first.data);
      assertNotNull(relay.nextEvent().notice);
      assertEquals(24,relay.nextEvent().archiveId);
      assertNull(relay.nextEvent());
    }
  }

  @Test public void ignoredHeaderFallsBackToOriginalPoll() throws Exception {
    try (var relay=relay(true)) {
      var first=poll(relay);
      assertEquals("1",first.header("HCW-Stream"));
      assertEquals("1",first.header("HCW-Terrain"));
      var next=poll(relay);
      assertNull(next.header("HCW-Stream"));
      assertNull(next.header("HCW-Terrain"));
      assertEquals("20",next.url().queryParameter("after"));
      assertNull(relay.nextEvent());
    }
  }

  @Test public void unsolicitedOrDamagedTerrainResumesOnceFromLastGoodFrame() throws Exception {
    out.writeByte(0);
    frame(1,21,new byte[]{1,2});
    frame(5,22,new byte[]{0x48,0x43,0x54,0x31,0,1});
    frame(1,23,new byte[]{3,4});
    for (boolean negotiated : new boolean[]{false,true}) {
      try (var relay=relay(200,null,1,negotiated)) {
        long start=KillCamRuntime.now();
        var first=after(relay,0);
        assertEquals("1",first.header("HCW-Stream"));
        assertEquals("1",first.header("HCW-Terrain"));
        assertEquals(21,relay.nextEvent().archiveId);
        assertNull(relay.nextEvent());
        relay.poll(start+1499);
        assertTrue(requests.isEmpty());
        var fallback=after(relay,6000);
        assertEquals("21",fallback.url().queryParameter("after"));
        assertNull(fallback.header("HCW-Stream"));
        assertNull(fallback.header("HCW-Terrain"));
        var next=after(relay,240_000);
        assertNull(next.header("HCW-Stream"));
        assertNull(next.header("HCW-Terrain"));
        assertNull(relay.nextEvent());
      }
    }
  }

  @Test public void badFramesResumeFromLastCompleteReplay() throws Exception {
    for(int condition=0;condition<5;condition++) {
      wire.reset();
      out.writeByte(0);
      frame(1,21,new byte[]{1,2});
      out.writeByte(condition==0 ? 123 : 1);
      out.writeLong(condition==1 ? 21 : 22);
      out.writeLong(System.currentTimeMillis());
      out.writeInt(condition==2 ? Integer.MAX_VALUE : condition==3 ? -1 : 2);
      out.writeByte(3);
      if (condition!=4) out.writeByte(4);
      try (var relay=relay(false)) {
        poll(relay);
        var next=poll(relay);
        assertNull(next.header("HCW-Stream"));
        assertEquals("21",next.url().queryParameter("after"));
        assertArrayEquals(new byte[]{1,2},relay.nextEvent().data);
        assertNull(relay.nextEvent());
      }
    }
  }
}
