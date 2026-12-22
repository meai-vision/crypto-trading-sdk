package com.meaivision.trading.bitget.spot;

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

final class BitgetInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Cached(InstrumentRules rules, Instant until) {}

  private final BitgetApi api;
  private final Clock clock;
  private final Map<String, Cached> bySymbol = new ConcurrentHashMap<>();

  BitgetInstruments(BitgetApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOf(BitgetOrderMapper.symbol(instrument));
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
        "/api/v2/public/time", Map.of(), data -> JsonFields.time(data, "serverTime"));
  }

  private InstrumentRules rulesOf(String symbol) {
    Cached cached = bySymbol.get(symbol);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    JsonNode listed =
        api.publicGet(
            "/api/v2/spot/public/symbols", Map.of("symbol", symbol), data -> data.path(0));
    if (listed.isMissingNode()) {
      throw new OrderRejectedException(symbol + " is not listed");
    }
    InstrumentRules rules = parse(listed);
    bySymbol.put(symbol, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  /** Bitget gives numbers of decimals and a smallest value counted in USDT. */
  private static InstrumentRules parse(JsonNode listed) {
    BigDecimal quantityStep = step(number(listed, "quantityPrecision"));
    BigDecimal smallest = number(listed, "minTradeAmount").stripTrailingZeros();
    return new InstrumentRules(
        new Instrument(text(listed, "baseCoin"), text(listed, "quoteCoin")),
        step(number(listed, "pricePrecision")),
        quantityStep,
        smallest.signum() == 0 ? quantityStep : smallest,
        number(listed, "minTradeUSDT").stripTrailingZeros(),
        "online".equals(text(listed, "status")) ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }

  private static BigDecimal step(BigDecimal decimals) {
    return BigDecimal.ONE.movePointLeft(decimals.intValueExact());
  }
}
