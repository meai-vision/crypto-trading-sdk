package com.meaivision.trading.whitebit.spot;

import static com.meaivision.trading.whitebit.spot.FakeWhitebit.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.NewOrder;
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

/** What is particular to WhiteBIT. */
class WhitebitSpotExchangeTest {

  private final FakeWhitebit whitebit = new FakeWhitebit(new BigDecimal("100"));
  private final WhitebitSpotExchange exchange = whitebit.open();

  @AfterEach
  void close() {
    exchange.close();
    whitebit.close();
  }

  private static NewOrder market(Side side, String quantity) {
    return NewOrder.market(BTC, side, new BigDecimal(quantity), ClientOrderId.random());
  }

  private long calls(String call) {
    return whitebit.calls().stream().filter(call::equals).count();
  }

  @Test
  void aMarketBuyIsSizedInCoins() {
    var order = exchange.orders().place(market(Side.BUY, "0.5"));

    assertEquals(SpotOrderStatus.FILLED, order.status());
    assertEquals(0, new BigDecimal("0.5").compareTo(order.filledQuantity()));
    assertEquals(1, calls("POST /api/v4/order/stock_market"));
  }

  @Test
  void aTriggerAgainstTheSideIsNotSent() {
    NewOrder takeProfit =
        market(Side.SELL, "1").when(new Trigger(new BigDecimal("110"), Trigger.Direction.RISES_TO));

    assertThrows(NotSupportedException.class, () -> exchange.orders().place(takeProfit));
    assertEquals(0, calls("POST /api/v4/order/stop_market"));
  }

  @Test
  void aClosedOrderIsFoundBeforeTheHistoryShowsIt() {
    whitebit.letHistoryLag();
    NewOrder order = market(Side.BUY, "0.5");
    exchange.orders().place(order);

    var found = exchange.orders().find(BTC, order.clientOrderId()).orElseThrow();

    assertEquals(SpotOrderStatus.FILLED, found.status());
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    NewOrder order = market(Side.BUY, "0.5");
    whitebit.answerNextOrderWith(200, "<html>gateway</html>");

    // the clock is read first, so the order is the next write
    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));
  }

  @Test
  void aRefusedLoginReachesTheListener() {
    whitebit.refuseLogin();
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
      whitebit.market.orders().place(market(Side.BUY, "0.06"));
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
