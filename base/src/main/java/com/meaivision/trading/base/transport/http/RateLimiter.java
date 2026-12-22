package com.meaivision.trading.base.transport.http;

import java.time.Duration;

/** Keeps the calls of one exchange and key under its limit. */
public interface RateLimiter {

  /**
   * Waits until a call of this weight fits.
   *
   * @throws com.meaivision.trading.base.spot.exception.RateLimitedException at once while the
   *     exchange's own pause lasts: a thread that has to place an exit must not sleep through a ban
   *     unaware
   */
  void acquire(int weight);

  /** The exchange asked for silence. */
  void pause(Duration duration);
}
