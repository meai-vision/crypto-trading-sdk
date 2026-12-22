package com.meaivision.trading.bitget.spot;

import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.ExchangeId;
import com.meaivision.trading.base.transport.http.ClockKeeper;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.transport.http.JdkHttpTransport;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.http.WindowRateLimiter;
import com.meaivision.trading.base.transport.stream.ExecutorScheduler;
import com.meaivision.trading.base.transport.stream.JdkStreamConnector;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.Pauses;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Bitget spot on a classic account.
 *
 * <p><b>Real money only here:</b> Bitget's demo trading is not confirmed for spot, so it is not
 * offered. Market sales and limit orders only: Bitget sizes a market buy in money. Conditional
 * orders are not offered, as the order a fired one becomes is not documented.
 */
public final class BitgetSpotExchange implements SpotExchange {

  private static final URI REST = URI.create("https://api.bitget.com");
  private static final URI STREAM = URI.create("wss://ws.bitget.com/v2/ws/private");

  /** Bitget allows ten orders a second per account and twenty public calls per address. */
  private static final int REQUESTS = 10;

  private static final Duration WINDOW = Duration.ofSeconds(1);
  private static final Capabilities CAPABILITIES = new Capabilities(false, false, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final BitgetInstruments instruments;
  private final BitgetOrders orders;
  private final BitgetAccount account;
  private final BitgetOrderEvents events;
  private final ClockKeeper clockKeeper;

  private BitgetSpotExchange(
      URI rest,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    BitgetErrorMapper errors = new BitgetErrorMapper(this::resyncClock);
    BitgetSigner signer = credentials == null ? null : new BitgetSigner(credentials);
    BitgetApi api = new BitgetApi(transport(rest, signer, errors), errors);
    this.instruments = new BitgetInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new BitgetOrders(api, instruments, pause);
    this.account = new BitgetAccount(api, orders);
    this.events =
        new BitgetOrderEvents(
            connector,
            scheduler,
            signer,
            clock,
            errors,
            instruments,
            orders,
            account,
            new ReadBack(pause));
  }

  /**
   * An account at Bitget.
   *
   * @throws NotSupportedException for {@link Environment#TEST}: nothing is done with real money on
   *     behalf of a program that asked for play money
   */
  public static BitgetSpotExchange open(Environment environment, ApiCredentials credentials) {
    if (environment != Environment.PRODUCTION) {
      throw new NotSupportedException("Bitget's demo trading is not confirmed for spot");
    }
    return open(
        REST,
        credentials,
        new JdkStreamConnector(STREAM, Duration.ofSeconds(10)),
        new ExecutorScheduler("bitget-spot"),
        Pauses::sleep);
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static BitgetSpotExchange openPublic() {
    return open(Environment.PRODUCTION, null);
  }

  static BitgetSpotExchange open(
      URI rest,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    BitgetSpotExchange exchange =
        new BitgetSpotExchange(rest, credentials, connector, scheduler, pause);
    // fails at once if Bitget cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(URI rest, BitgetSigner signer, BitgetErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(rest, new WindowRateLimiter(REQUESTS, WINDOW), errors);
    if (signer != null) {
      builder.signer(signer, clock);
    }
    return builder.build();
  }

  /** The error mapper is built before the clock keeper is, hence the indirection. */
  private void resyncClock() {
    clockKeeper.resyncQuietly();
  }

  @Override
  public ExchangeId id() {
    return ExchangeId.BITGET;
  }

  @Override
  public Capabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public Instruments instruments() {
    return instruments;
  }

  @Override
  public SpotAccount account() {
    return account;
  }

  @Override
  public SpotOrders orders() {
    return orders;
  }

  @Override
  public OrderEvents events() {
    return events;
  }

  @Override
  public Optional<ProtectiveOrders> protection() {
    return Optional.empty();
  }

  @Override
  public void close() {
    events.close();
    if (scheduler instanceof ExecutorScheduler executor) {
      executor.close();
    }
  }
}
