package com.meaivision.trading.base.spot.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What every implementation of {@link SpotExchange} must do. An implementation extends this and
 * provides an account with 1000 of the quote asset, none of the base asset, an instrument with a
 * price tick of 0.01, a quantity step of 0.001 and a smallest order value of 5, and a way to make
 * the market trade.
 */
public abstract class SpotExchangeContract {

  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();
  private SpotExchange exchange;
  private Instrument instrument;

  /** A fresh account for one test, its market at {@code price}. */
  protected abstract SpotExchange exchangeAt(BigDecimal price);

  protected abstract Instrument instrument();

  /** A trade of the market big enough to fill whatever it reaches. */
  protected abstract void move(BigDecimal price);

  @BeforeEach
  void open() {
    exchange = exchangeAt(number("100"));
    instrument = instrument();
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
  }

  @AfterEach
  void close() throws Exception {
    exchange.close();
  }

  /** False where a trigger only works as a stop: a sale on a fall, a purchase on a rise. */
  protected boolean triggersAgainstTheSide() {
    return true;
  }

  protected static BigDecimal number(String text) {
    return new BigDecimal(text);
  }

  private static void assertNumber(String expected, BigDecimal actual) {
    assertEquals(
        0, number(expected).compareTo(actual), () -> "expected " + expected + ", " + actual);
  }

  private NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        instrument, Side.BUY, number(quantity), number(price), ClientOrderId.random());
  }

  private NewOrder sell(String quantity, String price) {
    return NewOrder.limit(
        instrument, Side.SELL, number(quantity), number(price), ClientOrderId.random());
  }

  private BigDecimal free(String asset) {
    return exchange.account().balance(asset).free();
  }

  private BigDecimal held() {
    return free(instrument.base());
  }

  private List<Fill> reported() {
    return events.stream()
        .filter(event -> event instanceof OrderEvent.Filled)
        .map(event -> ((OrderEvent.Filled) event).fill())
        .toList();
  }

  private Order now(NewOrder order) {
    return exchange.orders().find(instrument, order.clientOrderId()).orElseThrow();
  }

  /** Buys one unit at once and returns how much of it the account can sell. */
  private BigDecimal holdOne() {
    exchange.orders().place(buy("1", "100"));
    BigDecimal step = exchange.instruments().rules(instrument).quantityStep();
    return exchange.instruments().rules(instrument).roundQuantityDown(held()).max(step);
  }

  @Test
  void aWaitingBuyLocksItsMoneyAndACancelGivesItBack() {
    NewOrder order = buy("1", "90");

    exchange.orders().place(order);
    assertNumber("910", free(instrument.quote()));
    exchange.orders().cancel(instrument, order.clientOrderId());

    assertNumber("1000", free(instrument.quote()));
    assertEquals(SpotOrderStatus.CANCELED, now(order).status());
  }

  @Test
  void aFillIsReportedWithItsFeeAndTheCoinsArrive() {
    exchange.orders().place(buy("1", "90"));

    move(number("90"));

    assertEquals(1, reported().size(), () -> "events " + events);
    Fill fill = reported().getFirst();
    assertNumber("90", fill.price());
    assertNumber(fill.netQuantity().toPlainString(), held());
    assertEquals(fill, exchange.account().fills(instrument, Instant.EPOCH).getFirst());
    assertTrue(failures.isEmpty(), failures::toString);
  }

  @Test
  void aSubscriberIsToldWhenEventsFlow() {
    assertTrue(events.contains(new OrderEvent.Resynced()), () -> "events " + events);
  }

  @Test
  void openOrdersAreThoseThatStillWait() {
    NewOrder waiting = buy("1", "90");
    NewOrder filled = buy("1", "100");

    exchange.orders().place(waiting);
    exchange.orders().place(filled);

    assertEquals(
        List.of(waiting.clientOrderId()),
        exchange.orders().open(instrument).stream().map(Order::clientOrderId).toList());
    assertEquals(SpotOrderStatus.FILLED, now(filled).status());
  }

  @Test
  void theWholeAccountListsOnlyWhatIsHeld() {
    assertEquals(List.of(instrument.quote()), assetsHeld());

    holdOne();

    assertEquals(Set.of(instrument.base(), instrument.quote()), Set.copyOf(assetsHeld()));
    for (Balance listed : exchange.account().balances()) {
      Balance asked = exchange.account().balance(listed.asset());
      assertNumber(asked.free().toPlainString(), listed.free());
      assertNumber(asked.locked().toPlainString(), listed.locked());
    }
  }

  private List<String> assetsHeld() {
    return exchange.account().balances().stream().map(Balance::asset).toList();
  }

  @Test
  void theOpenOrdersOfTheWholeAccountAreThoseThatStillWait() {
    NewOrder waiting = buy("1", "90");
    NewOrder filled = buy("1", "100");
    exchange.orders().place(waiting);
    exchange.orders().place(filled);

    List<Order> open = exchange.orders().open();

    assertEquals(
        List.of(waiting.clientOrderId()), open.stream().map(Order::clientOrderId).toList());
    assertEquals(instrument, open.getFirst().instrument());
  }

  @Test
  void aWaitingStopIsAmongTheOpenOrdersOfTheAccount() {
    assumeTrue(exchange.capabilities().conditionalMarket());
    NewOrder stop =
        NewOrder.market(instrument, Side.SELL, holdOne(), ClientOrderId.random())
            .when(new Trigger(number("85"), Trigger.Direction.FALLS_TO));
    exchange.orders().place(stop);

    assertEquals(
        List.of(stop.clientOrderId()),
        exchange.orders().open().stream().map(Order::clientOrderId).toList());
  }

  @Test
  void theSameIdIsNotAcceptedTwice() {
    NewOrder order = buy("1", "90");
    exchange.orders().place(order);

    assertThrows(DuplicateOrderException.class, () -> exchange.orders().place(order));
    assertEquals(1, exchange.orders().open(instrument).size());
  }

  @Test
  void moreThanTheAccountHasIsRefused() {
    assertThrows(
        InsufficientBalanceException.class, () -> exchange.orders().place(buy("20", "90")));
    assertThrows(
        InsufficientBalanceException.class, () -> exchange.orders().place(sell("1", "110")));
  }

  @Test
  void anOrderUnderTheSmallestValueIsRefused() {
    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(buy("0.05", "90")));
  }

  @Test
  void anOrderOffTheTickIsRefused() {
    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(buy("1", "90.001")));
  }

  @Test
  void aBuySmallerThanTheSmallestSellCannotBeSold() {
    var rules = exchange.instruments().rules(instrument);
    BigDecimal stop = number("85");

    assertTrue(rules.minSellableQuantity(stop).multiply(stop).compareTo(rules.minNotional()) >= 0);
  }

  @Test
  void anOrderThatIsNotOpenCannotBeCancelled() {
    assertThrows(
        UnknownOrderException.class,
        () -> exchange.orders().cancel(instrument, ClientOrderId.random()));
  }

  @Test
  void aConditionalBuyWaitsForThePriceToFall() {
    assumeTrue(exchange.capabilities().conditionalMarket() && triggersAgainstTheSide());
    NewOrder order =
        NewOrder.market(instrument, Side.BUY, number("1"), ClientOrderId.random())
            .when(new Trigger(number("95"), Trigger.Direction.FALLS_TO));
    exchange.orders().place(order);
    move(number("96"));
    assertTrue(reported().isEmpty());

    move(number("95"));

    assertEquals(SpotOrderStatus.FILLED, now(order).status());
  }

  @Test
  void aStopSellsWhenThePriceFalls() {
    assumeTrue(exchange.capabilities().conditionalMarket());
    BigDecimal quantity = holdOne();
    NewOrder stop =
        NewOrder.market(instrument, Side.SELL, quantity, ClientOrderId.random())
            .when(new Trigger(number("85"), Trigger.Direction.FALLS_TO));
    exchange.orders().place(stop);

    move(number("84"));

    assertEquals(SpotOrderStatus.FILLED, now(stop).status());
  }

  @Test
  void aTriggerThatIsNotOfferedIsRefused() {
    assumeTrue(!exchange.capabilities().conditionalMarket());
    NewOrder order =
        NewOrder.market(instrument, Side.BUY, number("1"), ClientOrderId.random())
            .when(new Trigger(number("95"), Trigger.Direction.FALLS_TO));

    assertThrows(NotSupportedException.class, () -> exchange.orders().place(order));
  }

  private ProtectiveExit exitOf(BigDecimal quantity) {
    return new ProtectiveExit(
        instrument,
        quantity,
        number("110"),
        number("85"),
        ClientOrderId.random(),
        ClientOrderId.random());
  }

  private SpotOrderStatus statusOf(ClientOrderId id) {
    return exchange.orders().find(instrument, id).orElseThrow().status();
  }

  private ProtectiveOrders protection() {
    assumeTrue(exchange.protection().isPresent());
    return exchange.protection().orElseThrow();
  }

  @Test
  void theTakeWithdrawsTheStop() {
    ProtectiveOrders protection = protection();
    ProtectiveExit exit = exitOf(holdOne());
    protection.place(exit);

    move(number("110"));

    assertEquals(SpotOrderStatus.FILLED, statusOf(exit.takeId()));
    assertFalse(statusOf(exit.stopId()).isOpen());
  }

  @Test
  void theStopWithdrawsTheTake() {
    ProtectiveOrders protection = protection();
    ProtectiveExit exit = exitOf(holdOne());
    protection.place(exit);

    move(number("80"));

    assertEquals(SpotOrderStatus.FILLED, statusOf(exit.stopId()));
    assertFalse(statusOf(exit.takeId()).isOpen());
  }

  @Test
  void cancellingThePairFreesTheCoins() {
    ProtectiveOrders protection = protection();
    BigDecimal quantity = holdOne();
    ProtectiveExit exit = exitOf(quantity);
    protection.place(exit);
    assertFalse(held().compareTo(quantity) >= 0);

    protection.cancelPair(instrument, exit.stopId());

    assertTrue(held().compareTo(quantity) >= 0);
    assertTrue(exchange.orders().open(instrument).isEmpty());
  }
}
