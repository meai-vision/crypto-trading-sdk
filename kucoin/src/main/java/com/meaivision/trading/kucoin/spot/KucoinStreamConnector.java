package com.meaivision.trading.kucoin.spot;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamHandler;
import com.meaivision.trading.base.util.JsonUtils;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A KuCoin connection is open only once KuCoin has greeted it. */
final class KucoinStreamConnector implements StreamConnector {

  private static final Duration GREETING = Duration.ofSeconds(10);

  private final StreamConnector socket;

  KucoinStreamConnector(StreamConnector socket) {
    this.socket = socket;
  }

  @Override
  public StreamConnection connect(StreamHandler handler) {
    CountDownLatch welcomed = new CountDownLatch(1);
    StreamConnection connection = socket.connect(awaitingWelcome(handler, welcomed));
    if (!await(welcomed)) {
      connection.close();
      throw new ExchangeUnavailableException("KuCoin did not greet the connection");
    }
    return connection;
  }

  private static boolean await(CountDownLatch welcomed) {
    try {
      return welcomed.await(GREETING.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static StreamHandler awaitingWelcome(StreamHandler handler, CountDownLatch welcomed) {
    return new StreamHandler() {
      @Override
      public void onMessage(String text) {
        if (welcomed.getCount() > 0 && isWelcome(text)) {
          welcomed.countDown();
        } else {
          handler.onMessage(text);
        }
      }

      @Override
      public void onAlive() {
        handler.onAlive();
      }

      @Override
      public void onClosed(String reason) {
        handler.onClosed(reason);
      }
    };
  }

  private static boolean isWelcome(String text) {
    return "welcome".equals(JsonUtils.convertToJsonTree(text).path("type").asText());
  }
}
