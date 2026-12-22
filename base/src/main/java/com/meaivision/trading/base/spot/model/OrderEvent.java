package com.meaivision.trading.base.spot.model;

/**
 * What happens to an account's orders, as it happens. Events may be delivered more than once and
 * late; a {@link Filled} is identified by its trade id.
 */
public sealed interface OrderEvent {

  /** An order was accepted, cancelled, rejected or expired. */
  record OrderUpdated(Order order) implements OrderEvent {}

  /** An order executed, wholly or in part; {@code order} is its state after this fill. */
  record Filled(Fill fill, Order order) implements OrderEvent {}

  /** Events may be lost from now on. */
  record Disconnected(String reason) implements OrderEvent {}

  /**
   * Events flow from now on: the first thing every subscriber hears, and said again after every
   * interruption. What happened before must be read from the exchange.
   */
  record Resynced() implements OrderEvent {}
}
