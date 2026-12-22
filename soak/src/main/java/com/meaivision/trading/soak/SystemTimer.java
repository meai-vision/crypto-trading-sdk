package com.meaivision.trading.soak;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The machine's clock, and a stop request that wakes a sleeper. */
public final class SystemTimer implements Timer {

  private final CountDownLatch stop = new CountDownLatch(1);

  @Override
  public Instant now() {
    return Instant.now();
  }

  @Override
  public void sleep(Duration duration) {
    try {
      // after a stop request the program still has to unwind, at its usual pace
      if (stopRequested()) {
        Thread.sleep(duration);
      } else {
        stop.await(duration.toMillis(), TimeUnit.MILLISECONDS);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted", e);
    }
  }

  @Override
  public boolean stopRequested() {
    return stop.getCount() == 0;
  }

  public void requestStop() {
    stop.countDown();
  }
}
