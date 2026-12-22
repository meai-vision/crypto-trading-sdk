package com.meaivision.trading.mexc.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.util.JsonFields;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class MexcAccount implements SpotAccount {

  /** MEXC lists a month of trades. */
  private static final Duration KEPT = Duration.ofDays(30);

  private static final Duration SPAN = Duration.ofDays(7);
  private static final int PAGE = 1000;

  private final MexcApi api;
  private final MexcOrders orders;
  private final ServerClock clock;

  MexcAccount(MexcApi api, MexcOrders orders, ServerClock clock) {
    this.api = api;
    this.orders = orders;
    this.clock = clock;
  }

  @Override
  public List<Balance> balances() {
    return api.signed(
        Method.GET,
        "/api/v3/account",
        Map.of(),
        10,
        answer -> {
          List<Balance> held = new ArrayList<>();
          for (JsonNode asset : answer.path("balances")) {
            held.add(
                new Balance(text(asset, "asset"), number(asset, "free"), number(asset, "locked")));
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

  /** MEXC pages by time only, so a span that fills a whole answer is read again in halves. */
  private void addSpan(Instrument instrument, Instant from, Instant to, Map<String, Fill> fills) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", MexcOrderMapper.symbol(instrument));
    query.put("startTime", Long.toString(from.toEpochMilli()));
    query.put("endTime", Long.toString(to.toEpochMilli()));
    query.put("limit", Integer.toString(PAGE));
    JsonNode page = api.signed(Method.GET, "/api/v3/myTrades", query, 10, answer -> answer);
    if (page.size() >= PAGE && Duration.between(from, to).toMillis() > 1) {
      Instant middle = from.plus(Duration.between(from, to).dividedBy(2));
      addSpan(instrument, from, middle, fills);
      addSpan(instrument, middle, to, fills);
      return;
    }
    for (JsonNode trade : page) {
      Fill fill = fill(instrument, trade);
      fills.put(fill.tradeId(), fill);
    }
  }

  private Fill fill(Instrument instrument, JsonNode trade) {
    String orderId = text(trade, "orderId");
    String own = optional(trade, "clientOrderId");
    return new Fill(
        instrument,
        text(trade, "id"),
        own.isEmpty() ? orders.nameOf(orderId, instrument) : new ClientOrderId(own),
        orderId,
        trade.path("isBuyer").asBoolean() ? Side.BUY : Side.SELL,
        number(trade, "price"),
        number(trade, "qty"),
        number(trade, "commission"),
        text(trade, "commissionAsset"),
        JsonFields.time(trade, "time"));
  }
}
