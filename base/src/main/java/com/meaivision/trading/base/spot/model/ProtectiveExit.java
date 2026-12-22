package com.meaivision.trading.base.spot.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * The two ways out of a held position: a limit sale at a profit and a market sale if the price
 * falls. When one of them fills, the exchange withdraws the other.
 */
public record ProtectiveExit(
    Instrument instrument,
    BigDecimal quantity,
    BigDecimal takePrice,
    BigDecimal stopPrice,
    ClientOrderId takeId,
    ClientOrderId stopId) {

  public ProtectiveExit {
    Objects.requireNonNull(instrument, "instrument");
    Objects.requireNonNull(takeId, "takeId");
    Objects.requireNonNull(stopId, "stopId");
    if (takeId.equals(stopId)) {
      throw new IllegalArgumentException("The take and the stop need ids of their own: " + takeId);
    }
    if (takePrice.compareTo(stopPrice) <= 0) {
      throw new IllegalArgumentException("The take " + takePrice + " is not above " + stopPrice);
    }
  }

  public NewOrder take() {
    return NewOrder.limit(instrument, Side.SELL, quantity, takePrice, takeId);
  }

  public NewOrder stop() {
    return NewOrder.market(instrument, Side.SELL, quantity, stopId)
        .when(new Trigger(stopPrice, Trigger.Direction.FALLS_TO));
  }
}
