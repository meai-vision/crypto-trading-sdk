package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class GateInstruments implements Instruments {

  /** Rules change rarely, but a halted pair should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Cached(InstrumentRules rules, Instant until) {}

  private final GateApi api;
  private final Clock clock;
  private final Map<String, Cached> byPair = new ConcurrentHashMap<>();

  GateInstruments(GateApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOf(GateOrderMapper.pair(instrument));
    if (!rules.instrument().equals(instrument)) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  /** Which assets a pair of an event or an answer stands for. */
  Instrument instrument(String pair) {
    Cached cached = byPair.get(pair);
    return cached != null ? cached.rules().instrument() : rulesOf(pair).instrument();
  }

  @Override
  public Instant serverTime() {
    return api.publicGet("/spot/time", Map.of(), answer -> JsonFields.time(answer, "server_time"));
  }

  private InstrumentRules rulesOf(String pair) {
    Cached cached = byPair.get(pair);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    InstrumentRules rules =
        api.publicGet("/spot/currency_pairs/" + pair, Map.of(), GateInstruments::parse);
    byPair.put(pair, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  private static InstrumentRules parse(JsonNode pair) {
    BigDecimal quantityStep = step(number(pair, "amount_precision"));
    return new InstrumentRules(
        new Instrument(text(pair, "base"), text(pair, "quote")),
        step(number(pair, "precision")),
        quantityStep,
        orElse(pair, "min_base_amount", quantityStep),
        orElse(pair, "min_quote_amount", BigDecimal.ZERO),
        "tradable".equals(text(pair, "trade_status"))
            ? TradingStatus.TRADING
            : TradingStatus.SUSPENDED);
  }

  private static BigDecimal step(BigDecimal decimals) {
    return BigDecimal.ONE.movePointLeft(decimals.intValueExact());
  }

  private static BigDecimal orElse(JsonNode pair, String field, BigDecimal absent) {
    String value = optional(pair, field);
    return value.isEmpty() ? absent : new BigDecimal(value).stripTrailingZeros();
  }
}
