package com.meaivision.trading.base.transport.http;

import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.transport.stream.Scheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/** Keeps a {@link ServerClock} close to the exchange's time for as long as a program runs. */
public final class ClockKeeper {

  private static final Duration EVERY = Duration.ofMinutes(30);
  private static final System.Logger LOG = System.getLogger(ClockKeeper.class.getName());

  private final ServerClock clock;
  private final Supplier<Instant> serverTime;
  private final Scheduler scheduler;

  public ClockKeeper(ServerClock clock, Supplier<Instant> serverTime, Scheduler scheduler) {
    this.clock = clock;
    this.serverTime = serverTime;
    this.scheduler = scheduler;
  }

  /** Reads the time now, failing if the exchange cannot be reached, and then from time to time. */
  public void start() {
    clock.sync(serverTime);
    checkLater();
  }

  /** For when a request was refused because of its time stamp. */
  public void resyncQuietly() {
    try {
      clock.sync(serverTime);
    } catch (SpotException e) {
      LOG.log(System.Logger.Level.WARNING, "Cannot read the exchange's time: " + e.getMessage());
    }
  }

  private void checkLater() {
    scheduler.schedule(
        () -> {
          resyncQuietly();
          checkLater();
        },
        EVERY);
  }
}
