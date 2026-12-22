package com.meaivision.trading.base.util;

import java.time.Duration;

/** Waiting between two looks at something an exchange has not finished yet. */
public final class Pauses {

  private Pauses() {}

  /** Sleeps; an interrupt cuts the wait short and stays set for the caller to see. */
  public static void sleep(Duration duration) {
    try {
      Thread.sleep(duration);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
