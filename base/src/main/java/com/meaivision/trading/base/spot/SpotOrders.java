package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import java.util.List;
import java.util.Optional;

/**
 * Placing and withdrawing orders. Nothing here is retried by the SDK: a repeated request can trade
 * twice.
 *
 * <p>An exchange refuses a second order under a client id only while the first one is open; once it
 * filled or was cancelled, the same id buys again. So after an {@code OutcomeUnknownException}
 * never send again before {@link #find} answered; an empty answer right after the failure is not
 * yet proof, ask again a few seconds later.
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

  /**
   * Every waiting order of the account, on all instruments. It costs much more of an exchange's
   * allowance than asking for one instrument: meant for a restart or an emergency, not for polling.
   */
  List<Order> open();
}
