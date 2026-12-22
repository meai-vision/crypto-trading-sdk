package com.meaivision.trading.whitebit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.transport.http.ServerClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class WhitebitAccount implements SpotAccount {

  /** A day less than the longest span WhiteBIT lists in one request. */
  private static final Duration SPAN = Duration.ofDays(30);

  /** A day less than the oldest trade WhiteBIT lists. */
  private static final Duration KEPT = Duration.ofDays(179);

  private static final int PAGE = 500;

  private final WhitebitApi api;
  private final ServerClock clock;

  WhitebitAccount(WhitebitApi api, ServerClock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public List<Balance> balances() {
    return api.query(
        "/api/v4/trade-account/balance",
        Map.of(),
        answer ->
            answer.properties().stream()
                .map(
                    held ->
                        new Balance(
                            held.getKey(),
                            number(held.getValue(), "available"),
                            number(held.getValue(), "freeze")))
                .filter(balance -> !balance.isEmpty())
                .toList());
  }

  @Override
  public List<Fill> fills(Instrument instrument, Instant since) {
    Instant now = clock.now();
    Instant oldest = now.minus(KEPT);
    Instant from = since.isBefore(oldest) ? oldest : since;
    Instant end = now.plus(Duration.ofMinutes(1));
    // by trade id: neighbouring spans share their ends
    Map<String, Fill> fills = new LinkedHashMap<>();
    while (from.isBefore(end)) {
      Instant to = from.plus(SPAN);
      addSpan(instrument, from, to, fills);
      from = to;
    }
    return fills.values().stream()
        .filter(fill -> !fill.time().isBefore(since))
        .sorted(Comparator.comparing(Fill::time).thenComparing(Fill::tradeId))
        .toList();
  }

  private void addSpan(Instrument instrument, Instant from, Instant to, Map<String, Fill> fills) {
    for (int offset = 0; ; offset += PAGE) {
      Map<String, Object> query = new LinkedHashMap<>();
      query.put("market", WhitebitOrderMapper.market(instrument));
      query.put("startDate", from.getEpochSecond());
      query.put("endDate", to.getEpochSecond() + 1);
      query.put("limit", PAGE);
      query.put("offset", offset);
      JsonNode page = api.query("/api/v4/trade-account/executed-history", query, answer -> answer);
      for (JsonNode trade : page) {
        Fill fill = fill(instrument, trade);
        fills.put(fill.tradeId(), fill);
      }
      if (page.size() < PAGE) {
        return;
      }
    }
  }

  private static Fill fill(Instrument instrument, JsonNode trade) {
    String orderId = text(trade, "orderId");
    return new Fill(
        instrument,
        text(trade, "id"),
        WhitebitOrderMapper.clientId(optional(trade, "clientOrderId"), orderId),
        orderId,
        "buy".equals(text(trade, "side")) ? Side.BUY : Side.SELL,
        number(trade, "price"),
        number(trade, "amount"),
        number(trade, "fee"),
        text(trade, "feeAsset"),
        WhitebitOrderMapper.seconds(text(trade, "time")));
  }
}
