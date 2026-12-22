package com.meaivision.trading.base.spot.exception;

/** The account does not have the money or coins the order needs. */
public class InsufficientBalanceException extends SpotException {
  public InsufficientBalanceException(String message) {
    super(message);
  }

  public InsufficientBalanceException(String message, Throwable cause) {
    super(message, cause);
  }
}
