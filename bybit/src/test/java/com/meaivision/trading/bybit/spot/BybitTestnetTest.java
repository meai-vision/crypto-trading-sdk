package com.meaivision.trading.bybit.spot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.OrderEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Bybit's test network, with its play money. It runs only when the keys of a test account are in
 * the environment. It cannot reach the real market.
 */
@EnabledIfEnvironmentVariable(named = "BYBIT_TESTNET_API_KEY", matches = ".+")
class BybitTestnetTest {

  private static final Instrument INSTRUMENT = new Instrument("BTC", "USDT");

  private static BybitSpotExchange open() {
    ApiCredentials keys =
        new ApiCredentials(
            System.getenv("BYBIT_TESTNET_API_KEY"),
            System.getenv("BYBIT_TESTNET_SECRET_KEY"),
            null);
    return BybitSpotExchange.open(Environment.TEST, keys);
  }

  /** Signed reads and the event stream; places nothing. */
  @Test
  void theAccountAndItsEventsCanBeRead() throws InterruptedException {
    try (BybitSpotExchange exchange = open()) {
      System.out.println(exchange.account().balance(INSTRUMENT.quote()));
      System.out.println(exchange.account().balance(INSTRUMENT.base()));
      Instant dayAgo = exchange.instruments().serverTime().minus(Duration.ofDays(1));
      System.out.println(
          "fills in the last day: " + exchange.account().fills(INSTRUMENT, dayAgo).size());
      System.out.println("open orders: " + exchange.orders().open(INSTRUMENT).size());
      CountDownLatch live = new CountDownLatch(1);
      exchange
          .events()
          .subscribe(
              new OrderEventListener() {
                @Override
                public void onEvent(OrderEvent event) {
                  if (event instanceof OrderEvent.Resynced) {
                    live.countDown();
                  }
                }

                @Override
                public void onFailure(Throwable failure) {
                  System.out.println("event stream failure: " + failure);
                }
              });
      assertTrue(live.await(15, TimeUnit.SECONDS), "the event stream was not confirmed");
    }
  }

  /** Places orders, so keys alone do not start it. */
  @Test
  @EnabledIfEnvironmentVariable(named = "BYBIT_TESTNET_ORDERS", matches = "true")
  void aRoundTripOnTheTestNetwork() {
    try (BybitSpotExchange exchange = open()) {
      var price = ((BybitInstruments) exchange.instruments()).lastPrice(INSTRUMENT);
      new SpotRoundTrip(exchange, INSTRUMENT, System.out::println).run(price);
    }
  }
}
