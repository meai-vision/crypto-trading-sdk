package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import java.math.BigDecimal;
import java.time.Clock;

/** The one market the tests of the simulator use. */
final class SimulatedMarkets {

  static final Instrument BTC = new Instrument("BTC", "USDT");

  private SimulatedMarkets() {}

  static SimulatedExchange funded(Capabilities capabilities, BigDecimal price) {
    SimulatedExchange exchange =
        new SimulatedExchange(capabilities, Fees.STANDARD, Clock.systemUTC());
    exchange.list(
        new InstrumentRules(
            BTC,
            new BigDecimal("0.01"),
            new BigDecimal("0.001"),
            new BigDecimal("0.001"),
            new BigDecimal("5"),
            TradingStatus.TRADING));
    exchange.deposit("USDT", new BigDecimal("1000"));
    exchange.trade(BTC, price, BigDecimal.ONE);
    return exchange;
  }
}
