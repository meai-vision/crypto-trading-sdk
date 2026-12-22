package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.transport.http.ServerClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class GateAccount implements SpotAccount {

  /** The longest span Gate lists in one request. */
  private static final Duration SPAN = Duration.ofDays(30);

  /** Trades older than this are not asked for. */
  private static final Duration KEPT = Duration.ofDays(180);

  private static final int PAGE = 1000;

  private final GateApi api;
  private final ServerClock clock;

  GateAccount(GateApi api, ServerClock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public List<Balance> balances() {
    return api.get(
        "/spot/accounts",
        Map.of(),
        answer -> {
          List<Balance> held = new ArrayList<>();
          for (JsonNode asset : answer) {
            held.add(
                new Balance(
                    text(asset, "currency"), number(asset, "available"), number(asset, "locked")));
          }
          return held.stream().filter(balance -> !balance.isEmpty()).toList();
        });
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
    Map<String, String> query = new LinkedHashMap<>();
    query.put("currency_pair", GateOrderMapper.pair(instrument));
    // Gate counts seconds here; a trade on the edge is read twice and kept once
    query.put("from", Long.toString(from.getEpochSecond()));
    query.put("to", Long.toString(to.getEpochSecond() + 1));
    query.put("limit", Integer.toString(PAGE));
    for (int page = 1; ; page++) {
      query.put("page", Integer.toString(page));
      JsonNode listed = api.get("/spot/my_trades", query, answer -> answer);
      for (JsonNode trade : listed) {
        Fill fill = fill(instrument, trade);
        fills.put(fill.tradeId(), fill);
      }
      if (listed.size() < PAGE) {
        return;
      }
    }
  }

  /** A trade as Gate lists or pushes it. */
  static Fill fill(Instrument instrument, JsonNode trade) {
    return new Fill(
        instrument,
        text(trade, "id"),
        GateOrderMapper.clientId(trade, "order_id"),
        text(trade, "order_id"),
        GateOrderMapper.side(text(trade, "side")),
        number(trade, "price"),
        number(trade, "amount"),
        number(trade, "fee"),
        text(trade, "fee_currency"),
        GateOrderMapper.time(trade, "create_time_ms"));
  }
}
