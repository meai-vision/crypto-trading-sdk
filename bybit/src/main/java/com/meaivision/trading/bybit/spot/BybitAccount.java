package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The Unified Trading Account. */
final class BybitAccount implements SpotAccount {

  /** The longest span Bybit lists in one request. */
  private static final Duration SPAN = Duration.ofDays(7);

  /** How far back Bybit keeps trades. */
  private static final Duration KEPT = Duration.ofDays(729);

  private final BybitApi api;
  private final ServerClock clock;

  BybitAccount(BybitApi api, ServerClock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public Balance balance(String asset) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("accountType", "UNIFIED");
    query.put("coin", asset);
    return api.get(
        "/v5/account/wallet-balance",
        query,
        result -> {
          for (JsonNode coin : result.path("list").path(0).path("coin")) {
            if (asset.equals(coin.path("coin").asText())) {
              BigDecimal locked = new BigDecimal(coin.path("locked").asText("0"));
              return new Balance(asset, number(coin, "walletBalance").subtract(locked), locked);
            }
          }
          return Balance.none(asset);
        });
  }

  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    Instant now = clock.now();
    Instant oldest = now.minus(KEPT);
    Instant from = since.isBefore(oldest) ? oldest : since;
    List<Fill> fills = new ArrayList<>();
    while (from.isBefore(now.plus(Duration.ofMinutes(1)))) {
      Instant to = from.plus(SPAN);
      addSpan(instrument, from, to, fills);
      from = to.plusMillis(1);
    }
    fills.sort(Comparator.comparing(Fill::time).thenComparing(Fill::tradeId));
    return fills;
  }

  private void addSpan(Instrument instrument, Instant from, Instant to, List<Fill> fills) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("category", BybitOrderMapper.CATEGORY);
    query.put("symbol", BybitOrderMapper.symbol(instrument));
    query.put("startTime", Long.toString(from.toEpochMilli()));
    query.put("endTime", Long.toString(to.toEpochMilli()));
    query.put("execType", "Trade");
    query.put("limit", "100");
    String cursor = "";
    do {
      if (!cursor.isEmpty()) {
        query.put("cursor", cursor);
      }
      JsonNode page = api.get("/v5/execution/list", query, result -> result);
      for (JsonNode execution : page.path("list")) {
        fills.add(fill(instrument, execution));
      }
      cursor = page.path("list").isEmpty() ? "" : page.path("nextPageCursor").asText("");
    } while (!cursor.isEmpty());
  }

  static Fill fill(Instrument instrument, JsonNode execution) {
    return new Fill(
        instrument,
        text(execution, "execId"),
        BybitOrderMapper.clientId(execution),
        text(execution, "orderId"),
        BybitOrderMapper.side(text(execution, "side")),
        number(execution, "execPrice"),
        number(execution, "execQty"),
        number(execution, "execFee"),
        text(execution, "feeCurrency"),
        JsonFields.time(execution, "execTime"));
  }
}
