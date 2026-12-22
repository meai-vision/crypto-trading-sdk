package com.meaivision.trading.base.spot.exception;

/**
 * Nothing was changed: the request did not reach the exchange or only read. It may be tried again.
 */
public class ExchangeUnavailableException extends SpotException {
  public ExchangeUnavailableException(String message) {
    super(message);
  }

  public ExchangeUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
