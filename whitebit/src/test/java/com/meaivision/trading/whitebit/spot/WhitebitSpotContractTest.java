package com.meaivision.trading.whitebit.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through WhiteBIT's protocol. */
class WhitebitSpotContractTest extends SpotExchangeContract {

  private FakeWhitebit whitebit;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    whitebit = new FakeWhitebit(price);
    return whitebit.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeWhitebit.BTC;
  }

  @Override
  protected boolean triggersAgainstTheSide() {
    return false;
  }

  @Override
  protected void move(BigDecimal price) {
    whitebit.move(price);
  }

  @AfterEach
  void stopServer() {
    whitebit.close();
  }
}
