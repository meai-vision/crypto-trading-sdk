package com.meaivision.trading.bitget.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through Bitget's protocol. */
class BitgetSpotContractTest extends SpotExchangeContract {

  private FakeBitget bitget;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    bitget = new FakeBitget(price);
    return bitget.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeBitget.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    bitget.move(price);
  }

  @AfterEach
  void stopServer() {
    bitget.close();
  }
}
