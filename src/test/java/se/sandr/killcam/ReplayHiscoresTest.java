package se.sandr.killcam;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.runelite.client.hiscore.HiscoreSkill;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class ReplayHiscoresTest {
  @Test public void onlyPermittedEventsRequestRankingAndTwoLivesNeverReuseProfile() throws Exception {
    var calls = new AtomicInteger();
    var requested = new AtomicReference<HttpUrl>();
    var http = new OkHttpClient.Builder().addInterceptor(chain -> {
      requested.set(chain.request().url());
      calls.incrementAndGet();
      String json = "{\"skills\":[{\"name\":\"Overall\",\"level\":2200},"
          + "{\"name\":\"Attack\",\"level\":99,\"xp\":14000000},"
          + "{\"name\":\"Hitpoints\",\"level\":99,\"xp\":15000000}],"
          + "\"activities\":[{\"name\":\"Obor\",\"rank\":240,\"score\":400},"
          + "{\"name\":\"Zulrah\",\"rank\":300,\"score\":400},"
          + "{\"name\":\"Vorkath\",\"rank\":-1,\"score\":900},"
          + "{\"name\":\"Bryophyta\",\"rank\":80,\"score\":150}]}";
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(200).message("OK").body(ResponseBody.create(MediaType.parse("application/json"), json)).build();
    }).build();
    var hiscores = new ReplayHiscores(http, new Gson());
    ReplayClip clip = ReplayFixture.clip(243);
    assertNull(hiscores.atDeath(clip.name, false).get(5, TimeUnit.SECONDS));
    assertNull(hiscores.atDeath("<invalid>", true).get(5, TimeUnit.SECONDS));
    assertEquals(0, calls.get());
    ReplayStats stats = hiscores.atDeath(clip.name, true).get(5, TimeUnit.SECONDS);
    assertNotNull(stats);
    assertEquals(2200, stats.total);
    assertEquals(HiscoreSkill.HITPOINTS, stats.skill);
    assertEquals(99, stats.level);
    assertEquals(HiscoreSkill.OBOR, stats.boss);
    assertEquals(400, stats.kc);
    assertEquals(240, stats.rank);
    assertEquals("hcw.sandr.se", requested.get().host());
    assertEquals("/api/killcam/hiscores", requested.get().encodedPath());
    assertEquals(Set.of("player"), requested.get().queryParameterNames());
    assertEquals(clip.name, requested.get().queryParameter("player"));
    assertEquals(1, calls.get());
    assertNotSame(stats, hiscores.atDeath(clip.name, true).get(5, TimeUnit.SECONDS));
    assertEquals(2, calls.get());
  }
}
