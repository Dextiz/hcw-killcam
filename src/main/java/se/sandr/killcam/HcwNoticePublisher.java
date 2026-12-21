package se.sandr.killcam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** The single provisioned installation can send public HCW notices. A viewer never gets a key. */
final class HcwNoticePublisher {
  private static final MediaType TYPE = MediaType.parse(HcwNotice.TYPE);
  private final OkHttpClient http;
  private final HttpUrl endpoint;
  private final String authorization;
  private final Deque<HcwNotice> pending = new ArrayDeque<>();
  private Call sending;
  private boolean enabled;
  private long retryAt;

  static HcwNoticePublisher provisioned(KillCamRuntime.PluginDirectory dir, OkHttpClient http, HttpUrl relay) {
    if (relay == null) return null;
    try {
      // Deliberately outside RuneLite profiles, normal settings and all distributed jars.
      var file = dir.get().joinSegment("hcw-announcements.key");
      if (!file.exists() || file.size() > 66) return null;
      try (var input = file.openInputStream()) {
        String key = new String(input.readNBytes(67), StandardCharsets.US_ASCII).strip();
        if (key.matches("[a-f0-9]{64}")) return new HcwNoticePublisher(http,relay,key);
      }
    } catch (IOException | SecurityException unavailable) {
      // A missing private source must never interrupt replay recording or viewing.
    }
    return null;
  }

  private HcwNoticePublisher(OkHttpClient http, HttpUrl relay, String key) {
    this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(4,TimeUnit.SECONDS).build();
    endpoint = relay.newBuilder().query(HcwNotice.QUERY).build();
    authorization = "Bearer " + key;
  }

  synchronized void enable(boolean sharing) {
    enabled = sharing;
    if (!sharing) clear();
  }

  synchronized void clear() {
    pending.clear();
    if (sending != null) sending.cancel();
    sending = null;
    retryAt = 0;
  }

  synchronized void offer(String line, int seconds, long now) {
    if (!enabled || pending.size() >= 16 || line == null) return;
    // Game names can use underscores for spaces. Normalize only the killer prefix,
    // preserving the victim spelling used by the local replay matcher.
    HcwNotice notice = HcwNotice.parse(line,seconds);
    if (notice == null && line.indexOf('_') >= 0) {
      int split = line.indexOf(" killed ");
      if (split > 0 && split <= 12) {
        line = line.substring(0,split).replace('_',' ').strip() + line.substring(split);
        notice = HcwNotice.parse(line,seconds);
      }
    }
    if (notice == null || Math.abs(now/1000 - seconds) > 15) return;
    for (HcwNotice old : pending) if (old.text.equals(line)) return;
    pending.addLast(notice);
    tick(now);
  }

  synchronized void tick(long now) {
    if (!enabled || sending != null || now < retryAt) return;
    while (!pending.isEmpty() && Math.abs(now/1000 - pending.getFirst().timestamp) > 15) pending.removeFirst();
    if (pending.isEmpty()) return;
    Request request = new Request.Builder().url(endpoint).header("Authorization",authorization)
        .header("Cache-Control","no-store").put(RequestBody.create(TYPE,pending.getFirst().bytes())).build();
    sending = http.newCall(request);
    sending.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException failed) { complete(call, true); }
      @Override public void onResponse(Call call, Response response) {
        try (Response reply = response) {
          complete(call, reply.code()==408 || reply.code()==429 || reply.code()>=500);
        }
      }
    });
  }

  private synchronized void complete(Call call, boolean transientError) {
    if (call != sending) return;
    sending = null;
    if (transientError && retryAt == 0) retryAt = System.currentTimeMillis() + 5000;
    else {
      pending.removeFirst();
      retryAt = 0;
    }
  }
}
