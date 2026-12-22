package com.meaivision.trading.okx.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through OKX's protocol. */
class OkxSpotContractTest extends SpotExchangeContract {

  private FakeOkx okx;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    okx = new FakeOkx(price);
    return okx.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeOkx.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    okx.move(price);
  }

  @AfterEach
  void stopServer() {
    okx.close();
  }
}
