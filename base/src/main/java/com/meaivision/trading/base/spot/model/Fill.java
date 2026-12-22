package com.meaivision.trading.base.spot.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One execution of an order.
 *
 * @param tradeId unique for the instrument: a fill seen twice has the same one
 * @param fee what the exchange kept, in {@code feeAsset}
 */
public record Fill(
    Instrument instrument,
    String tradeId,
    ClientOrderId clientOrderId,
    String exchangeOrderId,
    Side side,
    BigDecimal price,
    BigDecimal quantity,
    BigDecimal fee,
    String feeAsset,
    Instant time) {

  /**
   * The base quantity that changed hands for the account. A buy whose fee was taken in the bought
   * coin brings less than was bought, and selling the bought quantity would be refused.
   */
  public BigDecimal netQuantity() {
    boolean feeFromPurchase = side == Side.BUY && instrument.base().equals(feeAsset);
    return feeFromPurchase ? quantity.subtract(fee) : quantity;
  }
}
