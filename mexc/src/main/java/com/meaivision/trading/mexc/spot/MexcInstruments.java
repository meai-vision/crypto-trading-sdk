package com.meaivision.trading.mexc.spot;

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

final class MexcInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private static final String ONLINE = "1";

  private record Cached(InstrumentRules rules, Instant until) {}

  private final MexcApi api;
  private final Clock clock;
  private final Map<String, Cached> bySymbol = new ConcurrentHashMap<>();

  MexcInstruments(MexcApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOf(MexcOrderMapper.symbol(instrument));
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
        "/api/v3/time", Map.of(), 1, answer -> JsonFields.time(answer, "serverTime"));
  }

  private InstrumentRules rulesOf(String symbol) {
    Cached cached = bySymbol.get(symbol);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    JsonNode listed =
        api.publicGet(
            "/api/v3/exchangeInfo",
            Map.of("symbol", symbol),
            25,
            answer -> answer.path("symbols").path(0));
    if (listed.isMissingNode()) {
      throw new OrderRejectedException(symbol + " is not listed");
    }
    InstrumentRules rules = parse(listed);
    bySymbol.put(symbol, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  /**
   * MEXC gives numbers of decimals and, for the quantity, a smallest size. The coarser of the two
   * is taken as the step: rounding down to it is accepted either way.
   */
  private static InstrumentRules parse(JsonNode listed) {
    BigDecimal finest = step(number(listed, "baseAssetPrecision"));
    String size = optional(listed, "baseSizePrecision");
    BigDecimal smallest = size.isEmpty() ? BigDecimal.ZERO : new BigDecimal(size);
    BigDecimal quantityStep =
        smallest.compareTo(finest) > 0 ? smallest.stripTrailingZeros() : finest;
    boolean open =
        ONLINE.equals(text(listed, "status"))
            && listed.path("isSpotTradingAllowed").asBoolean(true);
    return new InstrumentRules(
        new Instrument(text(listed, "baseAsset"), text(listed, "quoteAsset")),
        step(number(listed, "quotePrecision")),
        quantityStep,
        quantityStep,
        number(listed, "quoteAmountPrecision").stripTrailingZeros(),
        open ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }

  private static BigDecimal step(BigDecimal decimals) {
    return BigDecimal.ONE.movePointLeft(decimals.intValueExact());
  }
}
