package com.meaivision.trading.simulator;

import static com.meaivision.trading.simulator.SimulatedMarkets.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** The failures a program has to survive, each of which can cost money. */
class SimulatedFailuresTest {

  private final SimulatedExchange exchange =
      SimulatedMarkets.funded(Capabilities.ALL, new BigDecimal("100"));
  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  private void listen(Consumer<OrderEvent> also) {
    exchange
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                events.add(event);
                also.accept(event);
              }

              @Override
              public void onFailure(Throwable failure) {
                failures.add(failure);
              }
            });
  }

  private static NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        BTC, Side.BUY, new BigDecimal(quantity), new BigDecimal(price), ClientOrderId.random());
  }

  private static BigDecimal number(String text) {
    return new BigDecimal(text);
  }

  private long filled() {
    return events.stream().filter(e -> e instanceof OrderEvent.Filled).count();
  }

  @Test
  void anOrderWithoutAnAnswerIsThereAndCannotBeDoubled() {
    NewOrder order = buy("1", "90");
    exchange.faults().loseNextAnswer();

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
    assertThrows(DuplicateOrderException.class, () -> exchange.orders().place(order));
  }

  @Test
  void theIdOfAFilledOrderBuysAgain() {
    NewOrder order = buy("1", "100");
    exchange.orders().place(order);

    exchange.orders().place(order);

    assertEquals(2, exchange.account().fills(BTC, Instant.EPOCH).size());
  }

  @Test
  void whatHappensWhileDisconnectedMustBeReadBack() {
    listen(event -> {});
    exchange.orders().place(buy("1", "90"));
    exchange.faults().disconnect();

    exchange.trade(BTC, number("90"), number("10"));
    exchange.faults().reconnect();

    assertEquals(0, filled());
    assertTrue(events.getLast() instanceof OrderEvent.Resynced);
    assertEquals(1, exchange.account().fills(BTC, Instant.EPOCH).size());
  }

  @Test
  void aRepeatedFillCarriesTheSameTradeId() {
    listen(event -> {});
    exchange.faults().repeatEvents();

    exchange.orders().place(buy("1", "100"));

    List<String> trades =
        events.stream()
            .filter(e -> e instanceof OrderEvent.Filled)
            .map(e -> ((OrderEvent.Filled) e).fill().tradeId())
            .toList();
    assertEquals(2, trades.size());
    assertEquals(1, trades.stream().distinct().count());
  }

  @Test
  void aSmallTradeFillsPartOfAnOrder() {
    NewOrder order = buy("1", "90");
    exchange.orders().place(order);

    exchange.trade(BTC, number("90"), number("0.4"));

    var now = exchange.orders().find(BTC, order.clientOrderId()).orElseThrow();
    assertEquals(SpotOrderStatus.PARTIALLY_FILLED, now.status());
    assertEquals(0, number("0.6").compareTo(now.remainingQuantity()));
  }

  @Test
  void theFeeInCoinsMakesTheBoughtQuantityUnsellable() {
    exchange.orders().place(buy("1", "100"));

    assertThrows(
        InsufficientBalanceException.class,
        () ->
            exchange
                .orders()
                .place(
                    NewOrder.limit(
                        BTC, Side.SELL, BigDecimal.ONE, number("110"), ClientOrderId.random())));
    assertEquals(0, number("0.999").compareTo(exchange.account().balance("BTC").free()));
  }

  @Test
  void aStopThatLocksNothingIsRejectedWhenTheMoneyIsGone() {
    SimulatedExchange free =
        SimulatedMarkets.funded(new Capabilities(true, true, false, false), number("100"));
    NewOrder later =
        NewOrder.market(BTC, Side.BUY, number("9"), ClientOrderId.random())
            .when(new Trigger(number("95"), Trigger.Direction.FALLS_TO));
    free.orders().place(later);
    free.orders().place(buy("9", "100"));

    free.trade(BTC, number("95"), BigDecimal.ONE);

    assertEquals(
        SpotOrderStatus.REJECTED,
        free.orders().find(BTC, later.clientOrderId()).orElseThrow().status());
  }

  @Test
  void aStopExecutesAtTheCrashPriceNotAtItsTrigger() {
    exchange.orders().place(buy("1", "100"));
    NewOrder stop =
        NewOrder.market(BTC, Side.SELL, number("0.999"), ClientOrderId.random())
            .when(new Trigger(number("85"), Trigger.Direction.FALLS_TO));
    exchange.orders().place(stop);

    exchange.trade(BTC, number("60"), BigDecimal.ONE);

    var fill = exchange.account().fills(BTC, Instant.EPOCH).getLast();
    assertEquals(0, number("60").compareTo(fill.price()));
  }

  @Test
  void afterAPartialTakeTheRestHasNoStop() {
    exchange.orders().place(buy("1", "100"));
    ProtectiveExit exit =
        new ProtectiveExit(
            BTC,
            number("0.999"),
            number("110"),
            number("85"),
            ClientOrderId.random(),
            ClientOrderId.random());
    exchange.protection().orElseThrow().place(exit);

    exchange.trade(BTC, number("110"), number("0.5"));

    assertEquals(
        List.of(exit.takeId()),
        exchange.orders().open(BTC).stream().map(o -> o.clientOrderId()).toList());
  }

  @Test
  void aListenerMayPlaceTheExitFromTheFill() {
    NewOrder exit =
        NewOrder.limit(BTC, Side.SELL, number("0.999"), number("110"), ClientOrderId.random());
    listen(
        event -> {
          if (event instanceof OrderEvent.Filled filled && filled.fill().side() == Side.BUY) {
            exchange.orders().place(exit);
          }
        });

    exchange.orders().place(buy("1", "100"));

    assertTrue(failures.isEmpty(), failures::toString);
    assertEquals(1, exchange.orders().open(BTC).size());
  }

  @Test
  void aListenerThatThrowsIsToldAndOthersAreNotStopped() {
    listen(
        event -> {
          throw new IllegalStateException("boom");
        });

    exchange.orders().place(buy("1", "90"));

    assertEquals(2, failures.size(), "told of the first event and of the order");
  }

  @Test
  void aConditionalBuyThePriceJumpedOverLeavesTheMoneyAsItWas() {
    NewOrder breakout =
        NewOrder.market(BTC, Side.BUY, number("9"), ClientOrderId.random())
            .when(new Trigger(number("105"), Trigger.Direction.RISES_TO));
    exchange.orders().place(breakout);

    exchange.trade(BTC, number("200"), BigDecimal.ONE);

    var money = exchange.account().balance("USDT");
    assertEquals(0, number("1000").compareTo(money.free()), "free " + money.free());
    assertEquals(0, money.locked().signum(), "locked " + money.locked());
  }

  @Test
  void theTakeAndTheStopNeedDifferentIds() {
    ClientOrderId same = ClientOrderId.random();

    assertThrows(
        IllegalArgumentException.class,
        () -> new ProtectiveExit(BTC, BigDecimal.ONE, number("110"), number("85"), same, same));
  }

  @Test
  void aFailingFailureHandlerNeitherFailsTheOrderNorSilencesOthers() {
    exchange
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                throw new IllegalStateException("first");
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException("second");
              }
            });
    listen(event -> {});

    exchange.orders().place(buy("1", "90"));
    exchange.orders().place(buy("1", "90"));

    assertEquals(3, events.size(), "the first event and both orders");
    assertEquals(2, exchange.orders().open(BTC).size());
  }
}
