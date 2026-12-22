package com.meaivision.trading.soak;

/** How a cycle ended. */
public enum Exit {
  NOT_ENTERED,
  TAKE,
  STOP,
  TAKE_IN_PART,
  TIMED_OUT,
  PROTECTION_REFUSED,
  PROTECTION_LOST,
  STOPPED,
  RECOVERED,
  FAILED
}
