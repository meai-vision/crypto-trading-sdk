package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.OrderEvent;

public interface OrderEventListener {

  void onEvent(OrderEvent event);

  /**
   * An event could not be read, or {@link #onEvent} threw. It has no default on purpose: a
   * swallowed failure here is a fill that the program never learns of. If this method throws, the
   * exception is logged and goes no further: it must not make a placed order look failed.
   */
  void onFailure(Throwable failure);
}
