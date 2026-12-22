package com.meaivision.trading.base.spot.exception;

/** The exchange cannot do this; see its capabilities. */
public class NotSupportedException extends SpotException {
  public NotSupportedException(String message) {
    super(message);
  }

  public NotSupportedException(String message, Throwable cause) {
    super(message, cause);
  }
}
