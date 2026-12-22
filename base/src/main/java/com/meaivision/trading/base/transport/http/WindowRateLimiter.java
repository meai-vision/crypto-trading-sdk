package com.meaivision.trading.base.transport.http;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/** At most {@code capacity} of weight in any window of time. */
public final class WindowRateLimiter implements RateLimiter {

  /** How the limiter waits; a seam for tests. */
  public interface Sleeper {
    void sleep(Duration duration) throws InterruptedException;
  }

  private record Spent(Instant at, int weight) {}

  private final int capacity;
  private final Duration window;
  private final Clock clock;
  private final Sleeper sleeper;
  private final Deque<Spent> spent = new ArrayDeque<>();
  private int used;
  private Instant pausedUntil = Instant.MIN;

  public WindowRateLimiter(int capacity, Duration window) {
    this(capacity, window, Clock.systemUTC(), Thread::sleep);
  }

  public WindowRateLimiter(int capacity, Duration window, Clock clock, Sleeper sleeper) {
    this.capacity = capacity;
    this.window = window;
    this.clock = clock;
    this.sleeper = sleeper;
  }

  @Override
  public void acquire(int weight) {
    if (weight > capacity) {
      throw new IllegalArgumentException("A call of weight " + weight + " never fits " + capacity);
    }
    Duration wait = tryTake(weight);
    while (!wait.isZero()) {
      sleep(wait);
      wait = tryTake(weight);
    }
  }

  @Override
  public synchronized void pause(Duration duration) {
    Instant until = clock.instant().plus(duration);
    if (until.isAfter(pausedUntil)) {
      pausedUntil = until;
    }
  }

  /** Takes the weight and returns zero, or says how long to wait before trying again. */
  private synchronized Duration tryTake(int weight) {
    Instant now = clock.instant();
    if (now.isBefore(pausedUntil)) {
      Duration left = Duration.between(now, pausedUntil);
      throw new RateLimitedException("The exchange asked to wait " + left, left);
    }
    while (!spent.isEmpty() && !spent.peekFirst().at().plus(window).isAfter(now)) {
      used -= spent.removeFirst().weight();
    }
    if (used + weight > capacity) {
      return Duration.between(now, spent.peekFirst().at().plus(window));
    }
    spent.addLast(new Spent(now, weight));
    used += weight;
    return Duration.ZERO;
  }

  private void sleep(Duration duration) {
    try {
      sleeper.sleep(duration);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ExchangeUnavailableException("Interrupted while waiting for the rate limit", e);
    }
  }
}
