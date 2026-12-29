package se.sandr.killcam;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.math.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.IntToLongFunction;
import javax.inject.Inject;
import lombok.AllArgsConstructor;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.QuantityFormatter;
import okhttp3.*;

final class LocalBankValue {
  private static final MathContext DISPLAY_PRECISION = new MathContext(3, RoundingMode.DOWN);
  private static final String HCW_PRICES = "https://hcw.sandr.se/api/prices";
  private static final int MAX_RESPONSE = 2_000_000;
  private final ClientThread game;
  private final ItemManager items;
  private final Gson gson;
  private final OkHttpClient http;
  private Map<Integer, Long> bank = Map.of(), prices = Map.of();
  private String owner;
  private boolean ownerOnHcw;
  private Call request;
  private long nextRefresh;
  private volatile Estimate estimate;

  @Inject LocalBankValue(ClientThread game, ItemManager items, Gson gson, OkHttpClient http) {
    this.game = game;
    this.items = items;
    this.gson = gson;
    this.http = ReplayNetwork.timed(http, 15);
  }

  void remember(String player, ItemContainer container, boolean hcw, boolean online) {
    Map<Integer, Long> snapshot = new HashMap<>();
    for (var item : container.getItems()) {
      if (item == null) continue;
      int id = item.getId(), quantity = item.getQuantity();
      if (id <= 0 || quantity <= 0 || id == ItemID.BANK_FILLER) continue;
      if (currencyValue(id) == 0) {
        var original = items.getItemComposition(id);
        if (original.getPlaceholderTemplateId() != -1) continue;
        id = items.canonicalize(id);
        if (!items.getItemComposition(id).isTradeable()) continue;
      }
      snapshot.merge(id, (long) quantity, Long::sum);
    }
    owner = player;
    ownerOnHcw = hcw;
    bank = snapshot;
    estimate = hcw && !prices.isEmpty() ? estimate(player, bank, prices)
        : new Estimate(player, bank, id -> Math.max(0, items.getItemPrice(id)));
    if (online) refreshIfNeeded();
  }

  void refreshIfNeeded() {
    if (ownerOnHcw && request == null && System.currentTimeMillis() >= nextRefresh
        && bank.keySet().stream().anyMatch(id -> currencyValue(id) == 0)) {
      refresh();
    }
  }

  Report reportFor(String name, boolean hcw) {
    Estimate current = estimate;
    return current == null || ownerOnHcw != hcw
        || !current.owner.equalsIgnoreCase(name.replace('\u00a0', ' ').strip())
        ? null : current.report;
  }

  static String label(Report report) {
    if (report == null) return "-";
    return (report.partial ? "~" : "") + amount(report.gp);
  }

  static String amount(long gp) {
    if (gp < 1_000_000) return QuantityFormatter.quantityToStackSize(gp);
    BigDecimal value = BigDecimal.valueOf(gp).round(DISPLAY_PRECISION).stripTrailingZeros();
    int digits = value.precision() - value.scale();
    if (digits <= 9) return value.movePointLeft(6).toPlainString() + "M";
    if (digits <= 12) return value.movePointLeft(9).toPlainString() + "B";
    if (digits <= 15) return value.movePointLeft(12).toPlainString() + "T";
    return value.toString();
  }

  void stop() {
    cancelRefresh();
    owner = null;
    ownerOnHcw = false;
    bank = Map.of();
    estimate = null;
  }

  void cancelRefresh() {
    if (request != null) request.cancel();
    request = null;
  }

  private void refresh() {
    Request query = new Request.Builder().url(HCW_PRICES)
        .header("User-Agent", KillCamPlugin.NAME + " by SANDR (RuneLite HCW price estimate)")
        .header("Accept", "application/json").build();
    request = http.newCall(query);
    Call call = request;
    ReplayNetwork.response(call, response -> ReplayNetwork.json(response, MAX_RESPONSE,
        json -> parsePrices(gson.fromJson(json, JsonObject.class).getAsJsonObject("data"))))
        .whenComplete((quotes, error) -> complete(call, quotes));
  }

  private void complete(Call call, Map<Integer, Long> quotes) {
    game.invokeLater(() -> {
      if (request != call) return;
      request = null;
      if (quotes != null && !quotes.isEmpty()) {
        prices = quotes;
        nextRefresh = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(30);
        if (ownerOnHcw) estimate = estimate(owner, bank, prices);
      } else {
        nextRefresh = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1);
      }
    });
  }

  static Map<Integer, Long> parsePrices(JsonObject data) {
    Map<Integer, Long> quotes = new HashMap<>();
    data.entrySet().forEach(entry -> {
      if (!entry.getValue().isJsonObject()) return;
      JsonObject quote = entry.getValue().getAsJsonObject();
      long buy = side(quote, "high"), sell = side(quote, "low");
      long price = buy == 0 || sell == 0 ? Math.max(buy, sell) : (buy + sell) / 2;
      if (price > 0) quotes.put(Integer.parseInt(entry.getKey()), price);
    });
    return quotes;
  }

  private static long side(JsonObject quote, String side) {
    return quote.has(side) && quote.get(side).isJsonPrimitive()
        ? Math.max(0, quote.get(side).getAsInt()) : 0;
  }

  private static int currencyValue(int id) {
    return id == ItemID.COINS ? 1 : id == ItemID.PLATINUM ? 1000 : 0;
  }

  static Estimate estimate(String owner, Map<Integer, Long> bank, Map<Integer, Long> prices) {
    return new Estimate(owner, bank, id -> prices.getOrDefault(id, 0L));
  }

  static final class Estimate {
    final String owner;
    final Report report;

    Estimate(String name, Map<Integer, Long> bank, IntToLongFunction market) {
      owner = name.replace('\u00a0', ' ').strip();
      long total = 0;
      boolean partial = false;
      for (var stack : bank.entrySet()) {
        int id = stack.getKey();
        long price = currencyValue(id);
        if (price == 0) price = market.applyAsLong(id);
        if (price == 0) partial = true;
        else {
          long count = stack.getValue();
          total = count > (Long.MAX_VALUE - total) / price ? Long.MAX_VALUE : total + count * price;
        }
      }
      report = total == 0 && partial ? null : new Report(total, partial);
    }
  }

  @AllArgsConstructor
  static final class Report {
    final long gp;
    final boolean partial;
  }
}
