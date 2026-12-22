package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** What the simulated exchange lists and what it last traded at. */
final class Market implements Instruments {

  private final Clock clock;
  private final Map<Instrument, InstrumentRules> listed = new ConcurrentHashMap<>();
  private final Map<Instrument, BigDecimal> prices = new ConcurrentHashMap<>();

  Market(Clock clock) {
    this.clock = clock;
  }

  void list(InstrumentRules rules) {
    listed.put(rules.instrument(), rules);
  }

  void traded(Instrument instrument, BigDecimal price) {
    rules(instrument);
    prices.put(instrument, price);
  }

  Optional<BigDecimal> lastPrice(Instrument instrument) {
    return Optional.ofNullable(prices.get(instrument));
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = listed.get(instrument);
    if (rules == null) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  @Override
  public Instant serverTime() {
    return clock.instant();
  }
}
