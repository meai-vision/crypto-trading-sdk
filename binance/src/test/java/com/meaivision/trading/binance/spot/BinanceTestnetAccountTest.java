package com.meaivision.trading.binance.spot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.OrderEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Signed calls on Binance's test network that change nothing: it shows whether the keys and the
 * signature are accepted and whether the account and its event stream can be read. It runs only
 * when the keys of a test account are in the environment.
 */
@EnabledIfEnvironmentVariable(named = TestnetKeys.API_KEY, matches = ".+")
class BinanceTestnetAccountTest {

  private static final Instrument INSTRUMENT = new Instrument("BTC", "USDT");
  private static final Duration PATIENCE = Duration.ofSeconds(15);

  @Test
  void theAccountAndItsEventsCanBeRead() throws InterruptedException {
    try (BinanceSpotExchange exchange =
        BinanceSpotExchange.open(Environment.TEST, TestnetKeys.read())) {
      SpotAccount account = exchange.account();
      System.out.println(account.balance(INSTRUMENT.quote()));
      System.out.println(account.balance(INSTRUMENT.base()));
      Instant dayAgo = exchange.instruments().serverTime().minus(Duration.ofDays(1));
      System.out.println("fills in the last day: " + account.fills(INSTRUMENT, dayAgo).size());
      System.out.println("open orders: " + exchange.orders().open(INSTRUMENT).size());
      System.out.println("assets held: " + account.balances().size());
      System.out.println("open orders of the account: " + exchange.orders().open().size());
      awaitEventStream(exchange);
    }
  }

  private static void awaitEventStream(BinanceSpotExchange exchange) throws InterruptedException {
    CountDownLatch live = new CountDownLatch(1);
    List<Throwable> failures = new CopyOnWriteArrayList<>();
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
                failures.add(failure);
              }
            });
    assertTrue(
        live.await(PATIENCE.toSeconds(), TimeUnit.SECONDS),
        () -> "the event stream was not confirmed: " + failures);
    System.out.println("event stream confirmed");
  }
}
