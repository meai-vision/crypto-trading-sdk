package com.meaivision.trading.base.spot.exception;

/** The exchange's rules refuse the order. */
public class OrderRejectedException extends SpotException {
  public OrderRejectedException(String message) {
    super(message);
  }

  public OrderRejectedException(String message, Throwable cause) {
    super(message, cause);
  }
}
