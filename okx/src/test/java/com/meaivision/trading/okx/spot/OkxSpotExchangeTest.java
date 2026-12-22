package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.okx.spot.FakeOkx.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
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

/** What is particular to OKX. */
class OkxSpotExchangeTest {

  private final FakeOkx okx = new FakeOkx(new BigDecimal("100"));
  private final OkxSpotExchange exchange = okx.open();
  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  @AfterEach
  void close() {
    exchange.close();
    okx.close();
  }

  private void subscribe() {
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

  private static NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        BTC, Side.BUY, new BigDecimal(quantity), new BigDecimal(price), ClientOrderId.random());
  }

  private static NewOrder conditionalBuy(String trigger, Trigger.Direction direction) {
    return NewOrder.market(BTC, Side.BUY, BigDecimal.ONE, ClientOrderId.random())
        .when(new Trigger(new BigDecimal(trigger), direction));
  }

  private long calls(String call) {
    return okx.calls().stream().filter(call::equals).count();
  }

  @Test
  void aTriggerThePriceHasPassedIsNeverSent() {
    NewOrder late = conditionalBuy("105", Trigger.Direction.FALLS_TO);

    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(late));
    assertEquals(0, calls("POST /api/v5/trade/order-algo"));
  }

  @Test
  void aTriggerPassedWhileTheOrderWasPlacedIsCancelled() {
    NewOrder stop = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    okx.moveBeforeNextOrder(new BigDecimal("85"));

    assertThrows(OrderRejectedException.class, () -> exchange.orders().place(stop));

    assertTrue(exchange.orders().open(BTC).isEmpty());
  }

  @Test
  void aPassedOrderThatCannotBeWithdrawnIsAnUnknownOutcome() {
    NewOrder stop = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    okx.moveBeforeNextOrder(new BigDecimal("85"));
    okx.refuseAlgoCancel();

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(stop));
  }

  @Test
  void aFiredOrderKeepsTheCallersName() {
    subscribe();
    NewOrder stop = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    exchange.orders().place(stop);

    okx.move(new BigDecimal("89"));

    Order fired = exchange.orders().find(BTC, stop.clientOrderId()).orElseThrow();
    assertEquals(SpotOrderStatus.FILLED, fired.status());
    assertEquals(stop.clientOrderId(), fired.clientOrderId());
    var filled = (OrderEvent.Filled) events.getLast();
    assertEquals(stop.clientOrderId(), filled.fill().clientOrderId());
    assertEquals(
        filled.fill(), exchange.account().fills(BTC, Instant.EPOCH).getFirst(), "read by REST");
  }

  @Test
  void aWaitingOrderIsListedAndCancelledAsOne() {
    NewOrder waiting = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    exchange.orders().place(waiting);

    assertEquals(waiting.trigger(), exchange.orders().open(BTC).getFirst().trigger());
    Order cancelled = exchange.orders().cancel(BTC, waiting.clientOrderId());

    assertEquals(SpotOrderStatus.CANCELED, cancelled.status());
    assertEquals(1, calls("POST /api/v5/trade/cancel-algos"));
    assertEquals(0, calls("POST /api/v5/trade/cancel-order"));
  }

  @Test
  void anOrderThatCouldNotBeCarriedOutShowsAsRejected() {
    NewOrder stop = conditionalBuy("90", Trigger.Direction.FALLS_TO);
    exchange.orders().place(stop);

    okx.fail(stop.clientOrderId());

    assertEquals(
        SpotOrderStatus.REJECTED,
        exchange.orders().find(BTC, stop.clientOrderId()).orElseThrow().status());
  }

  @Test
  void anOrderNotListedYetIsReportedAsTaken() {
    okx.hideOrders();

    Order placed = exchange.orders().place(buy("1", "90"));

    assertEquals(SpotOrderStatus.NEW, placed.status());
    assertEquals(1, calls("POST /api/v5/trade/order"), "an order is never sent twice");
  }

  @Test
  void aTimeOutLeavesAnOrderToBeLookedUp() {
    NewOrder order = buy("1", "90");
    okx.answerNextOrderWith(200, "{\"code\":\"50004\",\"msg\":\"timeout\",\"data\":[]}");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    okx.answerNextOrderWith(200, "<html>gateway</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(buy("1", "90")));
  }

  @Test
  void aRefusalWithAnHttpStatusIsReadFromItsBody() {
    okx.answerNextOrderWith(400, "{\"code\":\"50061\",\"msg\":\"too many orders\",\"data\":[]}");

    assertThrows(RateLimitedException.class, () -> exchange.orders().place(buy("1", "90")));
  }

  @Test
  void aRefusedLoginReachesTheListener() {
    okx.refuseLogin();

    subscribe();

    assertInstanceOf(AuthenticationException.class, failures.getFirst());
    assertTrue(events.isEmpty());
  }

  @Test
  void theAnswerToAPingIsNotReadAsData() {
    subscribe();

    okx.push("pong");

    assertTrue(failures.isEmpty(), failures::toString);
  }

  @Test
  void pastTradesBeyondOnePageAreAllRead() {
    for (int i = 0; i < 130; i++) {
      okx.market
          .orders()
          .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(3600));

    assertEquals(130, fills.size());
  }

  @Test
  void theDemoRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }

  @Test
  void aSymbolOkxDoesNotListIsRefused() {
    assertThrows(
        OrderRejectedException.class,
        () -> exchange.instruments().rules(new Instrument("NOPE", "USDT")));
  }
}
