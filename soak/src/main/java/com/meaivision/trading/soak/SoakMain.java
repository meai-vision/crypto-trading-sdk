package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.binance.spot.BinanceSpotExchange;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * {@code SoakMain check|trade <home directory>}. Binance's test network only: the environment is
 * fixed here and cannot be chosen from outside. {@code check} reads and places nothing.
 */
public final class SoakMain {

  private static final Duration UNWINDING = Duration.ofMinutes(1);

  private SoakMain() {}

  public static void main(String[] args) throws InterruptedException {
    if (args.length != 2 || !(args[0].equals("check") || args[0].equals("trade"))) {
      throw new IllegalArgumentException("Usage: SoakMain check|trade <home directory>");
    }
    Path home = Path.of(args[1]);
    SoakSettings settings = SoakSettings.load(home.resolve("soak.yml"));
    Journal journal = new FileJournal(home.resolve("journal.jsonl"));
    PriceSource prices = new BinanceTestnetPrice();
    ApiCredentials keys =
        new ApiCredentials(
            System.getenv("BINANCE_TESTNET_API_KEY"),
            System.getenv("BINANCE_TESTNET_SECRET_KEY"),
            null);
    try (SpotExchange exchange = BinanceSpotExchange.open(Environment.TEST, keys)) {
      if (args[0].equals("check")) {
        check(exchange, prices, settings, journal);
      } else {
        trade(exchange, prices, settings, journal);
      }
    }
  }

  private static void trade(
      SpotExchange exchange, PriceSource prices, SoakSettings settings, Journal journal) {
    SystemTimer timer = new SystemTimer();
    Thread run = Thread.currentThread();
    // Ctrl+C ends the run only after the current cycle has sold what it holds
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  timer.requestStop();
                  try {
                    run.join(UNWINDING);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                }));
    new SoakRunner(exchange, prices, settings, journal, timer).run();
  }

  private static void check(
      SpotExchange exchange, PriceSource prices, SoakSettings settings, Journal journal)
      throws InterruptedException {
    Instrument instrument = settings.instrument();
    System.out.println(exchange.instruments().rules(instrument));
    System.out.println("price " + prices.lastPrice(instrument));
    System.out.println(exchange.account().balance(instrument.quote()));
    System.out.println(exchange.account().balance(instrument.base()));
    System.out.println("open orders " + exchange.orders().open(instrument).size());
    System.out.println("unfinished cycle " + journal.unfinished().map(Cycle::id).orElse("none"));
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
    boolean streaming = live.await(15, TimeUnit.SECONDS);
    System.out.println("event stream " + (streaming ? "confirmed" : "NOT confirmed"));
    System.out.println("check done, nothing was placed");
    if (!streaming) {
      throw new IllegalStateException("The event stream was not confirmed");
    }
  }
}
