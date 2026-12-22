package com.meaivision.trading.base.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdkHttpTransportTest {

  private final List<String> received = new ArrayList<>();
  private HttpServer server;
  private int status = 200;
  private long delayMillis;
  private final RateLimiter limiter = new WindowRateLimiter(100, Duration.ofSeconds(1));

  @BeforeEach
  void serve() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          received.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
          pause();
          if (status == 429) {
            exchange.getResponseHeaders().add("Retry-After", "30");
          }
          exchange.sendResponseHeaders(status, 2);
          exchange.getResponseBody().write("{}".getBytes());
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void pause() {
    try {
      Thread.sleep(delayMillis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private HttpTransport transport(int port) {
    return JdkHttpTransport.to(
            URI.create("http://127.0.0.1:" + port),
            limiter,
            (request, response) -> new OrderRejectedException("refused " + response.status()))
        .signer(
            (request, at) -> request.with(Map.of("timestamp", "" + at.toEpochMilli()), Map.of()),
            new ServerClock())
        .timeout(Duration.ofMillis(300))
        .build();
  }

  private HttpTransport transport() {
    return transport(server.getAddress().getPort());
  }

  private static ApiRequest write() {
    return ApiRequest.signed(ApiRequest.Method.POST, "/order", Map.of(), 1);
  }

  private static ApiRequest read() {
    return ApiRequest.publicGet("/time", Map.of("symbol", "A B"), 1);
  }

  @Test
  void aCallIsSignedAndItsAnswerReturned() {
    assertEquals("{}", transport().send(write()).body());
    assertEquals(1, received.size());
    assertEquals(true, received.getFirst().startsWith("POST /order?timestamp="));
  }

  @Test
  void aFailedWriteHasAnUnknownOutcomeAndIsNotRepeated() {
    status = 503;

    assertThrows(OutcomeUnknownException.class, () -> transport().send(write()));
    assertEquals(1, received.size());
  }

  @Test
  void aFailedReadMayBeRepeated() {
    status = 503;

    assertThrows(ExchangeUnavailableException.class, () -> transport().send(read()));
  }

  @Test
  void aWriteWithoutAnAnswerInTimeHasAnUnknownOutcome() {
    delayMillis = 1000;

    assertThrows(OutcomeUnknownException.class, () -> transport().send(write()));
  }

  @Test
  void aCallThatNeverLeftIsNotAnUnknownOutcome() {
    int port = server.getAddress().getPort();
    server.stop(0);

    assertThrows(ExchangeUnavailableException.class, () -> transport(port).send(write()));
  }

  @Test
  void afterTooManyRequestsNothingIsSentUntilTheExchangeAllows() {
    status = 429;
    HttpTransport transport = transport();
    RateLimitedException first =
        assertThrows(RateLimitedException.class, () -> transport.send(read()));
    status = 200;

    assertThrows(RateLimitedException.class, () -> transport.send(write()));
    assertEquals(Duration.ofSeconds(30), first.retryAfter());
    assertEquals(1, received.size());
  }

  @Test
  void aRefusalIsNamedByTheExchangesMapper() {
    status = 400;

    assertThrows(OrderRejectedException.class, () -> transport().send(write()));
  }

  @Test
  void theClockFollowsTheExchange() {
    ServerClock clock = new ServerClock();

    clock.sync(() -> Instant.now().plusSeconds(100));

    long ahead = Duration.between(Instant.now(), clock.now()).toSeconds();
    assertEquals(true, ahead >= 99 && ahead <= 100, "ahead " + ahead);
  }

  @Test
  void aRequestTimeoutAnsweredToAWriteHasAnUnknownOutcome() {
    status = 408;

    assertThrows(OutcomeUnknownException.class, () -> transport().send(write()));
  }
}
