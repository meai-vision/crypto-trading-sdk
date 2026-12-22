package com.meaivision.trading.base.spot.model;

public enum TradingStatus {
  TRADING,
  /** Halted, delisting or not yet open: no order will be accepted. */
  SUSPENDED
}
