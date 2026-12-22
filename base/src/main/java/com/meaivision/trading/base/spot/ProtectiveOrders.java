package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import java.util.List;

/**
 * A take and a stop on the same coins, held by the exchange, so they work while a program is down.
 *
 * <p>When one of them fills, even in part, the other is withdrawn: it ends as cancelled or expired,
 * depending on the exchange. After a partial take the rest of the coins has no stop until the
 * caller places one.
 */
public interface ProtectiveOrders {

  /** The take and the stop, in this order. */
  List<Order> place(ProtectiveExit exit);

  /** Withdraws both; {@code eitherId} is the id of one of them. */
  void cancelPair(Instrument instrument, ClientOrderId eitherId);
}
