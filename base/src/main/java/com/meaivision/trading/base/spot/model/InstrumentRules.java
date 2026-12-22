package com.meaivision.trading.base.spot.model;

import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** What an exchange accepts for one instrument. */
public record InstrumentRules(
    Instrument instrument,
    BigDecimal priceTick,
    BigDecimal quantityStep,
    BigDecimal minQuantity,
    BigDecimal minNotional,
    TradingStatus status) {

  public BigDecimal roundPrice(BigDecimal price, RoundingMode mode) {
    return price.divide(priceTick, 0, mode).multiply(priceTick);
  }

  /** Always down: rounding a sale up would ask for more than the account holds. */
  public BigDecimal roundQuantityDown(BigDecimal quantity) {
    return quantity.divide(quantityStep, 0, RoundingMode.DOWN).multiply(quantityStep);
  }

  /**
   * The least quantity that can be sold at {@code price}. A buy smaller than this, taken at the
   * price a position would be given up at, becomes a position that cannot be sold.
   */
  public BigDecimal minSellableQuantity(BigDecimal price) {
    BigDecimal byValue = minNotional.divide(price, quantityStep.scale() + 8, RoundingMode.UP);
    BigDecimal needed = byValue.max(minQuantity);
    return needed.divide(quantityStep, 0, RoundingMode.UP).multiply(quantityStep);
  }

  /**
   * Refuses what the exchange would refuse. A conditional market order is valued at its trigger
   * price. The value of a market order that is active at once cannot be checked here, as its price
   * is not known.
   */
  public void check(NewOrder order) {
    require(status == TradingStatus.TRADING, "is not traded now");
    require(isMultiple(order.quantity(), quantityStep), "quantity is off the step " + quantityStep);
    require(order.quantity().compareTo(minQuantity) >= 0, "quantity is under " + minQuantity);
    if (order.isConditional()) {
      require(isMultiple(order.trigger().price(), priceTick), "trigger is off the tick");
    }
    BigDecimal valuedAt = order.isConditional() ? order.trigger().price() : null;
    if (order.price() != null) {
      require(isMultiple(order.price(), priceTick), "price is off the tick " + priceTick);
      valuedAt = order.price();
    }
    if (valuedAt != null) {
      BigDecimal value = valuedAt.multiply(order.quantity());
      require(value.compareTo(minNotional) >= 0, "order value is under " + minNotional);
    }
  }

  private void require(boolean accepted, String reason) {
    if (!accepted) {
      throw new OrderRejectedException(instrument + ": " + reason);
    }
  }

  private static boolean isMultiple(BigDecimal number, BigDecimal unit) {
    return number.remainder(unit).signum() == 0;
  }
}
