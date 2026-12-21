package se.sandr.killcam;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.runelite.api.events.ChatMessage;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** A short-lived assignment on an existing poll. No persistent ID, file, or secret in the plugin. */
final class HcwNoticePublisher {
  private static final MediaType TYPE = MediaType.parse(HcwNotice.TYPE);
  private static final Pattern GRANT = Pattern.compile(HcwNotice.LEASE + "[a-f0-9]{32}");
  private final OkHttpClient http;
  private final HttpUrl endpoint;
  private final Deque<HcwNotice> pending = new ArrayDeque<>();
  private final Deque<HcwNotice> recent = new ArrayDeque<>();
  private Call sending;
  private String lease;
  private long validUntil, retryAt;

  HcwNoticePublisher(OkHttpClient http, HttpUrl relay) {
    // The parent client already disables cookies, redirects and automatic connection retries.
    this.http = http.newBuilder().callTimeout(4, TimeUnit.SECONDS).build();
    endpoint = relay.newBuilder().query(HcwNotice.QUERY).build();
  }

  synchronized void assignment(String header, long now) {
    if (header == null || !GRANT.matcher(header).matches()) {
      clear();
      return;
    }
    if (!header.equals(lease)) clear();
    lease = header;
    validUntil = now + 40_000;
  }

  synchronized void clear() {
    pending.clear();
    recent.clear();
    if (sending != null) sending.cancel();
    sending = null;
    lease = null;
    retryAt = 0;
  }

  synchronized void offer(ChatMessage event, long now) {
    if (lease == null || now >= validUntil || pending.size() >= 16) return;
    HcwNotice notice = DeathBroadcast.publicNotice(event, now);
    if (notice == null) return;
    String key = notice.key();
    for (HcwNotice old : recent) if (old.key().equals(key)) return;
    if (recent.size() >= 64) recent.removeFirst();
    recent.addLast(notice);
    pending.addLast(notice);
    tick(now);
  }

  synchronized void tick(long now) {
    if (lease == null) return;
    if (now >= validUntil) { clear(); return; }
    while (!recent.isEmpty() && now / 1000 - recent.getFirst().timestamp > 30) recent.removeFirst();
    if (sending != null || now < retryAt) return;
    while (!pending.isEmpty() && Math.abs(now / 1000 - pending.getFirst().timestamp) > 15) {
      pending.removeFirst();
      retryAt = 0;
    }
    if (pending.isEmpty()) return;
    Request request = new Request.Builder().url(endpoint).header(HcwNotice.HEADER, lease)
        .header("Cache-Control", "no-store").put(RequestBody.create(TYPE, pending.getFirst().bytes())).build();
    sending = http.newCall(request);
    sending.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException failed) { complete(call, true); }
      @Override public void onResponse(Call call, Response response) {
        try (Response reply = response) {
          complete(call, reply.code() == 408 || reply.code() == 429 || reply.code() >= 500);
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
