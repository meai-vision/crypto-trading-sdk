package com.meaivision.trading.base.spot.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Keeps an order inactive until the price reaches a level. Exchanges name the four combinations of
 * side and direction differently (stop loss, take profit, trigger order); the direction says what
 * is meant, and each adapter picks the name.
 */
public record Trigger(BigDecimal price, Direction direction) {

  public enum Direction {
    FALLS_TO,
    RISES_TO
  }

  public Trigger {
    Objects.requireNonNull(direction, "direction");
    if (price == null || price.signum() <= 0) {
      throw new IllegalArgumentException("A trigger price must be positive: " + price);
    }
  }

  public boolean isReachedBy(BigDecimal tradePrice) {
    int compared = tradePrice.compareTo(price);
    return direction == Direction.FALLS_TO ? compared <= 0 : compared >= 0;
  }
}
