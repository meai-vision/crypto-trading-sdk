package com.meaivision.trading.mexc.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through MEXC's protocol. */
class MexcSpotContractTest extends SpotExchangeContract {

  private FakeMexc mexc;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    mexc = new FakeMexc(price);
    return mexc.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeMexc.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    mexc.move(price);
  }

  @AfterEach
  void stopServer() {
    mexc.close();
  }
}
