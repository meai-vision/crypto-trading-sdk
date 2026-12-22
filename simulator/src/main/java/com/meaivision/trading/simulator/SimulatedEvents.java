package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.OrderListeners;
import com.meaivision.trading.base.spot.model.OrderEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Delivers events the way a stream may: late, twice, or not at all. Delivery happens on the thread
 * that caused the event, after the operation is complete, so a listener may place orders from it.
 */
final class SimulatedEvents implements OrderEvents {

  private final OrderListeners listeners = new OrderListeners();
  private final Deque<OrderEvent> outbox = new ArrayDeque<>();
  private final List<OrderEvent> held = new ArrayList<>();
  private boolean connected = true;
  private boolean holding;
  private boolean repeating;
  private boolean delivering;

  @Override
  public Subscription subscribe(OrderEventListener listener) {
    Subscription subscription = listeners.add(listener);
    if (isConnected()) {
      listeners.deliver(listener, new OrderEvent.Resynced());
    }
    return subscription;
  }

  private synchronized boolean isConnected() {
    return connected;
  }

  synchronized void publish(OrderEvent event) {
    if (!connected) {
      return;
    }
    if (holding) {
      held.add(event);
      return;
    }
    outbox.add(event);
    if (repeating) {
      outbox.add(event);
    }
  }

  synchronized void disconnect() {
    connected = false;
    outbox.add(new OrderEvent.Disconnected("disconnected by the test"));
  }

  synchronized void reconnect() {
    connected = true;
    outbox.add(new OrderEvent.Resynced());
  }

  synchronized void hold() {
    holding = true;
  }

  synchronized void release() {
    holding = false;
    outbox.addAll(held);
    held.clear();
  }

  synchronized void repeat(boolean on) {
    repeating = on;
  }

  /** Hands out what waits. A call from inside a listener returns at once; the outer one goes on. */
  void deliver() {
    synchronized (this) {
      if (delivering) {
        return;
      }
      delivering = true;
    }
    OrderEvent event = next();
    while (event != null) {
      listeners.deliver(event);
      event = next();
    }
  }

  private synchronized OrderEvent next() {
    OrderEvent event = outbox.poll();
    if (event == null) {
      delivering = false;
    }
    return event;
  }
}
