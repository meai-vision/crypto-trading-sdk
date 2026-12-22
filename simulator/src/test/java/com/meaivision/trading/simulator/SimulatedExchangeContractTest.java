package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.Nested;

/** The contract, against an exchange that can do everything and one that can do the least. */
class SimulatedExchangeContractTest {

  abstract static class Simulated extends SpotExchangeContract {

    private SimulatedExchange exchange;

    abstract Capabilities capabilities();

    @Override
    protected SpotExchange exchangeAt(BigDecimal price) {
      exchange = SimulatedMarkets.funded(capabilities(), price);
      return exchange;
    }

    @Override
    protected Instrument instrument() {
      return SimulatedMarkets.BTC;
    }

    @Override
    protected void move(BigDecimal price) {
      exchange.trade(SimulatedMarkets.BTC, price, new BigDecimal("1000"));
    }
  }

  @Nested
  class WithEverything extends Simulated {
    @Override
    Capabilities capabilities() {
      return Capabilities.ALL;
    }
  }

  @Nested
  class WithoutConditionalOrders extends Simulated {
    @Override
    Capabilities capabilities() {
      return new Capabilities(false, false, false, true);
    }
  }
}
