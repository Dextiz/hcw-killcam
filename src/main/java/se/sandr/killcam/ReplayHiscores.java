package se.sandr.killcam;

import com.google.gson.Gson;
import java.io.Reader;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.inject.Inject;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/** Optional event-time boss ranking. Playback and manual uploads never invoke this service. */
final class ReplayHiscores {
  private static final HttpUrl ENDPOINT = HttpUrl.get("https://hcw.sandr.se/api/killcam/hiscores");
  private static final long MAX_RESPONSE = 128 * 1024;
  private static final Map<String, HiscoreSkill> SKILLS = Arrays.stream(HiscoreSkill.values())
      .collect(Collectors.toUnmodifiableMap(HiscoreSkill::getName, Function.identity()));
  private final OkHttpClient http;
  private final Gson gson;
  private final ReplayNetwork.Scope requests = new ReplayNetwork.Scope();

  @Inject
  ReplayHiscores(OkHttpClient http, Gson gson) {
    this.http = ReplayNetwork.timed(http, 6);
    this.gson = gson;
  }

  synchronized CompletableFuture<ReplayStats> atDeath(String name, boolean sharing) {
    if (!sharing || name == null) return CompletableFuture.completedFuture(null);
    String player = name.replace('\u00a0', ' ').strip();
    if (!ReplayArchiveClient.validPlayer(player)) return CompletableFuture.completedFuture(null);

    Request request = new Request.Builder()
        .url(ENDPOINT.newBuilder().addQueryParameter("player", player).build())
        .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
        .header("Accept", "application/json")
        .header("User-Agent", KillCamPlugin.NAME + " by SANDR (https://hcw.sandr.se/)").build();
    return requests.request(http.newCall(request),
        response -> ReplayNetwork.json(response, MAX_RESPONSE, this::read), Function.identity()).exceptionally(error -> null);
  }

  synchronized void cancel() { requests.cancel(); }

  private ReplayStats read(Reader json) {
    Rows response = gson.fromJson(json, Rows.class);
    if (response == null || response.skills == null || response.activities == null) return null;
    Map<HiscoreSkill, Row> entries = new EnumMap<>(HiscoreSkill.class);
    for (Row row : response.skills) {
      HiscoreSkill skill = SKILLS.get(row.name);
      if (skill != null && skill.getType() != HiscoreSkillType.BOSS) entries.put(skill, row);
    }
    for (Row row : response.activities) {
      HiscoreSkill skill = SKILLS.get(row.name);
      if (skill != null && skill.getType() == HiscoreSkillType.BOSS && row.score > 0 && row.score <= Integer.MAX_VALUE)
        entries.put(skill, row);
    }
    // EnumMap keeps the original deterministic skill ordering for ties, including repeated rows.
    Row overall = entries.get(HiscoreSkill.OVERALL), highest = null, best = null;
    HiscoreSkill skill = null, boss = null;
    for (var entry : entries.entrySet()) {
      Row row = entry.getValue();
      switch (entry.getKey().getType()) {
        case SKILL:
          if (row.level > 0 && (highest == null || row.level > highest.level
              || row.level == highest.level && row.xp > highest.xp)) {
            skill = entry.getKey();
            highest = row;
          }
          break;
        case BOSS:
          if (row.rank > 0 && (best == null || row.rank < best.rank || row.rank == best.rank && row.score > best.score)) {
            boss = entry.getKey();
            best = row;
          }
          break;
        default:
          break;
      }
    }
    return new ReplayStats(overall == null ? 0 : overall.level, highest == null ? 0 : highest.level,
        skill, boss, best == null ? 0 : (int) best.score, best == null ? 0 : best.rank);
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
