package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.bybit.spot.BybitJson.number;
import static com.meaivision.trading.bybit.spot.BybitJson.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class BybitInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Cached(InstrumentRules rules, Instant until) {}

  private final BybitApi api;
  private final Clock clock;
  private final Map<String, Cached> bySymbol = new ConcurrentHashMap<>();

  BybitInstruments(BybitApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOfSymbol(BybitOrderMapper.symbol(instrument));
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

  BigDecimal lastPrice(Instrument instrument) {
    return api.publicGet(
        "/v5/market/tickers",
        spotSymbol(BybitOrderMapper.symbol(instrument)),
        result -> number(result.path("list").path(0), "lastPrice"));
  }

  @Override
  public Instant serverTime() {
    return api.publicGet(
        "/v5/market/time",
        Map.of(),
        result -> {
          long nanos = Long.parseLong(text(result, "timeNano"));
          return Instant.ofEpochSecond(0, nanos);
        });
  }

  private static Map<String, String> spotSymbol(String symbol) {
    return Map.of("category", BybitOrderMapper.CATEGORY, "symbol", symbol);
  }

  private InstrumentRules rulesOfSymbol(String symbol) {
    Cached cached = bySymbol.get(symbol);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    JsonNode listed =
        api.publicGet(
            "/v5/market/instruments-info",
            spotSymbol(symbol),
            result -> result.path("list").path(0));
    if (listed.isMissingNode()) {
      throw new OrderRejectedException(symbol + " is not listed");
    }
    InstrumentRules rules = parse(listed);
    bySymbol.put(symbol, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  private static InstrumentRules parse(JsonNode symbol) {
    JsonNode lot = symbol.path("lotSizeFilter");
    BigDecimal step = number(lot, "basePrecision").stripTrailingZeros();
    // Bybit is giving up the smallest quantity in favour of the smallest value
    BigDecimal smallest = lot.has("minOrderQty") ? number(lot, "minOrderQty") : step;
    return new InstrumentRules(
        new Instrument(text(symbol, "baseCoin"), text(symbol, "quoteCoin")),
        number(symbol.path("priceFilter"), "tickSize").stripTrailingZeros(),
        step,
        smallest.stripTrailingZeros(),
        number(lot, "minOrderAmt").stripTrailingZeros(),
        "Trading".equals(text(symbol, "status")) ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }
}
