package com.meaivision.trading.base.spot.exception;

/** An order with this client id already exists: the first request was accepted. */
public class DuplicateOrderException extends SpotException {
  public DuplicateOrderException(String message) {
    super(message);
  }

  public DuplicateOrderException(String message, Throwable cause) {
    super(message, cause);
  }
}
