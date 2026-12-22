package com.meaivision.trading.base.spot.model;

import java.math.BigDecimal;

/**
 * What an account holds of one asset.
 *
 * @param locked held by waiting orders, not available for new ones
 */
public record Balance(String asset, BigDecimal free, BigDecimal locked) {

  public static Balance none(String asset) {
    return new Balance(asset, BigDecimal.ZERO, BigDecimal.ZERO);
  }

  public BigDecimal total() {
    return free.add(locked);
  }

  public boolean isEmpty() {
    return total().signum() == 0;
  }
}
