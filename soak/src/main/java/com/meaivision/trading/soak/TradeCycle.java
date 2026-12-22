package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * One cycle up to the moment it is decided: buy, put the take and the stop up, wait for one of
 * them. Whatever is left afterwards is unwound by the caller, however the cycle ended.
 */
final class TradeCycle {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private final SpotExchange exchange;
  private final CycleOrders orders;
  private final PriceSource prices;
  private final SoakSettings settings;
  private final Journal journal;
  private final Timer timer;

  TradeCycle(
      SpotExchange exchange,
      CycleOrders orders,
      PriceSource prices,
      SoakSettings settings,
      Journal journal,
      Timer timer) {
    this.exchange = exchange;
    this.orders = orders;
    this.prices = prices;
    this.settings = settings;
    this.journal = journal;
    this.timer = timer;
  }

  Exit run(Cycle cycle) {
    InstrumentRules rules = exchange.instruments().rules(settings.instrument());
    if (!enter(cycle, rules)) {
      return timer.stopRequested() ? Exit.STOPPED : Exit.NOT_ENTERED;
    }
    return protectAndWait(cycle, rules);
  }

  private boolean enter(Cycle cycle, InstrumentRules rules) {
    NewOrder order = entryOrder(cycle, rules);
    journal.note(cycle, "entry", describe(order));
    try {
      orders.place(cycle, order);
    } catch (OrderRejectedException e) {
      journal.finding(cycle, "the entry was refused: " + e.getMessage());
      return false;
    }
    awaitUntil(settings.entryWait(), () -> !orders.get(order.clientOrderId()).status().isOpen());
    if (orders.get(order.clientOrderId()).status().isOpen()) {
      cancelEntry(order);
    }
    Order entry = orders.get(order.clientOrderId());
    if (entry.filledQuantity().signum() == 0) {
      return false;
    }
    orders.awaitFills(entry);
    return true;
  }

  private void cancelEntry(NewOrder order) {
    try {
      exchange.orders().cancel(order.instrument(), order.clientOrderId());
    } catch (UnknownOrderException e) {
      // it closed between the look and the cancellation; the caller reads how
    }
  }

  private NewOrder entryOrder(Cycle cycle, InstrumentRules rules) {
    BigDecimal price = prices.lastPrice(settings.instrument());
    BigDecimal quantity =
        rules.roundQuantityDown(settings.orderValue().divide(price, 12, RoundingMode.DOWN));
    NewOrder market = NewOrder.market(settings.instrument(), Side.BUY, quantity, cycle.buyId());
    BigDecimal offset = settings.entryOffsetPercent();
    return switch (cycle.entry()) {
      case MARKET -> market;
      case ON_DIP ->
          market.when(
              new Trigger(
                  rules.roundPrice(moved(price, offset.negate()), RoundingMode.DOWN),
                  Trigger.Direction.FALLS_TO));
      case ON_RISE ->
          market.when(
              new Trigger(
                  rules.roundPrice(moved(price, offset), RoundingMode.UP),
                  Trigger.Direction.RISES_TO));
    };
  }

  /*
   * The distances are taken from the purchase and from the last price, whichever is farther out. An
   * exchange accepts the pair only while the last trade lies between the two, and a purchase at the
   * asking price can be further from it than the distances: the testnet's spread is.
   */
  private Exit protectAndWait(Cycle cycle, InstrumentRules rules) {
    BigDecimal entryPrice = averagePrice(orders.fills(cycle), Side.BUY);
    BigDecimal last = prices.lastPrice(settings.instrument());
    BigDecimal take =
        rules.roundPrice(moved(entryPrice.max(last), settings.takePercent()), RoundingMode.UP);
    BigDecimal stop =
        rules.roundPrice(
            moved(entryPrice.min(last), settings.stopPercent().negate()), RoundingMode.DOWN);
    BigDecimal quantity = rules.roundQuantityDown(orders.held(cycle));
    if (quantity.compareTo(rules.minSellableQuantity(stop)) < 0) {
      journal.finding(cycle, "too little was bought to be protected: " + quantity);
      return Exit.PROTECTION_REFUSED;
    }
    ProtectiveExit exit =
        new ProtectiveExit(
            settings.instrument(), quantity, take, stop, cycle.takeId(), cycle.stopId());
    journal.note(
        cycle,
        "protect",
        Map.of(
            "bought", entryPrice, "last", last, "quantity", quantity, "take", take, "stop", stop));
    try {
      orders.protect(cycle, exit);
    } catch (OrderRejectedException e) {
      journal.finding(cycle, "the take and stop were refused: " + e.getMessage());
      return Exit.PROTECTION_REFUSED;
    }
    return awaitExit(cycle);
  }

  private Exit awaitExit(Cycle cycle) {
    Instant deadline = timer.now().plus(settings.maxHolding());
    while (!timer.stopRequested() && timer.now().isBefore(deadline)) {
      Order take = orders.get(cycle.takeId());
      Order stop = orders.get(cycle.stopId());
      if (stop.status() == SpotOrderStatus.FILLED) {
        orders.awaitFills(stop);
        return Exit.STOP;
      }
      if (take.status() == SpotOrderStatus.FILLED) {
        orders.awaitFills(take);
        return Exit.TAKE;
      }
      if (take.filledQuantity().signum() > 0 && !stop.status().isOpen()) {
        journal.finding(cycle, "the take filled in part and the stop was withdrawn");
        return Exit.TAKE_IN_PART;
      }
      if (!take.status().isOpen() && !stop.status().isOpen()) {
        journal.finding(
            cycle, "take " + take.status() + " and stop " + stop.status() + " with nothing sold");
        return Exit.PROTECTION_LOST;
      }
      timer.sleep(settings.poll());
    }
    return timer.stopRequested() ? Exit.STOPPED : Exit.TIMED_OUT;
  }

  private void awaitUntil(Duration patience, BooleanSupplier condition) {
    Instant deadline = timer.now().plus(patience);
    while (!condition.getAsBoolean() && !timer.stopRequested() && timer.now().isBefore(deadline)) {
      timer.sleep(settings.poll());
    }
  }

  static BigDecimal averagePrice(List<Fill> fills, Side side) {
    BigDecimal quantity = BigDecimal.ZERO;
    BigDecimal value = BigDecimal.ZERO;
    for (Fill fill : fills) {
      if (fill.side() == side) {
        quantity = quantity.add(fill.quantity());
        value = value.add(fill.price().multiply(fill.quantity()));
      }
    }
    return quantity.signum() == 0
        ? BigDecimal.ZERO
        : value.divide(quantity, 8, RoundingMode.HALF_UP);
  }

  private static BigDecimal moved(BigDecimal price, BigDecimal percent) {
    return price.multiply(HUNDRED.add(percent)).divide(HUNDRED, 12, RoundingMode.HALF_UP);
  }

  private static Map<String, Object> describe(NewOrder order) {
    return Map.of(
        "quantity",
        order.quantity(),
        "when",
        order.isConditional()
            ? order.trigger().direction() + " " + order.trigger().price().toPlainString()
            : "now");
  }
}
