package com.meaivision.trading.bybit.spot;

import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotAccount;
import com.meaivision.trading.base.spot.SpotExchange;
import com.meaivision.trading.base.spot.SpotOrders;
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
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Bybit spot on a Unified Trading Account.
 *
 * <p>Bybit offers no pair of a take and a stop for coins already held, so {@link #protection} is
 * empty: a program either rests a take or waits with a stop, or watches the price itself.
 */
public final class BybitSpotExchange implements SpotExchange {

  /** Bybit allows 600 requests in five seconds from one address; some are left for others. */
  private static final int REQUESTS = 500;

  private static final Duration WINDOW = Duration.ofSeconds(5);
  private static final Capabilities CAPABILITIES = new Capabilities(true, true, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final BybitInstruments instruments;
  private final BybitOrders orders;
  private final BybitAccount account;
  private final BybitOrderEvents events;
  private final ClockKeeper clockKeeper;

  private BybitSpotExchange(
      BybitEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    BybitErrorMapper errors = new BybitErrorMapper(this::resyncClock);
    BybitSigner signer = credentials == null ? null : new BybitSigner(credentials);
    BybitApi api = new BybitApi(transport(endpoints, signer, errors), errors);
    this.instruments = new BybitInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new BybitOrders(api, instruments, pause);
    this.account = new BybitAccount(api, clock);
    this.events = new BybitOrderEvents(connector, scheduler, signer, clock, instruments, orders);
  }

  public static BybitSpotExchange open(Environment environment, ApiCredentials credentials) {
    BybitEndpoints endpoints = BybitEndpoints.of(environment);
    return open(
        endpoints,
        credentials,
        new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)),
        new ExecutorScheduler("bybit-spot"),
        Pauses::sleep);
  }

  public static BybitSpotExchange openPublic(Environment environment) {
    return open(environment, null);
  }

  static BybitSpotExchange open(
      BybitEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    BybitSpotExchange exchange =
        new BybitSpotExchange(endpoints, credentials, connector, scheduler, pause);
    // fails at once if Bybit cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(
      BybitEndpoints endpoints, BybitSigner signer, BybitErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(endpoints.rest(), new WindowRateLimiter(REQUESTS, WINDOW), errors);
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
    return ExchangeId.BYBIT;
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
