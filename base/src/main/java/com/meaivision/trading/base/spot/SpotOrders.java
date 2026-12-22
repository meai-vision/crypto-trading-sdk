package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import java.util.List;
import java.util.Optional;

/**
 * Placing and withdrawing orders. Nothing here is retried by the SDK: a repeated request can trade
 * twice. After an {@code OutcomeUnknownException}, {@link #find} tells what happened.
 */
public interface SpotOrders {

  /**
   * @throws com.meaivision.trading.base.spot.exception.SpotException the subtype says why
   */
  Order place(NewOrder order);

  /**
   * @throws com.meaivision.trading.base.spot.exception.UnknownOrderException if no open order has
   *     the id
   */
  Order cancel(Instrument instrument, ClientOrderId clientOrderId);

  /** The order in whatever state it is now, open or not. */
  Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId);

  /** Every waiting order of the instrument, also those this program did not place. */
  List<Order> open(Instrument instrument);
}
