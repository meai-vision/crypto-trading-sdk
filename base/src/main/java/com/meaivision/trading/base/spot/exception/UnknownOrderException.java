package com.meaivision.trading.base.spot.exception;

/** No open order has this client id. */
public class UnknownOrderException extends SpotException {
  public UnknownOrderException(String message) {
    super(message);
  }

  public UnknownOrderException(String message, Throwable cause) {
    super(message, cause);
  }
}
