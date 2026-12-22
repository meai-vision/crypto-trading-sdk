package com.meaivision.trading.soak;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.simulator.Fees;
import com.meaivision.trading.simulator.SimulatedExchange;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The run against the simulator: time passes and the market moves only when the program waits. */
class SoakRunnerTest {

  private static final Instrument BTC = new Instrument("BTC", "USDT");
  private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

  @TempDir private Path home;

  private final ScriptedTimer timer = new ScriptedTimer();
  private final SimulatedExchange exchange =
      new SimulatedExchange(Capabilities.ALL, Fees.STANDARD, timer.clock());
  private BigDecimal price = new BigDecimal("100");
  private Journal journal;
  private SoakRunner runner;

  @BeforeEach
  void start() {
    exchange.list(
        new InstrumentRules(
            BTC,
            new BigDecimal("0.01"),
            new BigDecimal("0.00001"),
            new BigDecimal("0.00001"),
            new BigDecimal("5"),
            TradingStatus.TRADING));
    exchange.deposit("USDT", new BigDecimal("1000"));
    trade("100", "1");
    journal = new FileJournal(home.resolve("journal.jsonl"));
    SoakSettings settings = SoakSettings.load(home.resolve("no-such-file.yml"));
    runner = new SoakRunner(exchange, instrument -> price, settings, journal, timer);
    runner.connect();
  }

  @Test
  void aCycleEndsAtItsTake() throws IOException {
    timer.after(Duration.ofMinutes(1), () -> trade("101", "1"));

    runner.cycle(EntryKind.MARKET);

    assertFinished("TAKE");
    assertEquals(0, journal.findings(), this::journalText);
    assertNothingIsLeft();
  }

  @Test
  void theResultCountsTheCoinsThatStay() throws IOException {
    // at this price the fee leaves a quantity between two steps
    trade("97.3", "1");
    timer.after(Duration.ofMinutes(1), () -> trade("99", "1"));

    runner.cycle(EntryKind.MARKET);

    BigDecimal coins = exchange.account().balance("BTC").total();
    BigDecimal worth = exchange.account().balance("USDT").total().add(coins.multiply(price));
    var result = Pattern.compile("\"result\":\"([^\"]+)\"").matcher(journalText());
    assertTrue(coins.signum() > 0, "the fee should leave a remainder");
    assertTrue(result.find(), this::journalText);
    assertEquals(
        0,
        worth.subtract(new BigDecimal("1000")).compareTo(new BigDecimal(result.group(1))),
        this::journalText);
  }

  @Test
  void aCycleEndsAtItsStop() throws IOException {
    timer.after(Duration.ofMinutes(1), () -> trade("99", "1"));

    runner.cycle(EntryKind.MARKET);

    assertFinished("STOP");
    assertEquals(0, journal.findings(), this::journalText);
    assertNothingIsLeft();
  }

  @Test
  void aCycleThatReachesNeitherIsSoldWhenItsTimeIsUp() throws IOException {
    runner.cycle(EntryKind.MARKET);

    assertFinished("TIMED_OUT");
    assertEquals(0, journal.findings(), this::journalText);
    assertNothingIsLeft();
  }

  @Test
  void anEntryWhoseTriggerIsNotReachedBuysNothing() throws IOException {
    runner.cycle(EntryKind.ON_DIP);

    assertFinished("NOT_ENTERED");
    assertTrue(exchange.account().fills(BTC, START).isEmpty());
    assertNothingIsLeft();
  }

  @Test
  void aConditionalEntryBuysWhenThePriceRises() throws IOException {
    timer.after(Duration.ofMinutes(1), () -> trade("100.1", "1"));
    timer.after(Duration.ofMinutes(2), () -> trade("101", "1"));

    runner.cycle(EntryKind.ON_RISE);

    assertFinished("TAKE");
    assertNothingIsLeft();
  }

  @Test
  void aLostAnswerToTheEntryDoesNotBuyTwice() throws IOException {
    exchange.faults().loseNextAnswer();

    runner.cycle(EntryKind.MARKET);

    assertTrue(journalText().contains("outcome of an order was unknown"), this::journalText);
    assertEquals(1, fills(Side.BUY).size());
    assertNothingIsLeft();
  }

  @Test
  void aTakeFilledInPartLeavesNothingUnsold() throws IOException {
    timer.after(Duration.ofMinutes(1), () -> trade("101", "0.01"));

    runner.cycle(EntryKind.MARKET);

    assertFinished("TAKE_IN_PART");
    assertEquals(2, fills(Side.SELL).size(), this::journalText);
    assertNothingIsLeft();
  }

  @Test
  void theTakeAndStopAreAcceptedWhenTheLastPriceIsAwayFromThePurchase() throws IOException {
    timer.after(
        Duration.ofMinutes(1),
        () -> {
          trade("100.1", "1");
          trade("99.5", "1");
        });
    timer.after(Duration.ofMinutes(2), () -> trade("101", "1"));

    runner.cycle(EntryKind.ON_RISE);

    assertFinished("TAKE");
    assertEquals(0, journal.findings(), this::journalText);
    assertNothingIsLeft();
  }

  @Test
  void refusedProtectionIsSoldAtOnce() throws IOException {
    timer.after(
        Duration.ofMinutes(1),
        () -> {
          trade("99.9", "1");
          exchange.faults().rejectNextOrder("the stop would trigger at once");
        });

    runner.cycle(EntryKind.ON_DIP);

    assertFinished("PROTECTION_REFUSED");
    assertNothingIsLeft();
  }

  @Test
  void aStopRequestSellsWhatIsHeld() throws IOException {
    timer.after(Duration.ofMinutes(1), timer::requestStop);

    runner.cycle(EntryKind.MARKET);

    assertFinished("STOPPED");
    assertNothingIsLeft();
  }

  @Test
  void aStopRequestEndsTheRunWithoutSittingOutThePause() {
    timer.after(Duration.ofMinutes(1), timer::requestStop);

    runner.run();

    assertTrue(timer.now().isBefore(START.plus(Duration.ofMinutes(2))), () -> "" + timer.now());
  }

  @Test
  void aCycleLeftUnfinishedIsSoldOnTheNextStart() throws IOException {
    Cycle crashed = new Cycle("crashed", EntryKind.MARKET, START);
    journal.cycleStarted(crashed);
    exchange
        .orders()
        .place(NewOrder.market(BTC, Side.BUY, new BigDecimal("0.15"), crashed.buyId()));

    runner.recover();

    assertFinished("RECOVERED");
    assertTrue(journal.unfinished().isEmpty());
    assertNothingIsLeft();
  }

  @Test
  void fillsTheStreamNeverBroughtAreReported() throws IOException {
    timer.after(
        Duration.ofMinutes(1),
        () -> {
          exchange.faults().disconnect();
          trade("101", "1");
        });

    runner.cycle(EntryKind.MARKET);

    assertFinished("TAKE");
    assertTrue(journalText().contains("fills never arrived as events"), this::journalText);
  }

  private void trade(String at, String quantity) {
    price = new BigDecimal(at);
    exchange.trade(BTC, price, new BigDecimal(quantity));
  }

  private List<Fill> fills(Side side) {
    return exchange.account().fills(BTC, START).stream()
        .filter(fill -> fill.side() == side)
        .toList();
  }

  private void assertFinished(String exit) throws IOException {
    assertTrue(journalText().contains("\"exit\":\"" + exit + "\""), this::journalText);
  }

  private void assertNothingIsLeft() {
    assertTrue(exchange.orders().open(BTC).isEmpty());
    BigDecimal coins = exchange.account().balance("BTC").total();
    assertTrue(coins.compareTo(new BigDecimal("0.001")) < 0, () -> "coins left: " + coins);
  }

  private String journalText() {
    try {
      return Files.readString(home.resolve("journal.jsonl"));
    } catch (IOException e) {
      return e.toString();
    }
  }

  /** A clock that moves only when somebody sleeps, and runs what was due meanwhile. */
  private static final class ScriptedTimer implements Timer {

    private final java.util.TreeMap<Instant, Runnable> script = new java.util.TreeMap<>();
    private Instant now = START;
    private boolean stop;

    void after(Duration delay, Runnable step) {
      script.put(START.plus(delay), step);
    }

    void requestStop() {
      stop = true;
    }

    @Override
    public Instant now() {
      return now;
    }

    @Override
    public void sleep(Duration duration) {
      now = now.plus(duration);
      while (!script.isEmpty() && !script.firstKey().isAfter(now)) {
        script.pollFirstEntry().getValue().run();
      }
    }

    @Override
    public boolean stopRequested() {
      return stop;
    }

    Clock clock() {
      return new Clock() {
        @Override
        public Instant instant() {
          return now;
        }

        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }
      };
    }
  }
}
