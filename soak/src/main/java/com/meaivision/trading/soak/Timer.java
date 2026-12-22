package com.meaivision.trading.soak;

import java.time.Duration;
import java.time.Instant;

/** Time as the run sees it, so that a test can pass hours in a moment and move the market. */
public interface Timer {

  Instant now();

  void sleep(Duration duration);

  /** Whether the person running the program asked it to end; waits are cut short then. */
  boolean stopRequested();
}
