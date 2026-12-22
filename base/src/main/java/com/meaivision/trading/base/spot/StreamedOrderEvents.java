package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.stream.ReconnectingStream;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamListener;
import com.meaivision.trading.base.transport.stream.StreamPolicy;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * An account's events over one WebSocket, as every adapter needs them: the stream opens with the
 * first subscriber, has to be confirmed by the exchange before it counts as live, and is opened
 * again when it is lost. Everything but {@link #subscribe} runs on the stream's thread.
 */
public abstract class StreamedOrderEvents implements OrderEvents, StreamListener, AutoCloseable {

  /**
   * A subscription the exchange never answered would leave a healthy looking, silent connection.
   */
  private static final Duration CONFIRMATION = Duration.ofSeconds(10);

  private final OrderListeners listeners = new OrderListeners();
  private final Scheduler scheduler;
  private final ReconnectingStream stream;

  private boolean started;
  private boolean live;
  private int attempt;

  protected StreamedOrderEvents(StreamConnector connector, Scheduler scheduler) {
    this.scheduler = scheduler;
    this.stream =
        new ReconnectingStream(connector, this, StreamPolicy.DEFAULT, scheduler, Clock.systemUTC());
  }

  /**
   * A message the exchange wants to hear now and then, for those that do not count the protocol's
   * own ping as a sign of life.
   */
  public record Heartbeat(String message, Duration every) {}

  /** Logs in and subscribes on a fresh connection; the answer ends in {@link #confirmed}. */
  protected abstract void greet(StreamConnection connection);

  protected Optional<Heartbeat> heartbeat() {
    return Optional.empty();
  }

  /** Whether there is an account whose events could be asked for. */
  protected abstract boolean hasAccount();

  @Override
  public final Subscription subscribe(OrderEventListener listener) {
    if (!hasAccount()) {
      throw new IllegalStateException("No keys were given, there are no account events");
    }
    Subscription subscription = listeners.add(listener);
    scheduler.execute(() -> welcome(listener));
    return subscription;
  }

  private void welcome(OrderEventListener listener) {
    if (!started) {
      started = true;
      stream.start();
    } else if (live) {
      listeners.deliver(listener, new OrderEvent.Resynced());
    }
  }

  @Override
  public final void onConnected(StreamConnection connection, boolean again) {
    int mine = ++attempt;
    live = false;
    greet(connection);
    scheduler.schedule(
        () -> {
          if (!live && mine == attempt) {
            stream.reconnect("the subscription was not confirmed");
          }
        },
        CONFIRMATION);
    heartbeat().ifPresent(beat -> keepBeating(beat, connection, mine));
  }

  private void keepBeating(Heartbeat beat, StreamConnection connection, int mine) {
    scheduler.schedule(
        () -> {
          if (mine == attempt) {
            connection.send(beat.message());
            keepBeating(beat, connection, mine);
          }
        },
        beat.every());
  }

  /** The exchange accepted the subscription: events flow from here on. */
  protected final void confirmed() {
    live = true;
    listeners.deliver(new OrderEvent.Resynced());
  }

  protected final void refused(SpotException reason) {
    listeners.fail(reason);
    stream.reconnect("the subscription was refused");
  }

  protected final void reconnect(String reason) {
    stream.reconnect(reason);
  }

  protected final void deliver(OrderEvent event) {
    listeners.deliver(event);
  }

  @Override
  public final void onDisconnected(String reason) {
    if (live) {
      live = false;
      listeners.deliver(new OrderEvent.Disconnected(reason));
    }
  }

  @Override
  public final void onFailure(Throwable failure) {
    listeners.fail(failure);
  }

  @Override
  public final void close() {
    stream.close();
  }
}
