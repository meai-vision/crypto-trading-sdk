package com.meaivision.trading.base.spot.model;

public enum SpotOrderStatus {
  /** Accepted and waiting, also a conditional order that has not triggered. */
  NEW,
  PARTIALLY_FILLED,
  FILLED,
  CANCELED,
  REJECTED,
  EXPIRED;

  public boolean isOpen() {
    return this == NEW || this == PARTIALLY_FILLED;
  }
}
