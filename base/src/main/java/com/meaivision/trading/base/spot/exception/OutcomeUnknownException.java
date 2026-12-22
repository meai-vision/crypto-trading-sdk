package com.meaivision.trading.base.spot.exception;

/**
 * A request that changes something was sent and no answer came: it may or may not have been done.
 * Look the order up by its client id before doing anything else.
 */
public class OutcomeUnknownException extends SpotException {
  public OutcomeUnknownException(String message) {
    super(message);
  }

  public OutcomeUnknownException(String message, Throwable cause) {
    super(message, cause);
  }
}
