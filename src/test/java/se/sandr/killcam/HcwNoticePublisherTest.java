package se.sandr.killcam;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.api.ChatMessageType;
import net.runelite.api.events.ChatMessage;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;
import static org.junit.Assert.*;

/** No network. Await callback completion before advancing the client tick clock. */
public class HcwNoticePublisherTest {
  private static final String GRANT = HcwNotice.LEASE + "3".repeat(32);
  private static final String LINE = "Example(975) was killed in Varlamore.";

  @Test public void onlyAssignedSessionsSendAndTransientErrorsRetryOnce() throws Exception {
    var requests = new LinkedBlockingQueue<Request>();
    var done = new LinkedBlockingQueue<Boolean>();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      requests.add(chain.request());
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(502).message("Temporary error").body(ResponseBody.create(null, new byte[0])).build();
    }).build();
    http.dispatcher().setIdleCallback(() -> done.add(true));
    var sender = new HcwNoticePublisher(http, HttpUrl.get("https://relay.example.test/events"));
    try {
      long now = System.currentTimeMillis();
      var line = new ChatMessage(null, ChatMessageType.GAMEMESSAGE, "", LINE, "", (int)(now / 1000));
      for (String invalid : new String[]{null, "1", HcwNotice.OFFER, GRANT + "extra"}) {
        sender.assignment(invalid, now);
        sender.offer(line, now);
      }
      assertEquals(0, http.dispatcher().runningCallsCount());
      assertTrue(requests.isEmpty());
      sender.assignment(GRANT, now);
      sender.offer(line, now);
      assertEquals(true, done.poll(5, TimeUnit.SECONDS));
      var sent = requests.remove();
      assertEquals("PUT", sent.method());
      assertEquals(HcwNotice.QUERY, sent.url().query());
      assertEquals(GRANT, sent.header(HcwNotice.HEADER));
      assertNull(sent.header("Authorization"));
      var body = new Buffer();
      sent.body().writeTo(body);
      assertEquals(now / 1000 + "\n" + LINE, body.readUtf8());
      sender.tick(now + 4_999);
      assertEquals(0, http.dispatcher().runningCallsCount());
      assertTrue(requests.isEmpty());
      sender.tick(System.currentTimeMillis() + 5_000);
      assertEquals(true, done.poll(5, TimeUnit.SECONDS));
      assertEquals(GRANT, requests.remove().header(HcwNotice.HEADER));
      sender.tick(now + 12_000);
      sender.offer(line, now + 12_000);
      sender.clear();
      sender.offer(line, now + 13_000);
      assertEquals(0, http.dispatcher().runningCallsCount());
      assertTrue(requests.isEmpty());
    } finally {
      sender.clear();
      http.dispatcher().executorService().shutdown();
    }
  }
}
