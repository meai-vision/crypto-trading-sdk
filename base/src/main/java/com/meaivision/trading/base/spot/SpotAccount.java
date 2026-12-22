package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import java.time.Instant;
import java.util.List;

public interface SpotAccount {

  /** Zero balances for an asset the account never held. */
  Balance balance(String asset);

  /** The executions of an instrument since {@code since}, oldest first. */
  List<Fill> fills(Instrument instrument, Instant since);
}
