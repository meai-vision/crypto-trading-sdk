package com.meaivision.trading.kucoin.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through KuCoin's protocol. */
class KucoinSpotContractTest extends SpotExchangeContract {

  private FakeKucoin kucoin;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    kucoin = new FakeKucoin(price);
    return kucoin.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeKucoin.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    kucoin.move(price);
  }

  @AfterEach
  void stopServer() {
    kucoin.close();
  }
}
