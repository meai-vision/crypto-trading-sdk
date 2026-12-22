package com.meaivision.trading.base.spot.model;

/**
 * Which side of an exchange a client talks to. There is no default on purpose: code that does not
 * say where it trades must not compile, or a test would place real orders.
 */
public enum Environment {
  PRODUCTION,
  TEST
}
