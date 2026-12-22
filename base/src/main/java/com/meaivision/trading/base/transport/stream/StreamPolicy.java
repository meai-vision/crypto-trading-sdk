package com.meaivision.trading.base.transport.stream;

import java.time.Duration;

/**
 * How a stream is kept alive.
 *
 * @param checkEvery how often the connection is pinged and judged
 * @param deadAfter silence, not even a pong, after which the connection is dropped
 * @param maxAge age at which it is replaced, before the exchange cuts it (many do after 24 hours)
 * @param firstRetry wait before the first reconnection; doubled after every failure
 * @param longestRetry the most the wait grows to
 */
public record StreamPolicy(
    Duration checkEvery,
    Duration deadAfter,
    Duration maxAge,
    Duration firstRetry,
    Duration longestRetry) {

  public static final StreamPolicy DEFAULT =
      new StreamPolicy(
          Duration.ofSeconds(15),
          Duration.ofSeconds(60),
          Duration.ofHours(23),
          Duration.ofSeconds(1),
          Duration.ofSeconds(30));
}
