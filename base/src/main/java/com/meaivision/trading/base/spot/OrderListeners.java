package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.OrderEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The subscribers of one exchange's events, for implementations of {@link OrderEvents}. A listener
 * that throws is told and stops nothing: neither other listeners nor the call that caused the
 * event.
 */
public final class OrderListeners {

  private static final System.Logger LOG = System.getLogger(OrderListeners.class.getName());

  private final List<OrderEventListener> listeners = new CopyOnWriteArrayList<>();

  public OrderEvents.Subscription add(OrderEventListener listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  public void deliver(OrderEvent event) {
    listeners.forEach(listener -> deliver(listener, event));
  }

  public void deliver(OrderEventListener listener, OrderEvent event) {
    try {
      listener.onEvent(event);
    } catch (RuntimeException e) {
      tell(listener, e);
    }
  }

  /** Something that should have reached the listeners could not. */
  public void fail(Throwable failure) {
    listeners.forEach(listener -> tell(listener, failure));
  }

  private static void tell(OrderEventListener listener, Throwable failure) {
    try {
      listener.onFailure(failure);
    } catch (RuntimeException e) {
      e.addSuppressed(failure);
      LOG.log(System.Logger.Level.ERROR, "A failure handler threw", e);
    }
  }
}
