package se.sandr.killcam;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.Gson;
import java.io.IOException;
import java.io.Reader;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.inject.Inject;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;
import net.runelite.client.hiscore.Skill;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Looks up the subject of a shared HCW replay without changing the replay packet. */
final class ReplayHiscores {
  private static final HttpUrl ENDPOINT = HttpUrl.get("https://hcw.sandr.se/api/killcam/hiscores");
  private static final long MAX_RESPONSE = 128 * 1024;
  private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9 _-]{1,12}");
  private static final Map<String, HiscoreSkill> SKILLS = Arrays.stream(HiscoreSkill.values())
      .collect(Collectors.toUnmodifiableMap(HiscoreSkill::getName, Function.identity()));
  private static final Comparator<Skill> SKILL_ORDER =
      Comparator.comparingInt(Skill::getLevel).thenComparingLong(Skill::getExperience);
  private static final Comparator<Skill> BOSS_ORDER =
      Comparator.comparingInt((Skill row) -> -row.getRank()).thenComparingInt(Skill::getLevel);

  private final OkHttpClient http;
  private final Gson gson;
  private final Cache<String, ReplayStats> recent =
      CacheBuilder.newBuilder().maximumSize(128).expireAfterWrite(5, TimeUnit.MINUTES).build();
  private final Set<Call> requests = new HashSet<>();

  @Inject
  ReplayHiscores(OkHttpClient http, Gson gson) {
    this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build();
    this.gson = gson;
  }

  synchronized CompletableFuture<ReplayStats> lookup(ReplayClip clip, boolean online, String viewerName) {
    return lookupPlayer(clip.name, online && clip.fromRelay && ReplayCodec.eligibleForRelay(clip), viewerName);
  }

  synchronized CompletableFuture<ReplayStats> lookupPlayer(String name, boolean online, String viewerName) {
    if (!online)
      return CompletableFuture.completedFuture(null);
    String player = name.replace('\u00a0', ' ').strip();
    String key = RecentDeaths.playerKey(player);
    if (!USERNAME.matcher(player).matches() || viewerName != null && key.equals(RecentDeaths.playerKey(viewerName)))
      return CompletableFuture.completedFuture(null);
    ReplayStats cached = recent.getIfPresent(key);
    if (cached != null) return CompletableFuture.completedFuture(cached);

    Request request = new Request.Builder()
        .url(ENDPOINT.newBuilder().addQueryParameter("player", player).build())
        .header("Accept", "application/json")
        .header("User-Agent", "HCW Kill Cam by SANDR (https://hcw.sandr.se/)").build();
    var result = new CompletableFuture<ReplayStats>();
    Call call = http.newCall(request);
    requests.add(call);
    call.enqueue(new Callback() {
      @Override public void onFailure(Call failed, IOException error) {
        complete(failed, key, result, null);
      }

      @Override public void onResponse(Call received, Response response) {
        ReplayStats stats = null;
        try (Response value = response) {
          ResponseBody body = value.body();
          if (value.isSuccessful() && body != null && body.contentLength() <= MAX_RESPONSE
              && !body.source().request(MAX_RESPONSE + 1)) stats = read(body.charStream());
        } catch (IOException | RuntimeException invalidResponse) {
          // The replay card still displays locally available fields when Hiscores is unavailable.
        }
        complete(received, key, result, stats);
      }
    });
    return result;
  }

  synchronized void cancel() {
    for (Call call : requests) call.cancel();
    requests.clear();
  }

  private void complete(Call call, String key, CompletableFuture<ReplayStats> result, ReplayStats stats) {
    synchronized (this) {
      if (!requests.remove(call)) stats = null;
      if (stats != null) recent.put(key, stats);
    }
    result.complete(stats);
  }

  private ReplayStats read(Reader json) {
    Rows response = gson.fromJson(json, Rows.class);
    if (response == null || response.skills == null || response.activities == null) return null;
    Map<HiscoreSkill, Skill> entries = new EnumMap<>(HiscoreSkill.class);
    for (Row row : response.skills) {
      HiscoreSkill skill = SKILLS.get(row.name);
      if (skill != null && skill.getType() != HiscoreSkillType.BOSS)
        entries.put(skill, new Skill(row.rank, row.level, row.xp));
    }
    for (Row row : response.activities) {
      HiscoreSkill boss = SKILLS.get(row.name);
      if (boss != null && boss.getType() == HiscoreSkillType.BOSS && row.score > 0 && row.score <= Integer.MAX_VALUE)
        entries.put(boss, new Skill(row.rank, (int) row.score, -1));
    }
    Skill overall = entries.get(HiscoreSkill.OVERALL);
    HiscoreSkill highest = null, bestBoss = null;
    Skill top = null, boss = null;
    for (var entry : entries.entrySet()) {
      Skill row = entry.getValue();
      if (row.getLevel() <= 0) continue;
      if (entry.getKey().getType() == HiscoreSkillType.SKILL && (top == null || SKILL_ORDER.compare(row, top) > 0)) {
        highest = entry.getKey();
        top = row;
      }
      if (entry.getKey().getType() == HiscoreSkillType.BOSS && row.getRank() > 0
          && (boss == null || BOSS_ORDER.compare(row, boss) > 0)) {
        bestBoss = entry.getKey();
        boss = row;
      }
    }
    return new ReplayStats(overall == null ? 0 : overall.getLevel(), top == null ? 0 : top.getLevel(),
        highest, bestBoss, boss == null ? 0 : boss.getLevel(), boss == null ? 0 : boss.getRank());
  }

  private static final class Rows {
    Row[] skills, activities;
  }

  private static final class Row {
    String name;
    int rank, level;
    long xp, score;
  }
}
