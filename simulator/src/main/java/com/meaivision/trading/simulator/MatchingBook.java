package com.meaivision.trading.simulator;

import com.meaivision.trading.base.model.enums.TimeInForce;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The orders and how trades of the market execute them. A waiting limit order executes at its price
 * when the market reaches it, for at most what traded; a market order, and a limit order that
 * crosses the market when it becomes active, execute at once at the last price. There is no queue
 * ahead of an order, so fills here are kinder than on a real book.
 */
final class MatchingBook implements SpotOrders, ProtectiveOrders {

  private final Market market;
  private final Ledger ledger;
  private final SimulatedEvents events;
  private final SimulatedFaults faults;
  private final Capabilities capabilities;
  private final Fees fees;
  private final Map<ClientOrderId, Holding> orders = new LinkedHashMap<>();
  private long lastOrderId;
  private long lastTradeId;

  MatchingBook(
      Market market,
      Ledger ledger,
      SimulatedEvents events,
      SimulatedFaults faults,
      Capabilities capabilities,
      Fees fees) {
    this.market = market;
    this.ledger = ledger;
    this.events = events;
    this.faults = faults;
    this.capabilities = capabilities;
    this.fees = fees;
  }

  @Override
  public Order place(NewOrder request) {
    Order placed = thenDeliver(() -> accept(request));
    if (faults.takeLostAnswer()) {
      throw new OutcomeUnknownException("No answer about order " + request.clientOrderId());
    }
    return placed;
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    return thenDeliver(
        () -> {
          Holding holding = openHolding(instrument, clientOrderId);
          withdraw(holding);
          if (holding.pair != null && holding.pair.isOpen()) {
            withdraw(holding.pair);
          }
          return holding.snapshot();
        });
  }

  @Override
  public void cancelPair(Instrument instrument, ClientOrderId eitherId) {
    cancel(instrument, eitherId);
  }

  @Override
  public synchronized Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return Optional.ofNullable(orders.get(clientOrderId))
        .filter(holding -> holding.request.instrument().equals(instrument))
        .map(Holding::snapshot);
  }

  @Override
  public synchronized List<Order> open(Instrument instrument) {
    return openHoldings(instrument).stream().map(Holding::snapshot).toList();
  }

  @Override
  public synchronized List<Order> open() {
    return orders.values().stream().filter(Holding::isOpen).map(Holding::snapshot).toList();
  }

  @Override
  public List<Order> place(ProtectiveExit exit) {
    return thenDeliver(() -> acceptPair(exit));
  }

  /** A trade of the market at {@code price} for {@code quantity}. */
  void trade(Instrument instrument, BigDecimal price, BigDecimal quantity) {
    thenDeliver(
        () -> {
          market.traded(instrument, price);
          BigDecimal available = quantity;
          for (Holding holding : openHoldings(instrument)) {
            // an earlier order of this trade may have withdrawn it
            if (!holding.isOpen()) {
              continue;
            }
            if (holding.isDormant()) {
              triggerIfReached(holding, price);
            } else if (isCrossed(holding.request, price) && available.signum() > 0) {
              BigDecimal executed = holding.remaining().min(available);
              execute(holding, holding.request.price(), executed, fees.maker());
              available = available.subtract(executed);
            }
          }
          return null;
        });
  }

  private <T> T thenDeliver(Supplier<T> operation) {
    try {
      synchronized (this) {
        return operation.get();
      }
    } finally {
      events.deliver();
    }
  }

  private Order accept(NewOrder request) {
    validate(request);
    Holding holding = new Holding(request, "S" + (lastOrderId + 1), market.serverTime());
    if (!request.isConditional() || capabilities.conditionalLocksFunds()) {
      lock(holding);
    }
    lastOrderId++;
    add(holding);
    events.publish(new OrderEvent.OrderUpdated(holding.snapshot()));
    if (!request.isConditional()) {
      executeIfCrossing(holding);
      expireIfImmediate(holding);
    }
    return holding.snapshot();
  }

  private void validate(NewOrder request) {
    String rejection = faults.takeRejection();
    if (rejection != null) {
      throw new OrderRejectedException(rejection);
    }
    Holding before = orders.get(request.clientOrderId());
    if (before != null && before.isOpen()) {
      // like real exchanges, an id is taken only while its order is open
      throw new DuplicateOrderException("Order " + request.clientOrderId() + " exists");
    }
    market.rules(request.instrument()).check(request);
    if (request.isConditional()) {
      requireCanWait(request);
    } else if (request.type() != SpotOrderType.LIMIT && lastPrice(request).isEmpty()) {
      throw new OrderRejectedException("Nothing has traded yet");
    } else if (request.type() == SpotOrderType.LIMIT_MAKER && isCrossedNow(request)) {
      throw new OrderRejectedException("It would execute at once");
    }
  }

  private void requireCanWait(NewOrder request) {
    if (!capabilities.supportsTrigger(request.type())) {
      throw new NotSupportedException("No conditional " + request.type() + " orders here");
    }
    if (lastPrice(request).filter(request.trigger()::isReachedBy).isPresent()) {
      throw new OrderRejectedException("The trigger is reached already");
    }
  }

  private List<Order> acceptPair(ProtectiveExit exit) {
    NewOrder take = exit.take();
    NewOrder stop = exit.stop();
    validate(take);
    validate(stop);
    BigDecimal price =
        lastPrice(take).orElseThrow(() -> new OrderRejectedException("Nothing has traded yet"));
    if (price.compareTo(exit.takePrice()) >= 0 || price.compareTo(exit.stopPrice()) <= 0) {
      throw new OrderRejectedException("The price is not between the stop and the take");
    }
    Holding takeHolding = new Holding(take, "S" + (lastOrderId + 1), market.serverTime());
    Holding stopHolding = new Holding(stop, "S" + (lastOrderId + 2), market.serverTime());
    // both cover the same coins, which are locked once, by the take
    lock(takeHolding);
    lastOrderId += 2;
    takeHolding.pair = stopHolding;
    stopHolding.pair = takeHolding;
    for (Holding holding : List.of(takeHolding, stopHolding)) {
      add(holding);
      events.publish(new OrderEvent.OrderUpdated(holding.snapshot()));
    }
    return List.of(takeHolding.snapshot(), stopHolding.snapshot());
  }

  /** The newest order of an id takes the older one's place, at the end of the queue. */
  private void add(Holding holding) {
    orders.remove(holding.request.clientOrderId());
    orders.put(holding.request.clientOrderId(), holding);
  }

  private void triggerIfReached(Holding holding, BigDecimal price) {
    if (!holding.request.trigger().isReachedBy(price)) {
      return;
    }
    holding.triggered = true;
    if (holding.pair != null) {
      // frees the coins the other order held
      withdraw(holding.pair);
    }
    try {
      if (holding.lockedPerUnit == null) {
        lock(holding);
      }
      executeIfCrossing(holding);
    } catch (InsufficientBalanceException e) {
      release(holding);
      holding.end(SpotOrderStatus.REJECTED, market.serverTime());
      events.publish(new OrderEvent.OrderUpdated(holding.snapshot()));
    }
  }

  private void executeIfCrossing(Holding holding) {
    NewOrder request = holding.request;
    Optional<BigDecimal> price = lastPrice(request);
    boolean atOnce = request.type() == SpotOrderType.MARKET || isCrossedNow(request);
    if (price.isPresent() && atOnce) {
      execute(holding, price.get(), holding.remaining(), fees.taker());
    }
  }

  private void expireIfImmediate(Holding holding) {
    TimeInForce inForce = holding.request.timeInForce();
    if (holding.isOpen() && (inForce == TimeInForce.IOC || inForce == TimeInForce.FOK)) {
      release(holding);
      holding.end(SpotOrderStatus.EXPIRED, market.serverTime());
      events.publish(new OrderEvent.OrderUpdated(holding.snapshot()));
    }
  }

  private void execute(Holding holding, BigDecimal price, BigDecimal quantity, BigDecimal rate) {
    if (holding.pair != null && holding.pair.isOpen()) {
      withdraw(holding.pair);
    }
    Instrument instrument = holding.request.instrument();
    boolean buying = holding.request.side() == Side.BUY;
    BigDecimal value = price.multiply(quantity);
    BigDecimal held =
        holding.lockedPerUnit == null ? BigDecimal.ZERO : holding.lockedPerUnit.multiply(quantity);
    ledger.settle(holding.spends(), held, buying ? value : quantity);
    String received = buying ? instrument.base() : instrument.quote();
    BigDecimal brought = buying ? quantity : value;
    BigDecimal fee = brought.multiply(rate);
    ledger.credit(received, brought.subtract(fee));
    // one reading of the clock: the order and its fill must agree on when
    Instant now = market.serverTime();
    holding.add(quantity, now);
    Fill fill =
        new Fill(
            instrument,
            "T" + ++lastTradeId,
            holding.request.clientOrderId(),
            holding.exchangeOrderId,
            holding.request.side(),
            price,
            quantity,
            fee,
            received,
            now);
    ledger.record(fill);
    events.publish(new OrderEvent.Filled(fill, holding.snapshot()));
  }

  /** Locks what the order will spend; a market buy is reckoned at the trigger or last price. */
  private void lock(Holding holding) {
    NewOrder request = holding.request;
    BigDecimal perUnit = BigDecimal.ONE;
    if (request.side() == Side.BUY) {
      perUnit =
          request.price() != null
              ? request.price()
              : request.isConditional()
                  ? request.trigger().price()
                  : lastPrice(request).orElseThrow();
    }
    ledger.lock(holding.spends(), perUnit.multiply(holding.remaining()));
    holding.lockedPerUnit = perUnit;
  }

  private void release(Holding holding) {
    if (holding.lockedPerUnit != null) {
      ledger.release(holding.spends(), holding.lockedPerUnit.multiply(holding.remaining()));
      holding.lockedPerUnit = null;
    }
  }

  private void withdraw(Holding holding) {
    release(holding);
    holding.end(SpotOrderStatus.CANCELED, market.serverTime());
    events.publish(new OrderEvent.OrderUpdated(holding.snapshot()));
  }

  private Optional<BigDecimal> lastPrice(NewOrder request) {
    return market.lastPrice(request.instrument());
  }

  private boolean isCrossedNow(NewOrder request) {
    return lastPrice(request).map(price -> isCrossed(request, price)).orElse(false);
  }

  private static boolean isCrossed(NewOrder request, BigDecimal price) {
    if (request.price() == null) {
      return false;
    }
    int compared = price.compareTo(request.price());
    return request.side() == Side.BUY ? compared <= 0 : compared >= 0;
  }

  private Holding openHolding(Instrument instrument, ClientOrderId clientOrderId) {
    Holding holding = orders.get(clientOrderId);
    if (holding == null || !holding.isOpen() || !holding.request.instrument().equals(instrument)) {
      throw new UnknownOrderException("No open order " + clientOrderId + " of " + instrument);
    }
    return holding;
  }

  private List<Holding> openHoldings(Instrument instrument) {
    return new ArrayList<>(
        orders.values().stream()
            .filter(holding -> holding.isOpen() && holding.request.instrument().equals(instrument))
            .toList());
  }
}
