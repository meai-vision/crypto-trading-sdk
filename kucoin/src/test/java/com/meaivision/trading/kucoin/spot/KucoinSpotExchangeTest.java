package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.kucoin.spot.FakeKucoin.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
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

/** What is particular to KuCoin. */
class KucoinSpotExchangeTest {

  private final FakeKucoin kucoin = new FakeKucoin(new BigDecimal("100"));
  private final KucoinSpotExchange exchange = kucoin.open();
  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  @AfterEach
  void close() {
    exchange.close();
    kucoin.close();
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
    return kucoin.calls().stream().filter(call::equals).count();
  }

  @Test
  void aProgramAskingForPlayMoneyIsNeverGivenRealMoney() {
    ApiCredentials keys = FakeKucoin.KEYS;

    assertThrows(
        NotSupportedException.class, () -> KucoinSpotExchange.open(Environment.TEST, keys));
  }

  @Test
  void theStreamAsksForItsAddress() {
    subscribe();

    assertEquals(1, kucoin.streamAddressesGiven());
  }

  @Test
  void anOrderNotListedYetIsReportedAsTaken() {
    kucoin.hideOrders();

    Order placed = exchange.orders().place(buy("1", "90"));

    assertEquals(SpotOrderStatus.NEW, placed.status());
    assertEquals(1, calls("POST /api/v1/hf/orders"), "an order is never sent twice");
  }

  @Test
  void aBusyExchangeLeavesAnOrderToBeLookedUp() {
    NewOrder order = buy("1", "90");
    kucoin.answerNextOrderWith(200, "{\"code\":\"230005\",\"msg\":\"system busy\"}");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    kucoin.answerNextOrderWith(200, "<html>gateway</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(buy("1", "90")));
  }

  @Test
  void aTradeTheListDoesNotHaveYetIsSaidToBeMissing() {
    subscribe();
    kucoin.hideTrades();

    exchange.orders().place(buy("1", "100"));

    assertTrue(events.stream().noneMatch(event -> event instanceof OrderEvent.Filled));
    assertEquals(1, failures.size(), failures::toString);
  }

  @Test
  void aRefusedSubscriptionReachesTheListener() {
    kucoin.refuseSubscription();

    subscribe();

    assertInstanceOf(AuthenticationException.class, failures.getFirst());
    assertTrue(events.isEmpty());
  }

  @Test
  void pastTradesBeyondOnePageAndSpanAreAllReadWithTheirNames() {
    ClientOrderId first = ClientOrderId.random();
    exchange.orders().place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), first));
    for (int i = 1; i < 130; i++) {
      exchange
          .orders()
          .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(30L * 24 * 3600));

    assertEquals(130, fills.size());
    assertEquals(first, fills.getFirst().clientOrderId());
  }

  @Test
  void theRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }

  @Test
  void aSymbolKucoinDoesNotListIsRefused() {
    assertThrows(
        OrderRejectedException.class,
        () -> exchange.instruments().rules(new Instrument("NOPE", "USDT")));
  }
}
