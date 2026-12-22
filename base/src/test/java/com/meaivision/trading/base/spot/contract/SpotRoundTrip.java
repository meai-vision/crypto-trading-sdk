package com.meaivision.trading.base.spot.contract;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Everything a program does with an account, once: rest and cancel, buy, protect, sell. Each
 * adapter runs it against its fake in every build and against its test network on request.
 */
public final class SpotRoundTrip {

  private static final Duration PATIENCE = Duration.ofSeconds(15);

  private final SpotExchange exchange;
  private final Instrument instrument;
  private final Consumer<String> report;
  private final List<OrderEvent> events = new CopyOnWriteArrayList<>();
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();

  public SpotRoundTrip(SpotExchange exchange, Instrument instrument, Consumer<String> report) {
    this.exchange = exchange;
    this.instrument = instrument;
    this.report = report;
  }

  /**
   * @param price about what the market trades at
   */
  public void run(BigDecimal price) {
    listen();
    Instant start = exchange.instruments().serverTime().minusSeconds(60);
    InstrumentRules rules = exchange.instruments().rules(instrument);
    BigDecimal below = rules.roundPrice(times(price, "0.9"), RoundingMode.DOWN);
    BigDecimal above = rules.roundPrice(times(price, "1.1"), RoundingMode.UP);
    // twice the least, so that what is left after fees can still be sold
    BigDecimal quantity =
        rules.minSellableQuantity(times(price, "0.8")).multiply(BigDecimal.valueOf(2));

    restAndCancel(quantity, below);
    boolean waits = exchange.capabilities().conditionalMarket();
    if (waits) {
      try {
        conditionalBuy(quantity, below);
      } catch (NotSupportedException e) {
        report.accept("no purchase on a fall here: " + e.getMessage());
      }
    }
    BigDecimal held =
        rules.roundQuantityDown(
            buy(quantity, rules.roundPrice(times(price, "1.01"), RoundingMode.UP)));
    if (exchange.protection().isPresent()) {
      protectAndWithdraw(held, above, below);
    } else if (waits) {
      stopAndWithdraw(held, below);
    }
    NewOrder sale = NewOrder.market(instrument, Side.SELL, held, ClientOrderId.random());
    exchange.orders().place(sale);
    await("the sale is reported", () -> fillOf(sale.clientOrderId()) != null);

    List<Fill> past = exchange.account().fills(instrument, start);
    assertTrue(
        past.stream().anyMatch(fill -> fill.clientOrderId().equals(sale.clientOrderId())),
        () -> "the sale is not among the past trades: " + past);
    assertTrue(failures.isEmpty(), failures::toString);
    report.accept("done, past trades read: " + past.size());
  }

  private void listen() {
    exchange
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                events.add(event);
              }

              @Override
              public void onFailure(Throwable failure) {
                failures.add(failure);
              }
            });
    await("events flow", () -> events.contains(new OrderEvent.Resynced()));
  }

  private void restAndCancel(BigDecimal quantity, BigDecimal price) {
    NewOrder order = NewOrder.limit(instrument, Side.BUY, quantity, price, ClientOrderId.random());
    exchange.orders().place(order);
    assertTrue(now(order.clientOrderId()).status().isOpen());
    exchange.orders().cancel(instrument, order.clientOrderId());
    await(
        "the cancellation is reported under the order's own id",
        () -> reportedAs(order.clientOrderId(), SpotOrderStatus.CANCELED));
  }

  private void conditionalBuy(BigDecimal quantity, BigDecimal trigger) {
    String money = instrument.quote();
    BigDecimal lockedBefore = exchange.account().balance(money).locked();
    NewOrder order =
        NewOrder.market(instrument, Side.BUY, quantity, ClientOrderId.random())
            .when(new Trigger(trigger, Trigger.Direction.FALLS_TO));
    exchange.orders().place(order);
    boolean locks = exchange.account().balance(money).locked().compareTo(lockedBefore) > 0;
    report.accept("a waiting conditional buy locks money: " + locks);
    Order waiting = now(order.clientOrderId());
    assertTrue(waiting.status().isOpen() && waiting.trigger() != null, waiting::toString);
    exchange.orders().cancel(instrument, order.clientOrderId());
  }

  /** Buys at the market and returns what the account received. */
  /** At market, or where that cannot be asked for in coins, at a price sure to be met at once. */
  private BigDecimal buy(BigDecimal quantity, BigDecimal ceiling) {
    NewOrder order = NewOrder.market(instrument, Side.BUY, quantity, ClientOrderId.random());
    try {
      exchange.orders().place(order);
    } catch (NotSupportedException e) {
      order = NewOrder.limit(instrument, Side.BUY, quantity, ceiling, ClientOrderId.random());
      exchange.orders().place(order);
    }
    ClientOrderId bought = order.clientOrderId();
    await("the whole buy is reported", () -> reportedAs(bought, SpotOrderStatus.FILLED));
    BigDecimal received =
        events.stream()
            .filter(event -> event instanceof OrderEvent.Filled)
            .map(event -> ((OrderEvent.Filled) event).fill())
            .filter(fill -> fill.clientOrderId().equals(bought))
            .map(Fill::netQuantity)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    report.accept("bought " + quantity + ", received " + received);
    return received;
  }

  /** Where there is no pair, a stop alone: the most a program can rest there. */
  private void stopAndWithdraw(BigDecimal quantity, BigDecimal stop) {
    NewOrder order =
        NewOrder.market(instrument, Side.SELL, quantity, ClientOrderId.random())
            .when(new Trigger(stop, Trigger.Direction.FALLS_TO));
    exchange.orders().place(order);
    assertTrue(now(order.clientOrderId()).status().isOpen());
    exchange.orders().cancel(instrument, order.clientOrderId());
    assertFalse(now(order.clientOrderId()).status().isOpen());
  }

  private void protectAndWithdraw(BigDecimal quantity, BigDecimal take, BigDecimal stop) {
    ProtectiveOrders protection = exchange.protection().orElseThrow();
    ProtectiveExit exit =
        new ProtectiveExit(
            instrument, quantity, take, stop, ClientOrderId.random(), ClientOrderId.random());
    protection.place(exit);
    assertTrue(now(exit.takeId()).status().isOpen() && now(exit.stopId()).status().isOpen());
    protection.cancelPair(instrument, exit.stopId());
    report.accept("withdrawn take ends as " + now(exit.takeId()).status());
    assertFalse(now(exit.takeId()).status().isOpen());
    assertFalse(now(exit.stopId()).status().isOpen());
  }

  private Order now(ClientOrderId id) {
    return exchange.orders().find(instrument, id).orElseThrow();
  }

  private Fill fillOf(ClientOrderId id) {
    return events.stream()
        .filter(event -> event instanceof OrderEvent.Filled)
        .map(event -> ((OrderEvent.Filled) event).fill())
        .filter(fill -> fill.clientOrderId().equals(id))
        .findFirst()
        .orElse(null);
  }

  private boolean reportedAs(ClientOrderId id, SpotOrderStatus status) {
    return events.stream()
        .map(SpotRoundTrip::orderOf)
        .anyMatch(
            order -> order != null && order.clientOrderId().equals(id) && order.status() == status);
  }

  private static Order orderOf(OrderEvent event) {
    return switch (event) {
      case OrderEvent.OrderUpdated updated -> updated.order();
      case OrderEvent.Filled filled -> filled.order();
      default -> null;
    };
  }

  private void await(String what, BooleanSupplier condition) {
    Instant until = Instant.now().plus(PATIENCE);
    while (!condition.getAsBoolean()) {
      assertTrue(Instant.now().isBefore(until), () -> "not in time: " + what + " " + events);
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
  }

  private static BigDecimal times(BigDecimal price, String factor) {
    return price.multiply(new BigDecimal(factor));
  }
}
