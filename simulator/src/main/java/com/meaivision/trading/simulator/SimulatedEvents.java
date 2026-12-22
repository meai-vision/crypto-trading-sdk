package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.model.OrderEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Delivers events the way a stream may: late, twice, or not at all. Delivery happens on the thread
 * that caused the event, after the operation is complete, so a listener may place orders from it.
 */
final class SimulatedEvents implements OrderEvents {

  private static final System.Logger LOG = System.getLogger(SimulatedEvents.class.getName());

  private final List<OrderEventListener> listeners = new CopyOnWriteArrayList<>();
  private final Deque<OrderEvent> outbox = new ArrayDeque<>();
  private final List<OrderEvent> held = new ArrayList<>();
  private boolean connected = true;
  private boolean holding;
  private boolean repeating;
  private boolean delivering;

  @Override
  public Subscription subscribe(OrderEventListener listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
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
      for (OrderEventListener listener : listeners) {
        hand(listener, event);
      }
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

  private static void hand(OrderEventListener listener, OrderEvent event) {
    try {
      listener.onEvent(event);
    } catch (RuntimeException e) {
      tell(listener, e);
    }
  }

  /** Never throws: the caller whose order raised the event must not see it as the order failing. */
  private static void tell(OrderEventListener listener, RuntimeException failure) {
    try {
      listener.onFailure(failure);
    } catch (RuntimeException e) {
      e.addSuppressed(failure);
      LOG.log(System.Logger.Level.ERROR, "A failure handler threw", e);
    }
  }
}
