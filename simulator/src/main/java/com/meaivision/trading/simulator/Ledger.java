package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The money and coins of the simulated account, and what was executed. */
final class Ledger {

  private final Map<String, Balance> balances = new HashMap<>();
  private final List<Fill> fills = new ArrayList<>();

  synchronized Balance balance(String asset) {
    return balances.getOrDefault(asset, Balance.none(asset));
  }

  synchronized List<Balance> balances() {
    return balances.values().stream().filter(balance -> !balance.isEmpty()).toList();
  }

  synchronized void credit(String asset, BigDecimal amount) {
    change(asset, amount, BigDecimal.ZERO);
  }

  synchronized void lock(String asset, BigDecimal amount) {
    requireFree(asset, amount);
    change(asset, amount.negate(), amount);
  }

  /**
   * Pays {@code spending} out of what an order held locked and what is free, or changes nothing.
   */
  synchronized void settle(String asset, BigDecimal held, BigDecimal spending) {
    requireFree(asset, spending.subtract(held));
    change(asset, held.subtract(spending), held.negate());
  }

  synchronized void release(String asset, BigDecimal amount) {
    change(asset, amount, amount.negate());
  }

  synchronized void record(Fill fill) {
    fills.add(fill);
  }

  synchronized List<Fill> fills(Instrument instrument, Instant since) {
    return fills.stream()
        .filter(fill -> fill.instrument().equals(instrument) && !fill.time().isBefore(since))
        .toList();
  }

  private void requireFree(String asset, BigDecimal amount) {
    BigDecimal free = balance(asset).free();
    if (free.compareTo(amount) < 0) {
      throw new InsufficientBalanceException(
          "Needs " + amount.toPlainString() + " " + asset + ", free " + free.toPlainString());
    }
  }

  private void change(String asset, BigDecimal free, BigDecimal locked) {
    Balance now = balance(asset);
    balances.put(asset, new Balance(asset, now.free().add(free), now.locked().add(locked)));
  }
}
