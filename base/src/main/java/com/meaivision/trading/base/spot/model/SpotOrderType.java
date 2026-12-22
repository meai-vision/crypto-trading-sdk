package com.meaivision.trading.base.spot.model;

/** How an order executes once it is active; see {@link Trigger} for when it becomes active. */
public enum SpotOrderType {
  LIMIT,
  /** A limit order that is refused if it would execute at once, so it never pays the taker fee. */
  LIMIT_MAKER,
  MARKET
}
