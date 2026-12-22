package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/**
 * Runs cycles one after another for as long as asked. A cycle that breaks is unwound and recorded;
 * one that cannot be unwound stays unfinished in the journal, and the next start takes it up first.
 */
public final class SoakRunner {

  private static final Duration CONNECTING = Duration.ofSeconds(30);
  private static final Duration CLOCK_MARGIN = Duration.ofMinutes(1);
  private static final int ATTEMPTS_AFTER_STOP = 3;

  private final SpotExchange exchange;
  private final PriceSource prices;
  private final SoakSettings settings;
  private final Journal journal;
  private final Timer timer;
  private final EventLog events = new EventLog();
  private final CycleOrders orders;
  private final TradeCycle trade;
  private final CycleAudit audit;
  private final Map<Exit, Integer> exits = new EnumMap<>(Exit.class);
  private BigDecimal total = BigDecimal.ZERO;

  public SoakRunner(
      SpotExchange exchange,
      PriceSource prices,
      SoakSettings settings,
      Journal journal,
      Timer timer) {
    this.exchange = exchange;
    this.prices = prices;
    this.settings = settings;
    this.journal = journal;
    this.timer = timer;
    this.orders = new CycleOrders(exchange, settings.instrument(), journal, timer, settings.poll());
    this.trade = new TradeCycle(exchange, orders, prices, settings, journal, timer);
    this.audit = new CycleAudit(orders, events, settings, journal, timer);
  }

  public void run() {
    connect();
    recover();
    Instant end = timer.now().plus(settings.runFor());
    for (int number = 0; !timer.stopRequested() && timer.now().isBefore(end); number++) {
      EntryKind[] kinds = EntryKind.values();
      cycle(kinds[number % kinds.length]);
      report();
      if (!timer.stopRequested()) {
        timer.sleep(settings.pause());
      }
    }
  }

  /** Waits for the event stream, so that nothing is placed that could go unreported. */
  void connect() {
    exchange.events().subscribe(events);
    Instant deadline = timer.now().plus(CONNECTING);
    while (!events.connected()) {
      if (!timer.now().isBefore(deadline)) {
        throw new IllegalStateException("No event stream: " + events.drainTroubles());
      }
      timer.sleep(Duration.ofMillis(100));
    }
  }

  void recover() {
    journal
        .unfinished()
        .ifPresent(
            cycle -> {
              journal.note(cycle, "recovering", Map.of());
              finish(cycle, Exit.RECOVERED);
            });
  }

  void cycle(EntryKind entry) {
    Instant since = exchange.instruments().serverTime().minus(CLOCK_MARGIN);
    Cycle cycle = new Cycle(Long.toString(timer.now().toEpochMilli(), 36), entry, since);
    journal.cycleStarted(cycle);
    Exit exit;
    try {
      exit = trade.run(cycle);
    } catch (RuntimeException e) {
      journal.finding(cycle, "the cycle broke: " + e);
      exit = Exit.FAILED;
    }
    finish(cycle, exit);
  }

  private void finish(Cycle cycle, Exit exit) {
    for (int attempt = 1; ; attempt++) {
      try {
        InstrumentRules rules = exchange.instruments().rules(settings.instrument());
        BigDecimal price = prices.lastPrice(settings.instrument());
        orders.unwind(cycle, rules, price);
        CycleResult result = audit.audit(cycle, exit, rules, price);
        journal.cycleFinished(cycle, result);
        exits.merge(exit, 1, Integer::sum);
        total = total.add(result.quoteResult());
        return;
      } catch (RuntimeException e) {
        journal.finding(cycle, "the cycle cannot be closed yet: " + e);
        if (timer.stopRequested() && attempt >= ATTEMPTS_AFTER_STOP) {
          return;
        }
        timer.sleep(settings.pause());
      }
    }
  }

  private void report() {
    System.out.println(
        "so far: "
            + exits
            + ", result "
            + total.toPlainString()
            + " "
            + settings.quote()
            + ", findings "
            + journal.findings());
  }
}
