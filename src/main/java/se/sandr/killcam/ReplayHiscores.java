package se.sandr.killcam;

import com.google.gson.Gson;
import java.io.Reader;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.inject.Inject;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;
import okhttp3.*;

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
    var entries = new EnumMap<HiscoreSkill, Row>(HiscoreSkill.class);
    for (var row : response.skills) {
      var key = SKILLS.get(row.name);
      if (key != null && key.getType() != HiscoreSkillType.BOSS) entries.put(key, row);
    }
    for (var row : response.activities) {
      var key = SKILLS.get(row.name);
      if (key != null && key.getType() == HiscoreSkillType.BOSS && row.score > 0 && row.score <= Integer.MAX_VALUE)
        entries.put(key, row);
    }

    Row highest = EMPTY, best = EMPTY;
    HiscoreSkill skill = null, boss = null;
    for (var key : entries.keySet()) {
      var row = entries.get(key);
      if (key.getType() == HiscoreSkillType.SKILL && row.level > 0
          && (row.level > highest.level || row.level == highest.level && row.xp > highest.xp)) {
        skill = key;
        highest = row;
      }
      if (key.getType() == HiscoreSkillType.BOSS && row.rank > 0
          && (row.score > best.score || row.score == best.score && row.rank < best.rank)) {
        boss = key;
        best = row;
      }
    }
    return new ReplayStats(entries.getOrDefault(HiscoreSkill.OVERALL, EMPTY).level, highest.level,
        skill, boss, (int) best.score, best.rank);
  }

  private static final Row EMPTY = new Row();

  private static final class Rows {
    Row[] skills, activities;
  }

  private static final class Row {
    String name;
    int rank, level;
    long xp, score;
  }
}
