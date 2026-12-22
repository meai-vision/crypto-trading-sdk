package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.ExchangeId;
import java.util.Optional;

/**
 * Spot trading on one account of one exchange. A program written against this interface runs
 * unchanged on every adapter and on the simulator.
 */
public interface SpotExchange extends AutoCloseable {

  ExchangeId id();

  Capabilities capabilities();

  Instruments instruments();

  SpotAccount account();

  SpotOrders orders();

  OrderEvents events();

  /** Present only where the exchange can tie a take and a stop together. */
  Optional<ProtectiveOrders> protection();

  @Override
  void close();
}
