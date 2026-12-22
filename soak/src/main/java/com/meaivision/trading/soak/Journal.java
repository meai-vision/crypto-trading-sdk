package com.meaivision.trading.soak;

import java.util.Map;
import java.util.Optional;

/**
 * The run's record: what was done and what was found. It is also what a restart reads to learn that
 * a cycle was left unfinished, possibly holding coins.
 */
public interface Journal {

  void cycleStarted(Cycle cycle);

  void cycleFinished(Cycle cycle, CycleResult result);

  /** Something that did not behave as the contract says, or that a program has to be ready for. */
  void finding(Cycle cycle, String what);

  void note(Cycle cycle, String what, Map<String, ?> details);

  Optional<Cycle> unfinished();

  /** Findings recorded since this program started. */
  int findings();
}
