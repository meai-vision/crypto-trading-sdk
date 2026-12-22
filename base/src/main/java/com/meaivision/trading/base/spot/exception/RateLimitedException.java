package com.meaivision.trading.base.spot.exception;

import java.time.Duration;

/**
 * The exchange asks to slow down. Sending more before {@code retryAfter} has passed risks a ban of
 * the address, which also cuts public market data.
 */
public class RateLimitedException extends SpotException {

  private final Duration retryAfter;

  public RateLimitedException(String message, Duration retryAfter) {
    super(message);
    this.retryAfter = retryAfter;
  }

  public Duration retryAfter() {
    return retryAfter;
  }
}
