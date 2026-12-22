package com.meaivision.trading.base.transport.stream;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * A stream that stays open: it reconnects, notices a connection that went silent and replaces one
 * that grew old. A dropped stream is otherwise invisible, and a program would wait for events that
 * can no longer come.
 *
 * <p>All state belongs to the scheduler's thread; callbacks of a replaced connection are ignored.
 */
public final class ReconnectingStream implements AutoCloseable {

  private final StreamConnector connector;
  private final StreamListener listener;
  private final StreamPolicy policy;
  private final Scheduler scheduler;
  private final Clock clock;

  private StreamConnection connection;
  private int generation;
  private boolean everConnected;
  private boolean closed;
  private Duration retry;
  private Instant connectedAt;
  private Instant heardAt;

  public ReconnectingStream(
      StreamConnector connector,
      StreamListener listener,
      StreamPolicy policy,
      Scheduler scheduler,
      Clock clock) {
    this.connector = connector;
    this.listener = listener;
    this.policy = policy;
    this.scheduler = scheduler;
    this.clock = clock;
    this.retry = policy.firstRetry();
  }

  public void start() {
    scheduler.execute(this::connect);
    scheduler.schedule(this::check, policy.checkEvery());
  }

  /** For a listener that finds the connection useless: a refused subscription, a gap in events. */
  public void reconnect(String reason) {
    scheduler.execute(
        () -> {
          if (!closed && connection != null) {
            drop(reason);
          }
        });
  }

  @Override
  public void close() {
    scheduler.execute(
        () -> {
          closed = true;
          discard();
        });
  }

  private void connect() {
    if (closed || connection != null) {
      return;
    }
    int mine = ++generation;
    try {
      connection = connector.connect(handlerOf(mine));
    } catch (RuntimeException e) {
      report(e);
      reconnectLater();
      return;
    }
    connectedAt = clock.instant();
    heardAt = connectedAt;
    boolean again = everConnected;
    everConnected = true;
    try {
      listener.onConnected(connection, again);
    } catch (RuntimeException e) {
      // a connection nobody subscribed on would look alive and bring nothing
      report(e);
      drop("the connection could not be set up");
      return;
    }
  }

  private void check() {
    if (closed) {
      return;
    }
    scheduler.schedule(this::check, policy.checkEvery());
    if (connection == null) {
      return;
    }
    Instant now = clock.instant();
    if (Duration.between(heardAt, now).compareTo(policy.deadAfter()) > 0) {
      drop("silent for " + policy.deadAfter());
    } else if (Duration.between(connectedAt, now).compareTo(policy.maxAge()) > 0) {
      drop("replaced after " + policy.maxAge());
    } else {
      guard(connection::ping);
    }
  }

  private void drop(String reason) {
    // only a connection that lasted earns a quick retry: an exchange that cuts at once would
    // otherwise be asked every second until it bans the address
    if (Duration.between(connectedAt, clock.instant()).compareTo(policy.longestRetry()) > 0) {
      retry = policy.firstRetry();
    }
    discard();
    guard(() -> listener.onDisconnected(reason));
    reconnectLater();
  }

  private void discard() {
    generation++;
    StreamConnection old = connection;
    connection = null;
    if (old != null) {
      guard(old::close);
    }
  }

  private void reconnectLater() {
    scheduler.schedule(this::connect, retry);
    Duration doubled = retry.multipliedBy(2);
    retry = doubled.compareTo(policy.longestRetry()) > 0 ? policy.longestRetry() : doubled;
  }

  private StreamHandler handlerOf(int mine) {
    return new StreamHandler() {
      @Override
      public void onMessage(String text) {
        ifCurrent(
            () -> {
              heardAt = clock.instant();
              guard(() -> listener.onMessage(text));
            });
      }

      @Override
      public void onBinary(byte[] data) {
        ifCurrent(
            () -> {
              if (!listener.readsBinary()) {
                drop("binary frames are not supported");
                return;
              }
              heardAt = clock.instant();
              guard(() -> listener.onBinary(data));
            });
      }

      @Override
      public void onAlive() {
        ifCurrent(() -> heardAt = clock.instant());
      }

      @Override
      public void onClosed(String reason) {
        ifCurrent(() -> drop(reason));
      }

      private void ifCurrent(Runnable task) {
        scheduler.execute(
            () -> {
              if (mine == generation && !closed) {
                task.run();
              }
            });
      }
    };
  }

  private void guard(Runnable call) {
    try {
      call.run();
    } catch (RuntimeException e) {
      report(e);
    }
  }

  private void report(Throwable failure) {
    listener.onFailure(failure);
  }
}
