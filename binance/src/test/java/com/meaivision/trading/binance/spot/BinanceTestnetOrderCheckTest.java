package com.meaivision.trading.binance.spot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.transport.http.JdkHttpTransport;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.http.WindowRateLimiter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Asks Binance's test network to validate the parameters the adapter sends for each kind of order,
 * through the endpoint that never passes an order to the market. Nothing is placed. A pair of
 * orders (take and stop together) has no such endpoint and is left to the round trip.
 */
@EnabledIfEnvironmentVariable(named = TestnetKeys.API_KEY, matches = ".+")
class BinanceTestnetOrderCheckTest {

  private static final String VALIDATE_ONLY = "/api/v3/order/test";
  private static final Instrument INSTRUMENT = new Instrument("BTC", "USDT");

  @Test
  void binanceAcceptsTheParametersOfEveryKindOfOrder() throws IOException, InterruptedException {
    BinanceEndpoints endpoints = BinanceEndpoints.of(Environment.TEST);
    ServerClock clock = new ServerClock();
    HttpTransport transport =
        JdkHttpTransport.to(
                endpoints.rest(),
                new WindowRateLimiter(1000, Duration.ofMinutes(1)),
                new BinanceErrorMapper(() -> {}))
            .signer(new BinanceSigner(TestnetKeys.read()), clock)
            .build();
    BinanceInstruments instruments =
        new BinanceInstruments(new BinanceApi(transport), Clock.systemUTC());
    clock.sync(instruments::serverTime);
    InstrumentRules rules = instruments.rules(INSTRUMENT);
    BigDecimal price = BinanceTestnetTest.lastPrice();
    BigDecimal below = rules.roundPrice(price.multiply(new BigDecimal("0.9")), RoundingMode.DOWN);
    BigDecimal above = rules.roundPrice(price.multiply(new BigDecimal("1.1")), RoundingMode.UP);
    BigDecimal quantity = rules.minSellableQuantity(below).multiply(BigDecimal.valueOf(2));

    // without this, an endpoint that accepted anything would look like a pass
    NewOrder tooSmall = limit(Side.BUY, new BigDecimal("0.00001"), below);
    assertThrows(OrderRejectedException.class, () -> validate(transport, tooSmall));

    List<String> refused = new ArrayList<>();
    for (NewOrder order : everyKind(quantity, below, above)) {
      String kind = BinanceOrderMapper.parameters(order).get("type");
      try {
        validate(transport, order);
        System.out.println("accepted: " + order.side() + " " + kind);
      } catch (SpotException e) {
        refused.add(order.side() + " " + kind + ": " + e.getMessage());
      }
    }
    assertEquals(List.of(), refused);
  }

  private static void validate(HttpTransport transport, NewOrder order) {
    transport.send(
        ApiRequest.signed(
            ApiRequest.Method.POST, VALIDATE_ONLY, BinanceOrderMapper.parameters(order), 1));
  }

  private static List<NewOrder> everyKind(BigDecimal quantity, BigDecimal below, BigDecimal above) {
    Trigger risen = new Trigger(above, Trigger.Direction.RISES_TO);
    Trigger fallen = new Trigger(below, Trigger.Direction.FALLS_TO);
    List<NewOrder> orders = new ArrayList<>();
    orders.add(market(Side.BUY, quantity));
    orders.add(market(Side.SELL, quantity));
    orders.add(limit(Side.BUY, quantity, below));
    orders.add(limit(Side.SELL, quantity, above));
    for (Side side : Side.values()) {
      orders.add(market(side, quantity).when(risen));
      orders.add(market(side, quantity).when(fallen));
      orders.add(limit(side, quantity, above).when(risen));
      orders.add(limit(side, quantity, below).when(fallen));
    }
    return orders;
  }

  private static NewOrder market(Side side, BigDecimal quantity) {
    return NewOrder.market(INSTRUMENT, side, quantity, ClientOrderId.random());
  }

  private static NewOrder limit(Side side, BigDecimal quantity, BigDecimal price) {
    return NewOrder.limit(INSTRUMENT, side, quantity, price, ClientOrderId.random());
  }
}
