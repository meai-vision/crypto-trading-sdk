package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.contract.SpotExchangeContract;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;

/** The same contract as the simulator's, through Binance's protocol. */
class BinanceSpotContractTest extends SpotExchangeContract {

  private FakeBinance binance;

  @Override
  protected SpotExchange exchangeAt(BigDecimal price) {
    binance = new FakeBinance(price);
    return binance.open();
  }

  @Override
  protected Instrument instrument() {
    return FakeBinance.BTC;
  }

  @Override
  protected void move(BigDecimal price) {
    binance.market.trade(FakeBinance.BTC, price, new BigDecimal("1000"));
  }

  @AfterEach
  void stopServer() {
    binance.close();
  }
}
