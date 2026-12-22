package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The trading account. */
final class OkxAccount implements SpotAccount {

  private final OkxApi api;
  private final OkxAlgoOrders algos;

  OkxAccount(OkxApi api, OkxAlgoOrders algos) {
    this.api = api;
    this.algos = algos;
  }

  @Override
  public List<Balance> balances() {
    return api.get(
        "/api/v5/account/balance",
        Map.of(),
        data -> {
          List<Balance> held = new ArrayList<>();
          for (JsonNode asset : data.path(0).path("details")) {
            String frozen = optional(asset, "frozenBal");
            held.add(
                new Balance(
                    text(asset, "ccy"),
                    number(asset, "availBal"),
                    frozen.isEmpty() ? BigDecimal.ZERO : new BigDecimal(frozen)));
          }
          return held.stream().filter(balance -> !balance.isEmpty()).toList();
        });
  }

  /** OKX keeps three months of trades and lists the newest first. */
  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("instType", OkxOrderMapper.SPOT);
    query.put("instId", OkxOrderMapper.instId(instrument));
    query.put("begin", Long.toString(Math.max(0, since.toEpochMilli())));
    query.put("limit", Integer.toString(OkxOrders.PAGE));
    List<JsonNode> listed = new ArrayList<>();
    JsonNode page;
    do {
      page = api.get("/api/v5/trade/fills-history", query, data -> data);
      page.forEach(listed::add);
      if (!page.isEmpty()) {
        query.put("after", text(page.get(page.size() - 1), "billId"));
      }
    } while (page.size() == OkxOrders.PAGE);
    if (listed.isEmpty()) {
      return List.of();
    }
    // a trade of a triggered order names only the ordinary order, not the caller's conditional one
    Map<String, String> names = algos.namesByOrderId(instrument);
    return listed.stream()
        .map(trade -> fill(instrument, trade, names.get(text(trade, "ordId"))))
        .filter(fill -> !fill.time().isBefore(since))
        .sorted(Comparator.comparing(Fill::time).thenComparing(Fill::tradeId))
        .toList();
  }

  /**
   * A trade as OKX lists or pushes it. OKX writes a fee as money taken, below zero; a rebate is
   * above it.
   *
   * @param name the caller's name of the order where the trade does not carry it, or null
   */
  static Fill fill(Instrument instrument, JsonNode trade, String name) {
    String timeField = optional(trade, "fillTime").isEmpty() ? "ts" : "fillTime";
    return new Fill(
        instrument,
        text(trade, "tradeId"),
        name != null ? new ClientOrderId(name) : OkxOrderMapper.clientId(trade),
        text(trade, "ordId"),
        OkxOrderMapper.side(text(trade, "side")),
        number(trade, "fillPx"),
        number(trade, "fillSz"),
        number(trade, "fee").negate(),
        text(trade, "feeCcy"),
        JsonFields.time(trade, timeField));
  }
}
