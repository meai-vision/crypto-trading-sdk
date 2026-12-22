package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.bybit.spot.FakeBybit.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is particular to Bybit. */
class BybitSpotExchangeTest {

  private final FakeBybit bybit = new FakeBybit(new BigDecimal("100"));
  private final BybitSpotExchange exchange = bybit.open();

  @AfterEach
  void close() {
    exchange.close();
    bybit.close();
  }

  private static NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        BTC, Side.BUY, new BigDecimal(quantity), new BigDecimal(price), ClientOrderId.random());
  }

  private static NewOrder conditionalBuy(String trigger, Trigger.Direction direction) {
    return NewOrder.market(BTC, Side.BUY, BigDecimal.ONE, ClientOrderId.random())
        .when(new Trigger(new BigDecimal(trigger), direction));
  }

  private long creations() {
    return bybit.calls().stream().filter("POST /v5/order/create"::equals).count();
  }

  @Test
  void aTriggerThePriceHasPassedIsNeverSent() {
    NewOrder late = conditionalBuy("105", Trigger.Direction.FALLS_TO);

    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(late));
    assertEquals(0, creations());
  }

  @Test
  void aTriggerPassedWhileTheOrderWasPlacedIsCancelled() {
    NewOrder stop = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    bybit.moveBeforeNextOrder(new BigDecimal("85"));

    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(stop));

    assertTrue(exchange.orders().open(BTC).isEmpty());
  }

  @Test
  void aTriggerKeepsItsDirection() {
    NewOrder above = conditionalBuy("110", Trigger.Direction.RISES_TO);

    Order placed = exchange.orders().place(above);

    assertEquals(Trigger.Direction.RISES_TO, placed.trigger().direction());
    assertEquals(SpotOrderStatus.NEW, placed.status());
  }

  @Test
  void noPairOfTakeAndStopIsOffered() {
    assertTrue(exchange.protection().isEmpty());
    assertFalse(exchange.capabilities().oneCancelsOther());
  }

  @Test
  void anOrderNotListedYetIsReportedAsTaken() {
    bybit.hideOrders();

    Order placed = exchange.orders().place(buy("1", "90"));

    assertEquals(SpotOrderStatus.NEW, placed.status());
    assertEquals(1, creations(), "an order is never sent twice");
  }

  @Test
  void aServerTimeOutLeavesAnOrderToBeLookedUp() {
    NewOrder order = buy("1", "90");
    bybit.answerNextOrderWith(200, "{\"retCode\":10016,\"retMsg\":\"Server error.\"}");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    bybit.answerNextOrderWith(200, "<html>gateway</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(buy("1", "90")));
  }

  @Test
  void aRefusedLoginReachesTheListener() {
    bybit.refuseLogin();
    List<Throwable> failures = new ArrayList<>();
    List<OrderEvent> events = new ArrayList<>();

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

    assertInstanceOf(AuthenticationException.class, failures.getFirst());
    assertTrue(events.isEmpty());
  }

  @Test
  void pastTradesBeyondOnePageAndSpanAreAllRead() {
    BigDecimal quantity = new BigDecimal("0.06");
    for (int i = 0; i < 130; i++) {
      bybit.market.orders().place(NewOrder.market(BTC, Side.BUY, quantity, ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(30L * 24 * 3600));

    assertEquals(130, fills.size());
  }

  @Test
  void theTestnetRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }

  @Test
  void aSymbolBybitDoesNotListIsRefused() {
    assertThrows(
        OrderRejectedException.class,
        () -> exchange.instruments().rules(new Instrument("NOPE", "USDT")));
  }
}
