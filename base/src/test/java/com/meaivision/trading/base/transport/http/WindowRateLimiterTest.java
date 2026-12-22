package com.meaivision.trading.base.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WindowRateLimiterTest {

  private Instant now = Instant.EPOCH;
  private final List<Duration> slept = new ArrayList<>();
  private final Clock clock =
      new Clock() {
        @Override
        public Instant instant() {
          return now;
        }

        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }
      };
  private final WindowRateLimiter limiter =
      new WindowRateLimiter(
          10,
          Duration.ofSeconds(1),
          clock,
          wait -> {
            slept.add(wait);
            now = now.plus(wait);
          });

  @Test
  void whatFitsDoesNotWait() {
    limiter.acquire(6);
    limiter.acquire(4);

    assertEquals(List.of(), slept);
  }

  @Test
  void whatDoesNotFitWaitsForTheWindowToPass() {
    limiter.acquire(10);
    now = now.plusMillis(400);

    limiter.acquire(1);

    assertEquals(List.of(Duration.ofMillis(600)), slept);
  }
}
