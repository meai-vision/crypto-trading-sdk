package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import java.math.BigDecimal;
import java.time.Instant;

/** One order in the simulated book: what was asked, how far it got and what it holds locked. */
final class Holding {

  final NewOrder request;
  final String exchangeOrderId;
  private BigDecimal filled = BigDecimal.ZERO;
  private SpotOrderStatus status = SpotOrderStatus.NEW;
  private Instant updatedAt;

  /** Whether a conditional order's price was reached. */
  boolean triggered;

  /** What one unit of the order holds locked; null while it holds nothing. */
  BigDecimal lockedPerUnit;

  /** The other order of a take and stop pair; null if alone. */
  Holding pair;

  Holding(NewOrder request, String exchangeOrderId, Instant now) {
    this.request = request;
    this.exchangeOrderId = exchangeOrderId;
    this.updatedAt = now;
  }

  boolean isOpen() {
    return status.isOpen();
  }

  /** Waiting for its trigger, so it cannot execute yet. */
  boolean isDormant() {
    return request.isConditional() && !triggered;
  }

  BigDecimal remaining() {
    return request.quantity().subtract(filled);
  }

  /** The asset the order spends. */
  String spends() {
    return request.side() == Side.BUY ? request.instrument().quote() : request.instrument().base();
  }

  void add(BigDecimal quantity, Instant now) {
    filled = filled.add(quantity);
    status = remaining().signum() == 0 ? SpotOrderStatus.FILLED : SpotOrderStatus.PARTIALLY_FILLED;
    updatedAt = now;
  }

  void end(SpotOrderStatus last, Instant now) {
    status = last;
    updatedAt = now;
  }

  Order snapshot() {
    return new Order(
        request.instrument(),
        request.clientOrderId(),
        exchangeOrderId,
        request.side(),
        request.type(),
        request.quantity(),
        request.price(),
        request.trigger(),
        filled,
        status,
        updatedAt);
  }
}
