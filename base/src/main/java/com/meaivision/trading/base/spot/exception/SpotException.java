package com.meaivision.trading.base.spot.exception;

import com.meaivision.trading.base.exception.TradingException;

/** Any failure of a spot operation; the subtypes say what the caller can do about it. */
public class SpotException extends TradingException {
  public SpotException(String message) {
    super(message);
  }

  public SpotException(String message, Throwable cause) {
    super(message, cause);
  }
}
