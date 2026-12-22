package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
import com.meaivision.trading.base.util.JsonFields;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Balances and past trades of a Binance spot account. */
final class BinanceAccount implements SpotAccount {

  private static final int PAGE = 1000;

  private final BinanceApi api;
  private final BinanceOrders orders;

  BinanceAccount(BinanceApi api, BinanceOrders orders) {
    this.api = api;
    this.orders = orders;
  }

  @Override
  public List<Balance> balances() {
    return api.signed(
        Method.GET,
        "/api/v3/account",
        Map.of("omitZeroBalances", "true"),
        20,
        BinanceAccount::balancesIn);
  }

  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    List<JsonNode> trades = tradesSince(instrument, since);
    Map<String, ClientOrderId> ids =
        orders.idsOf(instrument, trades.stream().map(trade -> text(trade, "orderId")).toList());
    return trades.stream().map(trade -> fill(instrument, trade, ids)).toList();
  }

  /**
   * Reads until a page comes back empty, not merely short: Binance limits some time queries to a
   * day, and whether a start time alone is one of them is not documented.
   */
  private List<JsonNode> tradesSince(Instrument instrument, Instant since) {
    List<JsonNode> trades = new ArrayList<>();
    Map<String, String> from = Map.of("startTime", Long.toString(since.toEpochMilli()));
    List<JsonNode> page = trades(instrument, from);
    while (!page.isEmpty()) {
      trades.addAll(page);
      long next = Long.parseLong(text(page.getLast(), "id")) + 1;
      page = trades(instrument, Map.of("fromId", Long.toString(next)));
    }
    return trades;
  }

  private List<JsonNode> trades(Instrument instrument, Map<String, String> from) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", BinanceOrderMapper.symbol(instrument));
    parameters.putAll(from);
    parameters.put("limit", Integer.toString(PAGE));
    return api.signed(
        Method.GET,
        "/api/v3/myTrades",
        parameters,
        20,
        answer -> {
          List<JsonNode> trades = new ArrayList<>();
          answer.forEach(trades::add);
          return trades;
        });
  }

  private static Fill fill(Instrument instrument, JsonNode trade, Map<String, ClientOrderId> ids) {
    String orderId = text(trade, "orderId");
    return new Fill(
        instrument,
        text(trade, "id"),
        ids.get(orderId),
        orderId,
        trade.path("isBuyer").asBoolean() ? Side.BUY : Side.SELL,
        number(trade, "price"),
        number(trade, "qty"),
        number(trade, "commission"),
        text(trade, "commissionAsset"),
        JsonFields.time(trade, "time"));
  }

  private static List<Balance> balancesIn(JsonNode answer) {
    JsonNode balances = answer.get("balances");
    if (balances == null) {
      throw new IllegalStateException("Binance sent no balances");
    }
    List<Balance> held = new ArrayList<>();
    for (JsonNode balance : balances) {
      held.add(
          new Balance(text(balance, "asset"), number(balance, "free"), number(balance, "locked")));
    }
    return held.stream().filter(balance -> !balance.isEmpty()).toList();
  }
}
