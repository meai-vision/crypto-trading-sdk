package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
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

/** Binance's trading rules, read per symbol and kept for a while. */
final class BinanceInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  /** Stands for "no step" where a filter is switched off. */
  private static final BigDecimal FINEST = new BigDecimal("0.00000001");

  private record Cached(InstrumentRules rules, Instant until) {}

  private final BinanceApi api;
  private final Clock clock;
  private final Map<String, Cached> bySymbol = new ConcurrentHashMap<>();

  BinanceInstruments(BinanceApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOfSymbol(BinanceOrderMapper.symbol(instrument));
    if (!rules.instrument().equals(instrument)) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  /** Which assets a symbol of an event or an answer stands for. */
  Instrument instrument(String symbol) {
    Cached cached = bySymbol.get(symbol);
    return cached != null ? cached.rules().instrument() : rulesOfSymbol(symbol).instrument();
  }

  @Override
  public Instant serverTime() {
    return api.publicGet(
        "/api/v3/time", Map.of(), 1, answer -> JsonFields.time(answer, "serverTime"));
  }

  private InstrumentRules rulesOfSymbol(String symbol) {
    Cached cached = bySymbol.get(symbol);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    InstrumentRules rules =
        api.publicGet(
            "/api/v3/exchangeInfo",
            Map.of("symbol", symbol),
            20,
            answer -> parse(answer.path("symbols").path(0)));
    bySymbol.put(symbol, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  private static InstrumentRules parse(JsonNode symbol) {
    JsonNode lot = filter(symbol, "LOT_SIZE");
    return new InstrumentRules(
        new Instrument(text(symbol, "baseAsset"), text(symbol, "quoteAsset")),
        step(filter(symbol, "PRICE_FILTER"), "tickSize"),
        step(lot, "stepSize"),
        number(lot, "minQty").stripTrailingZeros(),
        smallestValue(symbol),
        "TRADING".equals(text(symbol, "status")) ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }

  private static BigDecimal step(JsonNode filter, String field) {
    BigDecimal step = number(filter, field).stripTrailingZeros();
    return step.signum() == 0 ? FINEST : step;
  }

  /** Binance has two filters for the smallest order value; a symbol carries one of them. */
  private static BigDecimal smallestValue(JsonNode symbol) {
    JsonNode notional = filter(symbol, "NOTIONAL");
    JsonNode either = notional.isMissingNode() ? filter(symbol, "MIN_NOTIONAL") : notional;
    return either.isMissingNode()
        ? BigDecimal.ZERO
        : number(either, "minNotional").stripTrailingZeros();
  }

  private static JsonNode filter(JsonNode symbol, String type) {
    for (JsonNode filter : symbol.path("filters")) {
      if (type.equals(filter.path("filterType").asText())) {
        return filter;
      }
    }
    return symbol.path("no such filter");
  }
}
