package com.meaivision.trading.binance.spot;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.stream.ExecutorScheduler;
import com.meaivision.trading.base.transport.stream.JdkStreamConnector;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Breaks the account event stream on Binance's test network and waits for it to come back. It
 * places nothing, and takes over a minute because a silent connection is found only by its timeout.
 */
@EnabledIfEnvironmentVariable(named = TestnetKeys.API_KEY, matches = ".+")
class BinanceTestnetStreamTest {

  private static final Duration PATIENCE = Duration.ofSeconds(120);

  private final BlockingQueue<OrderEvent> events = new LinkedBlockingQueue<>();

  @Test
  void theEventStreamComesBackAfterACutAndAfterSilence() throws InterruptedException {
    BinanceEndpoints endpoints = BinanceEndpoints.of(Environment.TEST);
    InterruptibleConnector connector =
        new InterruptibleConnector(
            new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)));
    try (BinanceSpotExchange exchange =
        BinanceSpotExchange.open(
            endpoints, TestnetKeys.read(), connector, new ExecutorScheduler("testnet-stream"))) {
      exchange.events().subscribe(listener());
      expect(OrderEvent.Resynced.class);

      connector.cut();
      expect(OrderEvent.Disconnected.class);
      expect(OrderEvent.Resynced.class);

      connector.mute();
      expect(OrderEvent.Disconnected.class);
      expect(OrderEvent.Resynced.class);
    }
  }

  private OrderEventListener listener() {
    return new OrderEventListener() {
      @Override
      public void onEvent(OrderEvent event) {
        events.add(event);
      }

      @Override
      public void onFailure(Throwable failure) {
        System.out.println("stream failure: " + failure);
      }
    };
  }

  private void expect(Class<? extends OrderEvent> kind) throws InterruptedException {
    OrderEvent event = events.poll(PATIENCE.toSeconds(), TimeUnit.SECONDS);
    assertNotNull(event, () -> "no " + kind.getSimpleName() + " in " + PATIENCE);
    assertInstanceOf(kind, event);
    System.out.println(event);
  }
}
