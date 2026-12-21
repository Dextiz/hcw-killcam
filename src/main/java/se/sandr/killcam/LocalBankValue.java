package se.sandr.killcam;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.QuantityFormatter;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Values the last local bank seen in the replay's world mode. */
final class LocalBankValue {
  private static final String UNKNOWN = "null";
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

  @Inject
  LocalBankValue(ClientThread game, ItemManager items, Gson gson, OkHttpClient http) {
    this.game = game;
    this.items = items;
    this.gson = gson;
    this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).callTimeout(15, TimeUnit.SECONDS).build();
  }

  void remember(String player, ItemContainer container, boolean hcw, boolean online) {
    Map<Integer, Long> snapshot = new HashMap<>();
    for (Item item : container.getItems()) {
      if (item == null) continue;
      int id = item.getId();
      if (id <= 0 || item.getQuantity() <= 0 || id == ItemID.BANK_FILLER) continue;
      if (currencyValue(id) == 0) {
        ItemComposition original = items.getItemComposition(id);
        if (original.getPlaceholderTemplateId() != -1) continue;
        id = items.canonicalize(id);
        if (!items.getItemComposition(id).isTradeable()) continue;
      }
      snapshot.merge(id, (long) item.getQuantity(), Long::sum);
    }
    owner = player;
    ownerOnHcw = hcw;
    bank = snapshot;
    Map<Integer, Long> quotes = hcw && !prices.isEmpty() ? prices : null;
    if (quotes == null) {
      quotes = new HashMap<>();
      for (int id : snapshot.keySet()) {
        if (currencyValue(id) == 0) {
          long price = items.getItemPrice(id);
          if (price > 0) quotes.put(id, price);
        }
      }
    }
    estimate = estimate(player, bank, quotes);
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
    if (report == null) return UNKNOWN;
    return (report.partial ? "~" : "") + QuantityFormatter.quantityToStackSize(report.gp);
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
    request.enqueue(new Callback() {
      @Override public void onFailure(Call call, IOException error) {
        complete(call, null);
      }

      @Override public void onResponse(Call call, Response response) {
        Map<Integer, Long> quotes = null;
        try (Response received = response) {
          ResponseBody body = received.body();
          if (received.isSuccessful() && body != null && body.contentLength() <= MAX_RESPONSE
              && !body.source().request(MAX_RESPONSE + 1L)) {
            JsonObject data = gson.fromJson(body.charStream(), JsonObject.class).getAsJsonObject("data");
            quotes = parsePrices(data);
          }
        } catch (IOException | RuntimeException error) {
          // Keep the last successful price list on a failed refresh.
        }
        complete(call, quotes);
      }
    });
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
    if (id == ItemID.COINS) return 1;
    if (id == ItemID.PLATINUM) return 1000;
    return 0;
  }

  static Estimate estimate(String owner, Map<Integer, Long> bank, Map<Integer, Long> prices) {
    long total = 0;
    int unpriced = 0;
    for (Map.Entry<Integer, Long> stack : bank.entrySet()) {
      int id = stack.getKey();
      long price = currencyValue(id);
      if (price == 0) price = prices.getOrDefault(id, 0L);
      if (price == 0) {
        unpriced++;
      } else {
        long quantity = stack.getValue();
        total = quantity > (Long.MAX_VALUE - total) / price ? Long.MAX_VALUE : total + quantity * price;
      }
    }
    return new Estimate(owner, total, unpriced);
  }

  static final class Estimate {
    final String owner;
    final Report report;

    Estimate(String owner, long total, int unpriced) {
      this.owner = owner.replace('\u00a0', ' ').strip();
      report = total == 0 && unpriced > 0 ? null : new Report(total, unpriced > 0);
    }
  }

  static final class Report {
    final long gp;
    final boolean partial;

    Report(long gp, boolean partial) {
      this.gp = gp;
      this.partial = partial;
    }
  }
}
