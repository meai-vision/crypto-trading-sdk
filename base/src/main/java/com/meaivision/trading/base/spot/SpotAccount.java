package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import java.time.Instant;
import java.util.List;

public interface SpotAccount {

  /** Every asset of which the account holds something, free or locked. */
  List<Balance> balances();

  /** Zero balances for an asset the account does not hold. */
  default Balance balance(String asset) {
    return balances().stream()
        .filter(balance -> balance.asset().equals(asset))
        .findFirst()
        .orElseGet(() -> Balance.none(asset));
  }

  /** The executions of an instrument since {@code since}, oldest first. */
  List<Fill> fills(Instrument instrument, Instant since);
}
