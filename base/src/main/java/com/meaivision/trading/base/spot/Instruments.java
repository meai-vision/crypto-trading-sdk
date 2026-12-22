package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import java.time.Instant;

public interface Instruments {

  /**
   * @throws com.meaivision.trading.base.spot.exception.OrderRejectedException if the exchange does
   *     not list the instrument
   */
  InstrumentRules rules(Instrument instrument);

  Instant serverTime();
}
