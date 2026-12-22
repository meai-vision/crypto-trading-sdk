package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;

/**
 * What the market trades at now. The spot contract has no such call: market data is separate in
 * this SDK, so a program that sizes an order or sets a trigger has to bring its own source.
 */
public interface PriceSource {

  BigDecimal lastPrice(Instrument instrument);
}
