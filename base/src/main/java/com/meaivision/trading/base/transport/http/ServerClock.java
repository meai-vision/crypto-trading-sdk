package com.meaivision.trading.base.transport.http;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * The exchange's time as seen from this computer. Signed calls carry a time stamp, and a computer
 * whose clock drifted would have all of them refused, its exits included.
 */
public final class ServerClock {

  private final Clock local;
  private volatile Duration offset = Duration.ZERO;

  public ServerClock() {
    this(Clock.systemUTC());
  }

  public ServerClock(Clock local) {
    this.local = local;
  }

  public Instant now() {
    return local.instant().plus(offset);
  }

  /** Reads the exchange's time and remembers how far off this computer is. */
  public void sync(Supplier<Instant> serverTime) {
    Instant before = local.instant();
    Instant server = serverTime.get();
    Instant after = local.instant();
    Instant midway = before.plus(Duration.between(before, after).dividedBy(2));
    offset = Duration.between(midway, server);
  }
}
