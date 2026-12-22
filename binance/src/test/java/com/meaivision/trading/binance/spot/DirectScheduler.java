package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.transport.stream.Scheduler;
import java.time.Duration;

/** Runs at once on the caller's thread, so a test sees events as soon as a call returns. */
final class DirectScheduler implements Scheduler {

  @Override
  public void execute(Runnable task) {
    task.run();
  }

  @Override
  public void schedule(Runnable task, Duration delay) {
    // nothing is due within a test
  }
}
