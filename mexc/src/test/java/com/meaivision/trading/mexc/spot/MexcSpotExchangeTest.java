package com.meaivision.trading.mexc.spot;

import static com.meaivision.trading.mexc.spot.FakeMexc.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is particular to MEXC. */
class MexcSpotExchangeTest {

  private final FakeMexc mexc = new FakeMexc(new BigDecimal("100"));
  private final MexcSpotExchange exchange = mexc.open();
  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  @AfterEach
  void close() {
    exchange.close();
    mexc.close();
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

  private long calls(String call) {
    return mexc.calls().stream().filter(call::equals).count();
  }

  @Test
  void aProgramAskingForPlayMoneyIsNeverGivenRealMoney() {
    assertThrows(
        NotSupportedException.class, () -> MexcSpotExchange.open(Environment.TEST, FakeMexc.KEYS));
  }

  @Test
  void theStreamIsOpenedWithAListenKey() {
    subscribe();

    assertEquals("listenKey=key1", mexc.streamKey());
    assertEquals(1, calls("POST /api/v3/userDataStream"));
  }

  @Test
  void anIdIsNotSentASecondTimeAfterItsOrderClosed() {
    NewOrder order = buy("1", "100");
    exchange.orders().place(order);

    assertThrows(DuplicateOrderException.class, () -> exchange.orders().place(order));
    assertEquals(1, calls("POST /api/v3/order"));
  }

  @Test
  void anOrderNotListedYetIsReportedAsTaken() {
    mexc.hideOrders();

    Order placed = exchange.orders().place(buy("1", "90"));

    assertEquals(SpotOrderStatus.NEW, placed.status());
    assertEquals(1, calls("POST /api/v3/order"), "an order is never sent twice");
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    NewOrder order = buy("1", "90");
    mexc.answerNextOrderWith(200, "<html>gateway</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void aSubscriptionMexcDidNotMakeReachesTheListener() {
    mexc.refuseSubscription();

    subscribe();

    assertInstanceOf(SpotException.class, failures.getFirst());
    assertTrue(events.isEmpty());
  }

  @Test
  void pastTradesBeyondOneAnswerAreAllRead() {
    // looking each of so many orders up by id would take the allowance of minutes
    mexc.nameTrades();
    mexc.market.deposit("USDT", new BigDecimal("10000"));
    for (int i = 0; i < 1100; i++) {
      mexc.market
          .orders()
          .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(3600));

    assertEquals(1100, fills.size());
  }

  @Test
  void theRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }
}
