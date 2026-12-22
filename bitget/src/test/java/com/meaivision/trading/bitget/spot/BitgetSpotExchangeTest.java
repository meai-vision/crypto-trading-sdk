package com.meaivision.trading.bitget.spot;

import static com.meaivision.trading.bitget.spot.FakeBitget.BTC;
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

/** What is particular to Bitget. */
class BitgetSpotExchangeTest {

  private final FakeBitget bitget = new FakeBitget(new BigDecimal("100"));
  private final BitgetSpotExchange exchange = bitget.open();

  @AfterEach
  void close() {
    exchange.close();
    bitget.close();
  }

  private static NewOrder buy(String quantity, String price) {
    return NewOrder.limit(
        BTC, Side.BUY, new BigDecimal(quantity), new BigDecimal(price), ClientOrderId.random());
  }

  private long calls(String call) {
    return bitget.calls().stream().filter(call::equals).count();
  }

  @Test
  void aProgramAskingForPlayMoneyIsNeverGivenRealMoney() {
    assertThrows(
        NotSupportedException.class,
        () -> BitgetSpotExchange.open(Environment.TEST, FakeBitget.KEYS));
  }

  @Test
  void aMarketBuyIsNotTurnedIntoAnAmountOfMoney() {
    NewOrder order = NewOrder.market(BTC, Side.BUY, BigDecimal.ONE, ClientOrderId.random());

    assertThrows(NotSupportedException.class, () -> exchange.orders().place(order));
    assertEquals(0, calls("POST /api/v2/spot/trade/place-order"));
  }

  @Test
  void anIdIsNotSentASecondTimeAfterItsOrderClosed() {
    NewOrder order = buy("1", "100");
    exchange.orders().place(order);

    assertThrows(DuplicateOrderException.class, () -> exchange.orders().place(order));
    assertEquals(1, calls("POST /api/v2/spot/trade/place-order"));
  }

  @Test
  void anOrderNotListedYetIsReportedAsTaken() {
    bitget.hideOrders();

    Order placed = exchange.orders().place(buy("1", "90"));

    assertEquals(SpotOrderStatus.NEW, placed.status());
  }

  @Test
  void aTimeOutLeavesAnOrderToBeLookedUp() {
    NewOrder order = buy("1", "90");
    bitget.answerNextOrderWith(200, "{\"code\":\"40010\",\"msg\":\"Request timed out\"}");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void aRefusedLoginReachesTheListener() {
    bitget.refuseLogin();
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
  void pastTradesBeyondOnePageAreAllRead() {
    bitget.market.deposit("USDT", new BigDecimal("1000"));
    for (int i = 0; i < 130; i++) {
      bitget
          .market
          .orders()
          .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.06"), ClientOrderId.random()));
    }

    var fills = exchange.account().fills(BTC, Instant.now().minusSeconds(3600));

    assertEquals(130, fills.size());
  }

  @Test
  void theRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }
}
