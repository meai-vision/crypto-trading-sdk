package com.meaivision.trading.base.transport.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReconnectingStreamTest {

  private record Due(Instant at, Runnable task) {}

  private Instant now = Instant.EPOCH;
  private final List<Due> due = new ArrayList<>();
  private final List<StreamHandler> opened = new ArrayList<>();
  private final List<String> heard = new ArrayList<>();
  private int refusals;
  private int subscriptionFailures;

  private final Scheduler scheduler =
      new Scheduler() {
        @Override
        public void execute(Runnable task) {
          task.run();
        }

        @Override
        public void schedule(Runnable task, Duration delay) {
          due.add(new Due(now.plus(delay), task));
        }
      };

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

  private final StreamConnector connector =
      handler -> {
        if (refusals > 0) {
          refusals--;
          throw new IllegalStateException("refused");
        }
        opened.add(handler);
        return new StreamConnection() {
          @Override
          public void send(String text) {}

          @Override
          public void ping() {}

          @Override
          public void close() {}
        };
      };

  private final StreamListener listener =
      new StreamListener() {
        @Override
        public void onConnected(StreamConnection connection, boolean again) {
          if (subscriptionFailures > 0) {
            subscriptionFailures--;
            throw new IllegalStateException("subscription refused");
          }
          heard.add(again ? "connected again" : "connected");
        }

        @Override
        public void onMessage(String text) {
          heard.add(text);
        }

        @Override
        public void onDisconnected(String reason) {
          heard.add("disconnected");
        }

        @Override
        public void onFailure(Throwable failure) {
          heard.add("failure");
        }
      };

  private final ReconnectingStream stream =
      new ReconnectingStream(
          connector,
          listener,
          new StreamPolicy(
              Duration.ofSeconds(10),
              Duration.ofSeconds(30),
              Duration.ofHours(23),
              Duration.ofSeconds(1),
              Duration.ofSeconds(4)),
          scheduler,
          clock);

  private void pass(Duration duration) {
    Instant end = now.plus(duration);
    while (true) {
      Due next = due.stream().min(Comparator.comparing(Due::at)).orElse(null);
      if (next == null || next.at().isAfter(end)) {
        break;
      }
      due.remove(next);
      now = next.at();
      next.task().run();
    }
    now = end;
  }

  @Test
  void aClosedConnectionIsOpenedAgainAndSaysSo() {
    stream.start();

    opened.getLast().onClosed("cut");
    pass(Duration.ofSeconds(1));

    assertEquals(List.of("connected", "disconnected", "connected again"), heard);
  }

  @Test
  void aSilentConnectionIsReplaced() {
    stream.start();

    pass(Duration.ofSeconds(45));

    assertEquals(List.of("connected", "disconnected", "connected again"), heard);
  }

  @Test
  void aQuietButAnsweringConnectionStays() {
    stream.start();

    for (int i = 0; i < 10; i++) {
      pass(Duration.ofSeconds(10));
      opened.getLast().onAlive();
    }

    assertEquals(List.of("connected"), heard);
  }

  @Test
  void aReplacedConnectionIsNotListenedTo() {
    stream.start();
    StreamHandler old = opened.getLast();
    old.onClosed("cut");
    pass(Duration.ofSeconds(1));

    old.onMessage("stale");

    assertEquals(3, heard.size());
  }

  @Test
  void aRefusedConnectionIsTriedAgainLater() {
    refusals = 2;
    stream.start();

    pass(Duration.ofSeconds(3));

    assertEquals(List.of("failure", "failure", "connected"), heard);
  }

  @Test
  void aConnectionNobodyCouldSubscribeOnIsReplaced() {
    subscriptionFailures = 1;
    stream.start();

    pass(Duration.ofSeconds(1));

    assertEquals(List.of("failure", "disconnected", "connected again"), heard);
  }

  @Test
  void aConnectionCutAtOnceEveryTimeIsRetriedEverSlower() {
    stream.start();

    for (int i = 0; i < 6; i++) {
      opened.getLast().onClosed("cut");
      pass(Duration.ofSeconds(4));
    }
    opened.getLast().onClosed("cut");
    int before = opened.size();
    pass(Duration.ofSeconds(3));

    assertEquals(before, opened.size(), "reconnected before the longest wait");
  }
}
