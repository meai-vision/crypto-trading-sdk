package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** The orders of one instrument: placing them safely, and working out what a cycle holds. */
final class CycleOrders {

  private static final int LOOKUPS = 3;

  private final SpotExchange exchange;
  private final Instrument instrument;
  private final Journal journal;
  private final Timer timer;
  private final Duration poll;

  CycleOrders(
      SpotExchange exchange, Instrument instrument, Journal journal, Timer timer, Duration poll) {
    this.exchange = exchange;
    this.instrument = instrument;
    this.journal = journal;
    this.timer = timer;
    this.poll = poll;
  }

  void place(Cycle cycle, NewOrder order) {
    try {
      exchange.orders().place(order);
    } catch (OutcomeUnknownException e) {
      journal.finding(cycle, "the outcome of an order was unknown: " + e.getMessage());
      // never sent again: it is either found, or reported as not placed
      requireFound(order.clientOrderId(), e);
    }
  }

  void protect(Cycle cycle, ProtectiveExit exit) {
    try {
      exchange.protection().orElseThrow().place(exit);
    } catch (OutcomeUnknownException e) {
      journal.finding(cycle, "the outcome of the take and stop was unknown: " + e.getMessage());
      requireFound(exit.takeId(), e);
    }
  }

  Optional<Order> find(ClientOrderId id) {
    return exchange.orders().find(instrument, id);
  }

  Order get(ClientOrderId id) {
    return find(id).orElseThrow(() -> new IllegalStateException("The exchange lost order " + id));
  }

  /**
   * Cancels whatever of the cycle still waits; a cancelled half of a pair takes the other along.
   */
  void cancelOpen(Cycle cycle) {
    for (Order order : open(cycle)) {
      if (find(order.clientOrderId()).filter(now -> now.status().isOpen()).isPresent()) {
        exchange.orders().cancel(instrument, order.clientOrderId());
      }
    }
  }

  List<Order> open(Cycle cycle) {
    return exchange.orders().open(instrument).stream()
        .filter(order -> cycle.owns(order.clientOrderId()))
        .toList();
  }

  List<Fill> fills(Cycle cycle) {
    return exchange.account().fills(instrument, cycle.since()).stream()
        .filter(fill -> cycle.owns(fill.clientOrderId()))
        .toList();
  }

  /** Coins the cycle bought, less fees taken from them, less what it sold again. */
  BigDecimal held(Cycle cycle) {
    return held(fills(cycle));
  }

  static BigDecimal held(List<Fill> fills) {
    return fills.stream()
        .map(fill -> fill.side() == Side.BUY ? fill.netQuantity() : fill.quantity().negate())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /**
   * Cancels what still waits and sells what the cycle still holds. What is too little to be sold
   * stays, as it would on a real account.
   */
  void unwind(Cycle cycle, InstrumentRules rules, BigDecimal price) {
    cancelOpen(cycle);
    BigDecimal quantity = rules.roundQuantityDown(held(cycle));
    if (quantity.compareTo(rules.minSellableQuantity(price)) < 0) {
      return;
    }
    ClientOrderId sale = cycle.saleId(timer.now());
    place(cycle, NewOrder.market(instrument, Side.SELL, quantity, sale));
    Order sold = get(sale);
    for (int lookup = 0; sold.status().isOpen() && lookup < LOOKUPS; lookup++) {
      timer.sleep(poll);
      sold = get(sale);
    }
    awaitFills(sold);
  }

  /** The history of fills can be behind the order it belongs to. */
  void awaitFills(Order order) {
    for (int lookup = 0; lookup < LOOKUPS; lookup++) {
      BigDecimal listed =
          exchange.account().fills(instrument, order.updatedAt().minusSeconds(60)).stream()
              .filter(fill -> fill.clientOrderId().equals(order.clientOrderId()))
              .map(Fill::quantity)
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      if (listed.compareTo(order.filledQuantity()) >= 0) {
        return;
      }
      timer.sleep(poll);
    }
  }

  private void requireFound(ClientOrderId id, OutcomeUnknownException unknown) {
    for (int lookup = 0; lookup < LOOKUPS; lookup++) {
      timer.sleep(poll);
      if (find(id).isPresent()) {
        return;
      }
    }
    throw unknown;
  }
}
