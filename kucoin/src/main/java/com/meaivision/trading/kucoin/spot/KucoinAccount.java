package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.util.JsonFields;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The "trade" account; money in the main account cannot be traded until it is moved there. */
final class KucoinAccount implements SpotAccount {

  /** The longest span KuCoin lists in one request. */
  private static final Duration SPAN = Duration.ofDays(7);

  /** Trades older than this are not asked for. */
  private static final Duration KEPT = Duration.ofDays(180);

  private static final int PAGE = 100;

  private final KucoinApi api;
  private final KucoinOrders orders;
  private final ServerClock clock;

  KucoinAccount(KucoinApi api, KucoinOrders orders, ServerClock clock) {
    this.api = api;
    this.orders = orders;
    this.clock = clock;
  }

  @Override
  public List<Balance> balances() {
    return api.get(
        "/api/v1/accounts",
        Map.of("type", "trade"),
        data -> {
          Map<String, Balance> held = new LinkedHashMap<>();
          for (JsonNode account : data) {
            String asset = text(account, "currency");
            Balance before = held.getOrDefault(asset, Balance.none(asset));
            held.put(
                asset,
                new Balance(
                    asset,
                    before.free().add(number(account, "available")),
                    before.locked().add(number(account, "holds"))));
          }
          return held.values().stream().filter(balance -> !balance.isEmpty()).toList();
        });
  }

  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    Instant now = clock.now();
    Instant oldest = now.minus(KEPT);
    Instant from = since.isBefore(oldest) ? oldest : since;
    // by trade id, so that a span answered with another's trades cannot count one twice
    Map<String, Fill> fills = new LinkedHashMap<>();
    while (from.isBefore(now.plus(Duration.ofMinutes(1)))) {
      Instant to = from.plus(SPAN);
      addSpan(instrument, from, to, fills);
      from = to.plusMillis(1);
    }
    return fills.values().stream()
        .filter(fill -> !fill.time().isBefore(since))
        .sorted(Comparator.comparing(Fill::time).thenComparing(Fill::tradeId))
        .toList();
  }

  /** The trades of one order. */
  List<Fill> fillsOfOrder(Instrument instrument, String orderId) {
    Map<String, Fill> fills = new LinkedHashMap<>();
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", KucoinOrderMapper.symbol(instrument));
    query.put("orderId", orderId);
    addPages(instrument, query, fills);
    return List.copyOf(fills.values());
  }

  private void addSpan(Instrument instrument, Instant from, Instant to, Map<String, Fill> fills) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", KucoinOrderMapper.symbol(instrument));
    query.put("startAt", Long.toString(from.toEpochMilli()));
    query.put("endAt", Long.toString(to.toEpochMilli()));
    addPages(instrument, query, fills);
  }

  private void addPages(Instrument instrument, Map<String, String> query, Map<String, Fill> fills) {
    query.put("limit", Integer.toString(PAGE));
    JsonNode page;
    do {
      page = api.get("/api/v1/hf/fills", query, data -> data);
      for (JsonNode trade : page.path("items")) {
        Fill fill = fill(instrument, trade);
        fills.put(fill.tradeId(), fill);
      }
      query.put("lastId", page.path("lastId").asText());
    } while (page.path("items").size() == PAGE);
  }

  private Fill fill(Instrument instrument, JsonNode trade) {
    String orderId = text(trade, "orderId");
    return new Fill(
        instrument,
        text(trade, "tradeId"),
        orders.nameOf(orderId, instrument),
        orderId,
        KucoinOrderMapper.side(text(trade, "side")),
        number(trade, "price"),
        number(trade, "size"),
        number(trade, "fee"),
        text(trade, "feeCurrency"),
        JsonFields.time(trade, "createdAt"));
  }
}
