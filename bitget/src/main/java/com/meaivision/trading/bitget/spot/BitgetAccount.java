package com.meaivision.trading.bitget.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.util.JsonFields;
import com.meaivision.trading.base.util.JsonUtils;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class BitgetAccount implements SpotAccount {

  private static final int PAGE = 100;

  private final BitgetApi api;
  private final BitgetOrders orders;

  BitgetAccount(BitgetApi api, BitgetOrders orders) {
    this.api = api;
    this.orders = orders;
  }

  @Override
  public List<Balance> balances() {
    return api.get(
        "/api/v2/spot/account/assets",
        Map.of(),
        data -> {
          List<Balance> held = new ArrayList<>();
          for (JsonNode asset : data) {
            BigDecimal locked = number(asset, "frozen").add(zeroIfAbsent(asset, "locked"));
            held.add(
                new Balance(
                    text(asset, "coin").toUpperCase(Locale.ROOT),
                    number(asset, "available"),
                    locked));
          }
          return held.stream().filter(balance -> !balance.isEmpty()).toList();
        });
  }

  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", BitgetOrderMapper.symbol(instrument));
    query.put("startTime", Long.toString(Math.max(0, since.toEpochMilli())));
    query.put("limit", Integer.toString(PAGE));
    Map<String, Fill> fills = new LinkedHashMap<>();
    JsonNode page;
    do {
      page = api.get("/api/v2/spot/trade/fills", query, data -> data);
      for (JsonNode trade : page) {
        Fill fill = fill(instrument, trade);
        fills.put(fill.tradeId(), fill);
      }
      if (!page.isEmpty()) {
        query.put("idLessThan", page.get(page.size() - 1).path("tradeId").asText());
      }
    } while (page.size() == PAGE);
    return fills.values().stream()
        .filter(fill -> !fill.time().isBefore(since))
        .sorted(Comparator.comparing(Fill::time).thenComparing(Fill::tradeId))
        .toList();
  }

  /** A trade as Bitget lists or pushes it. Bitget writes a fee as money taken, below zero. */
  Fill fill(Instrument instrument, JsonNode trade) {
    String orderId = text(trade, "orderId");
    JsonNode fee = fee(trade);
    return new Fill(
        instrument,
        text(trade, "tradeId"),
        orders.nameOf(orderId, instrument),
        orderId,
        BitgetOrderMapper.side(text(trade, "side")),
        number(trade, "priceAvg"),
        number(trade, "size"),
        number(fee, "totalFee").negate(),
        text(fee, "feeCoin"),
        JsonFields.time(trade, "cTime"));
  }

  /** The fee details come as an object, a list of them, or either written as a text. */
  private static JsonNode fee(JsonNode trade) {
    JsonNode detail = trade.path("feeDetail");
    if (detail.isTextual()) {
      detail = JsonUtils.convertToJsonTree(detail.asText());
    }
    return detail.isArray() ? detail.path(0) : detail;
  }

  private static BigDecimal zeroIfAbsent(JsonNode node, String field) {
    String value = optional(node, field);
    return value.isEmpty() ? BigDecimal.ZERO : new BigDecimal(value);
  }
}
