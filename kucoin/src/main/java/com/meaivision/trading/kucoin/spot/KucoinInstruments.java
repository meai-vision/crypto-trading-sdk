package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class KucoinInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Cached(InstrumentRules rules, Instant until) {}

  private final KucoinApi api;
  private final Clock clock;
  private final Map<String, Cached> bySymbol = new ConcurrentHashMap<>();

  KucoinInstruments(KucoinApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOf(KucoinOrderMapper.symbol(instrument));
    if (!rules.instrument().equals(instrument)) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  /** Which assets a symbol of an event or an answer stands for. */
  Instrument instrument(String symbol) {
    Cached cached = bySymbol.get(symbol);
    return cached != null ? cached.rules().instrument() : rulesOf(symbol).instrument();
  }

  @Override
  public Instant serverTime() {
    return api.publicGet(
        "/api/v1/timestamp", Map.of(), data -> Instant.ofEpochMilli(Long.parseLong(data.asText())));
  }

  private InstrumentRules rulesOf(String symbol) {
    Cached cached = bySymbol.get(symbol);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    JsonNode listed = api.publicGet("/api/v2/symbols/" + symbol, Map.of(), data -> data);
    // an unknown pair can also be answered with no data at all
    if (!listed.hasNonNull("baseCurrency")) {
      throw new OrderRejectedException(symbol + " is not listed");
    }
    InstrumentRules rules = parse(listed);
    bySymbol.put(symbol, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  private static InstrumentRules parse(JsonNode listed) {
    return new InstrumentRules(
        new Instrument(text(listed, "baseCurrency"), text(listed, "quoteCurrency")),
        number(listed, "priceIncrement").stripTrailingZeros(),
        number(listed, "baseIncrement").stripTrailingZeros(),
        number(listed, "baseMinSize").stripTrailingZeros(),
        number(listed, "minFunds").stripTrailingZeros(),
        listed.path("enableTrading").asBoolean() ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }
}
