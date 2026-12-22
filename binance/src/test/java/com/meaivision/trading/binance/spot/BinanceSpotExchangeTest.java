package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.binance.spot.FakeBinance.BTC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is particular to Binance. */
class BinanceSpotExchangeTest {

  private final FakeBinance binance = new FakeBinance(new BigDecimal("100"));
  private final BinanceSpotExchange exchange = binance.open();
  private final List<OrderEvent> events = new ArrayList<>();
  private final List<Throwable> failures = new ArrayList<>();

  @AfterEach
  void close() {
    exchange.close();
    binance.close();
  }

  private void listen() {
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

  @Test
  void theSignatureIsTheOneOfBinancesDocumentedExample() {
    BinanceSigner documented =
        new BinanceSigner(
            new com.meaivision.trading.base.spot.model.ApiCredentials(
                "unused",
                "NhqPtmdSJYdKjVHjA7PZj4Mge3R5YNiP1e3UZjInClVN65XAbvqqM6A7H5fATj0j",
                null));

    String signature =
        documented.hmac(
            "symbol=LTCBTC&side=BUY&type=LIMIT&timeInForce=GTC&quantity=1&price=0.1"
                + "&recvWindow=5000&timestamp=1499827319559");

    assertEquals("c8db56825ae71d6d79447849e617115f4a920fa2acdcab2b053c4b2838bd6b71", signature);
  }

  /** A wrong name here turns a buy on a fall into a buy on a rise, or a stop into a take. */
  @Test
  void aTriggerIsNamedByItsDirectionAndSide() {
    assertNamed("STOP_LOSS", Side.BUY, Trigger.Direction.RISES_TO);
    assertNamed("STOP_LOSS", Side.SELL, Trigger.Direction.FALLS_TO);
    assertNamed("TAKE_PROFIT", Side.BUY, Trigger.Direction.FALLS_TO);
    assertNamed("TAKE_PROFIT", Side.SELL, Trigger.Direction.RISES_TO);
  }

  private static void assertNamed(String type, Side side, Trigger.Direction direction) {
    NewOrder order =
        NewOrder.market(BTC, side, BigDecimal.ONE, ClientOrderId.random())
            .when(new Trigger(new BigDecimal("95"), direction));

    assertEquals(type, BinanceOrderMapper.parameters(order).get("type"));
    assertEquals(
        direction, BinanceOrderMapper.trigger(type, side, new BigDecimal("95")).direction());
  }

  @Test
  void numbersAreSentWithoutExponents() {
    NewOrder order = buy("0.00000010", "90");

    assertEquals("0.00000010", BinanceOrderMapper.parameters(order).get("quantity"));
  }

  @Test
  void aCancellationIsReportedUnderTheOrdersOwnId() {
    listen();
    NewOrder order = buy("1", "90");
    exchange.orders().place(order);

    exchange.orders().cancel(BTC, order.clientOrderId());

    OrderEvent.OrderUpdated last = (OrderEvent.OrderUpdated) events.getLast();
    assertEquals(order.clientOrderId(), last.order().clientOrderId());
    assertEquals(SpotOrderStatus.CANCELED, last.order().status());
  }

  @Test
  void cancellingHalfOfAPairReturnsThatOrderAndWithdrawsTheOther() {
    exchange
        .orders()
        .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("1"), ClientOrderId.random()));
    ProtectiveExit exit =
        new ProtectiveExit(
            BTC,
            new BigDecimal("0.5"),
            new BigDecimal("120"),
            new BigDecimal("80"),
            ClientOrderId.random(),
            ClientOrderId.random());
    exchange.protection().orElseThrow().place(exit);

    Order canceled = exchange.orders().cancel(BTC, exit.takeId());

    assertEquals(exit.takeId(), canceled.clientOrderId());
    assertEquals(SpotOrderStatus.CANCELED, canceled.status());
    assertFalse(exchange.orders().find(BTC, exit.stopId()).orElseThrow().status().isOpen());
  }

  @Test
  void aBackendTimeoutLeavesAnOrderToBeLookedUp() {
    NewOrder order = buy("1", "90");
    binance.answerNextOrderWith(400, "{\"code\":-1007,\"msg\":\"Timeout waiting for response\"}");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(order));

    assertTrue(exchange.orders().find(BTC, order.clientOrderId()).isPresent());
  }

  @Test
  void anUnreadableAnswerToAnOrderIsAnUnknownOutcome() {
    binance.answerNextOrderWith(200, "<html>maintenance</html>");

    assertThrows(OutcomeUnknownException.class, () -> exchange.orders().place(buy("1", "90")));
  }

  @Test
  void aRefusedTimeStampSetsTheClockAgain() {
    binance.answerNextOrderWith(400, "{\"code\":-1021,\"msg\":\"Timestamp outside recvWindow\"}");

    assertThrows(ExchangeUnavailableException.class, () -> exchange.orders().place(buy("1", "90")));

    assertEquals("GET /api/v3/time", binance.calls().getLast());
  }

  @Test
  void aRefusedSubscriptionReachesTheListener() {
    binance.refuseSubscriptions();

    listen();

    assertTrue(failures.getFirst() instanceof AuthenticationException, failures::toString);
    assertTrue(events.isEmpty(), events::toString);
  }

  @Test
  void anEventThatCannotBeReadReachesTheListener() {
    listen();

    binance.sendRaw("{\"event\":{\"e\":\"executionReport\",\"s\":\"BTCUSDT\"}}");

    assertEquals(1, failures.size(), failures::toString);
  }

  @Test
  void theTestnetRoundTripWorks() {
    List<String> report = new ArrayList<>();

    new SpotRoundTrip(exchange, BTC, report::add).run(new BigDecimal("100"));

    assertTrue(report.getLast().startsWith("done"), report::toString);
  }

  @Test
  void aSymbolBinanceDoesNotListIsRefused() {
    assertThrows(
        OrderRejectedException.class,
        () -> exchange.instruments().rules(new Instrument("NOPE", "USDT")));
  }

  @Test
  void theRulesAreReadFromTheFilters() {
    var rules = exchange.instruments().rules(BTC);

    assertEquals(new BigDecimal("0.01"), rules.priceTick());
    assertEquals(new BigDecimal("0.001"), rules.quantityStep());
    assertEquals(0, new BigDecimal("5").compareTo(rules.minNotional()));
  }

  @Test
  void pastTradesBeyondOnePageComeWithTheirOrdersIds() {
    binance.market.deposit("USDT", new BigDecimal("10000"));
    ClientOrderId first = ClientOrderId.random();
    for (int i = 0; i < 1001; i++) {
      ClientOrderId id = i == 0 ? first : ClientOrderId.random();
      binance.market.orders().place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.05"), id));
    }

    var fills = exchange.account().fills(BTC, Instant.EPOCH);

    assertEquals(1001, fills.size());
    assertEquals(first, fills.getFirst().clientOrderId());
    assertEquals(1001, fills.stream().map(f -> f.tradeId()).distinct().count());
    assertEquals(0, calls("GET /api/v3/order"), "one call for each order would hit the limit");
    assertEquals(2, calls("GET /api/v3/allOrders"));
  }

  private long calls(String call) {
    return binance.calls().stream().filter(call::equals).count();
  }
}
