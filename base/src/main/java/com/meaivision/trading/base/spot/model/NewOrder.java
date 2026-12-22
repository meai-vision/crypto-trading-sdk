package com.meaivision.trading.base.spot.model;

import com.meaivision.trading.base.model.enums.TimeInForce;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * An order to be placed. Invalid combinations cannot be built, so an adapter never has to guess
 * what was meant.
 *
 * @param price the limit; null for a market order
 * @param trigger null for an order that is active at once
 * @param timeInForce of a limit order; null means good till cancelled
 */
public record NewOrder(
    Instrument instrument,
    Side side,
    SpotOrderType type,
    BigDecimal quantity,
    BigDecimal price,
    Trigger trigger,
    TimeInForce timeInForce,
    ClientOrderId clientOrderId) {

  public NewOrder {
    Objects.requireNonNull(instrument, "instrument");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(clientOrderId, "clientOrderId");
    requirePositive(quantity, "quantity");
    if (!clientOrderId.isPortable()) {
      throw new IllegalArgumentException("Not every exchange accepts the id " + clientOrderId);
    }
    if (type == SpotOrderType.MARKET) {
      if (price != null || timeInForce != null) {
        throw new IllegalArgumentException("A market order has no price or time in force");
      }
    } else {
      requirePositive(price, "price");
      timeInForce = timeInForce == null ? TimeInForce.GTC : timeInForce;
    }
  }

  public static NewOrder limit(
      Instrument instrument,
      Side side,
      BigDecimal quantity,
      BigDecimal price,
      ClientOrderId clientOrderId) {
    return new NewOrder(
        instrument, side, SpotOrderType.LIMIT, quantity, price, null, null, clientOrderId);
  }

  public static NewOrder market(
      Instrument instrument, Side side, BigDecimal quantity, ClientOrderId clientOrderId) {
    return new NewOrder(
        instrument, side, SpotOrderType.MARKET, quantity, null, null, null, clientOrderId);
  }

  /** The same order, waiting for the price to reach the trigger. */
  public NewOrder when(Trigger condition) {
    return new NewOrder(
        instrument, side, type, quantity, price, condition, timeInForce, clientOrderId);
  }

  public boolean isConditional() {
    return trigger != null;
  }

  private static void requirePositive(BigDecimal number, String name) {
    if (number == null || number.signum() <= 0) {
      throw new IllegalArgumentException(name + " must be positive: " + number);
    }
  }
}
