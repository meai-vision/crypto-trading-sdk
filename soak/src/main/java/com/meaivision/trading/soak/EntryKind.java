package com.meaivision.trading.soak;

/** How a cycle buys: at once, or waiting for the price to fall or rise to a trigger. */
public enum EntryKind {
  MARKET,
  ON_DIP,
  ON_RISE
}
