package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.gate.spot.FakeGate.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is particular to Gate. */
class GateSpotExchangeTest {

  private final FakeGate gate = new FakeGate(new BigDecimal("100"));
  private final GateSpotExchange exchange = gate.open();

  @AfterEach
  void close() {
    exchange.close();
    gate.close();
  }

  private static NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        BTC, Side.BUY, new BigDecimal(quantity), new BigDecimal(price), ClientOrderId.random());
  }

  private long calls(String call) {
    return gate.calls().stream().filter(call::equals).count();
  }

  @Test
  void aMarketBuyIsNotTurnedIntoAnAmountOfMoney() {
    NewOrder order = NewOrder.market(BTC, Side.BUY, BigDecimal.ONE, ClientOrderId.random());

    assertThrows(NotSupportedException.class, () -> exchange.orders().place(order));
    assertEquals(0, calls("POST /api/v4/spot/orders"));
  }

  @Test
  void aClosedOrderIsFoundByAProgramThatForgotGatesId() {
    NewOrder order = buy("1", "100");
    exchange.orders().place(order);

    try (GateSpotExchange restarted = gate.open()) {
      var found = restarted.orders().find(BTC, order.clientOrderId()).orElseThrow();

      assertEquals(SpotOrderStatus.FILLED, found.status());
      assertThrows(DuplicateOrderException.class, () -> restarted.orders().place(order));
    }
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    NewOrder order = buy("1", "90");
    gate.answerNextOrderWith(200, "<html>gateway</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void aRefusedSubscriptionReachesTheListener() {
    gate.refuseSubscription();
    List<Throwable> failures = new ArrayList<>();

    exchange
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {}

              @Override
              public void onFailure(Throwable failure) {
                failures.add(failure);
              }
            });

    assertInstanceOf(AuthenticationException.class, failures.getFirst());
  }

  @Test
  void pastTradesBeyondOneSpanAreAllRead() {
    for (int i = 0; i < 30; i++) {
      gate.market
          .orders()
          .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(90L * 24 * 3600));

    assertEquals(30, fills.size());
  }

  @Test
  void theRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }
}
