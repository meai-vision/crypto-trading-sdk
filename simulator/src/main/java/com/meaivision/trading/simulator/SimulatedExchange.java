package com.meaivision.trading.simulator;

import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.model.Balance;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.ExchangeId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A spot exchange in memory, for testing a program without network or money. The program sees the
 * same interface as with a real adapter; the test drives the market with {@link #trade} and breaks
 * things with {@link #faults}. Give it the capabilities of the exchange being imitated: a program
 * tested against one that can do everything proves nothing about one that cannot.
 */
public final class SimulatedExchange implements SpotExchange {

  private final Capabilities capabilities;
  private final Market market;
  private final Ledger ledger = new Ledger();
  private final SimulatedEvents events = new SimulatedEvents();
  private final SimulatedFaults faults = new SimulatedFaults(events);
  private final MatchingBook book;

  public SimulatedExchange() {
    this(Capabilities.ALL, Fees.STANDARD, Clock.systemUTC());
  }

  public SimulatedExchange(Capabilities capabilities, Fees fees, Clock clock) {
    this.capabilities = capabilities;
    this.market = new Market(clock);
    this.book = new MatchingBook(market, ledger, events, faults, capabilities, fees);
  }

  public void list(InstrumentRules rules) {
    market.list(rules);
  }

  public void deposit(String asset, BigDecimal amount) {
    ledger.credit(asset, amount);
  }

  /** A trade of the market; waiting orders it reaches execute. */
  public void trade(Instrument instrument, BigDecimal price, BigDecimal quantity) {
    book.trade(instrument, price, quantity);
  }

  public SimulatedFaults faults() {
    return faults;
  }

  @Override
  public ExchangeId id() {
    return ExchangeId.SIMULATED;
  }

  @Override
  public Capabilities capabilities() {
    return capabilities;
  }

  @Override
  public Instruments instruments() {
    return market;
  }

  @Override
  public SpotAccount account() {
    return new SpotAccount() {
      @Override
      public Balance balance(String asset) {
        return ledger.balance(asset);
      }

      @Override
      public List<Fill> fills(Instrument instrument, Instant since) {
        return ledger.fills(instrument, since);
      }
    };
  }

  @Override
  public SpotOrders orders() {
    return book;
  }

  @Override
  public OrderEvents events() {
    return events;
  }

  @Override
  public Optional<ProtectiveOrders> protection() {
    return capabilities.oneCancelsOther() ? Optional.of(book) : Optional.empty();
  }

  @Override
  public void close() {
    // nothing is open
  }
}
