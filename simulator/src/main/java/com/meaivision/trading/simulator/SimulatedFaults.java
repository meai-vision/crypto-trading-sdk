package com.meaivision.trading.simulator;

/** The things that go wrong between a program and an exchange, on demand. */
public final class SimulatedFaults {

  private final SimulatedEvents events;
  private String rejection;
  private boolean answerLost;

  SimulatedFaults(SimulatedEvents events) {
    this.events = events;
  }

  /** The next order is refused with this reason. */
  public synchronized void rejectNextOrder(String reason) {
    rejection = reason;
  }

  /** The next order is accepted, but the caller gets no answer. */
  public synchronized void loseNextAnswer() {
    answerLost = true;
  }

  /** Events that happen from now until {@link #reconnect} never arrive. */
  public void disconnect() {
    events.disconnect();
    events.deliver();
  }

  public void reconnect() {
    events.reconnect();
    events.deliver();
  }

  /** Events wait until {@link #releaseEvents}. */
  public void holdEvents() {
    events.hold();
  }

  public void releaseEvents() {
    events.release();
    events.deliver();
  }

  /** Every later event arrives twice. */
  public void repeatEvents() {
    events.repeat(true);
  }

  synchronized String takeRejection() {
    String reason = rejection;
    rejection = null;
    return reason;
  }

  synchronized boolean takeLostAnswer() {
    boolean lost = answerLost;
    answerLost = false;
    return lost;
  }
}
