package com.meaivision.trading.base.transport.stream;

import java.time.Duration;

/** The one thread a stream does everything on. */
public interface Scheduler {

  void execute(Runnable task);

  void schedule(Runnable task, Duration delay);
}
