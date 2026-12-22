package com.meaivision.trading.gate.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through Gate's protocol. */
class GateSpotContractTest extends SpotExchangeContract {

  private FakeGate gate;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    gate = new FakeGate(price);
    return gate.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeGate.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    gate.move(price);
  }

  @AfterEach
  void stopServer() {
    gate.close();
  }
}
