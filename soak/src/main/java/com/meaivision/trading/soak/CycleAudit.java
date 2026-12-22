package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.Side;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** What must hold once a cycle is over, checked against the exchange's records. */
final class CycleAudit {

  private final CycleOrders orders;
  private final EventLog events;
  private final SoakSettings settings;
  private final Journal journal;
  private final Timer timer;

  CycleAudit(
      CycleOrders orders, EventLog events, SoakSettings settings, Journal journal, Timer timer) {
    this.orders = orders;
    this.events = events;
    this.settings = settings;
    this.journal = journal;
    this.timer = timer;
  }

  CycleResult audit(Cycle cycle, Exit exit, InstrumentRules rules, BigDecimal price) {
    BigDecimal left = orders.held(cycle);
    if (left.compareTo(rules.minSellableQuantity(price)) >= 0) {
      journal.finding(cycle, "coins were left unsold: " + left.toPlainString());
    }
    if (!orders.open(cycle).isEmpty()) {
      journal.finding(cycle, "orders were left open");
    }
    List<Fill> fills = orders.fills(cycle);
    checkEvents(cycle, fills);
    events.drainTroubles().forEach(trouble -> journal.finding(cycle, trouble));
    if (!fills.isEmpty()) {
      journal.note(
          cycle,
          "traded",
          Map.of(
              "buyPrice", TradeCycle.averagePrice(fills, Side.BUY),
              "sellPrice", TradeCycle.averagePrice(fills, Side.SELL),
              "fills", fills.size()));
    }
    BigDecimal kept = CycleOrders.held(fills);
    return new CycleResult(exit, result(fills, kept, price), kept.stripTrailingZeros());
  }

  private void checkEvents(Cycle cycle, List<Fill> fills) {
    Instant deadline = timer.now().plus(settings.eventPatience());
    while (!fills.stream().allMatch(fill -> events.reported(fill.tradeId()))
        && timer.now().isBefore(deadline)) {
      timer.sleep(settings.poll());
    }
    long missing = fills.stream().filter(fill -> !events.reported(fill.tradeId())).count();
    if (missing > 0) {
      journal.finding(cycle, missing + " of " + fills.size() + " fills never arrived as events");
    }
  }

  /* Money alone would count the coins that stay on the account as lost. */
  private static BigDecimal result(List<Fill> fills, BigDecimal kept, BigDecimal price) {
    BigDecimal money = kept.multiply(price);
    for (Fill fill : fills) {
      BigDecimal value = fill.price().multiply(fill.quantity());
      money = fill.side() == Side.BUY ? money.subtract(value) : money.add(value);
      if (fill.feeAsset().equals(fill.instrument().quote())) {
        money = money.subtract(fill.fee());
      }
    }
    return money.stripTrailingZeros();
  }
}
