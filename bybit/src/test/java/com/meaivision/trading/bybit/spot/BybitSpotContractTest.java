package com.meaivision.trading.bybit.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through Bybit's protocol. */
class BybitSpotContractTest extends SpotExchangeContract {

  private FakeBybit bybit;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    bybit = new FakeBybit(price);
    return bybit.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeBybit.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    bybit.move(price);
  }

  @AfterEach
  void stopServer() {
    bybit.close();
  }
}
