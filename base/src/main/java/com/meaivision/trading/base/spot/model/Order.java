package com.meaivision.trading.base.spot.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An order as the exchange holds it.
 *
 * @param price the limit; null for a market order
 * @param trigger null for an order that is not conditional
 */
public record Order(
    Instrument instrument,
    ClientOrderId clientOrderId,
    String exchangeOrderId,
    Side side,
    SpotOrderType type,
    BigDecimal quantity,
    BigDecimal price,
    Trigger trigger,
    BigDecimal filledQuantity,
    SpotOrderStatus status,
    Instant updatedAt) {

  public BigDecimal remainingQuantity() {
    return quantity.subtract(filledQuantity);
  }
}
