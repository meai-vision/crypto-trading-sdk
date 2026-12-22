package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.model.OrderEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the event stream delivered, to be compared with what the exchange's records say happened.
 * The run decides by the records and only checks the events, so that a lost event shows as a
 * finding and not as a stuck position.
 */
public final class EventLog implements OrderEventListener {

  private final Set<String> trades = ConcurrentHashMap.newKeySet();
  private final List<String> troubles = new ArrayList<>();
  private volatile boolean connected;

  @Override
  public void onEvent(OrderEvent event) {
    switch (event) {
      case OrderEvent.Filled filled -> trades.add(filled.fill().tradeId());
      case OrderEvent.Disconnected lost -> {
        connected = false;
        add("the event stream was lost: " + lost.reason());
      }
      case OrderEvent.Resynced resynced -> connected = true;
      case OrderEvent.OrderUpdated updated -> {}
    }
  }

  @Override
  public void onFailure(Throwable failure) {
    add("the event stream failed: " + failure);
  }

  public boolean connected() {
    return connected;
  }

  public boolean reported(String tradeId) {
    return trades.contains(tradeId);
  }

  /** Disconnects and failures since the last call. */
  public synchronized List<String> drainTroubles() {
    List<String> drained = List.copyOf(troubles);
    troubles.clear();
    return drained;
  }

  private synchronized void add(String trouble) {
    troubles.add(trouble);
  }
}
