package com.meaivision.trading.gate.spot;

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
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * Gate spot, on the spot account.
 *
 * <p>Market sales and limit orders only: Gate sizes a market buy in money. No conditional orders:
 * Gate's triggered orders cannot carry the caller's id.
 */
public final class GateSpotExchange implements SpotExchange {

  /** Gate allows ten orders a second and two hundred other calls in ten seconds. */
  private static final int REQUESTS = 10;

  private static final Duration WINDOW = Duration.ofSeconds(1);
  private static final Capabilities CAPABILITIES = new Capabilities(false, false, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final GateInstruments instruments;
  private final GateOrders orders;
  private final GateAccount account;
  private final GateOrderEvents events;
  private final ClockKeeper clockKeeper;

  private GateSpotExchange(
      GateEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler) {
    this.scheduler = scheduler;
    GateErrorMapper errors = new GateErrorMapper(this::resyncClock);
    GateSigner signer = credentials == null ? null : new GateSigner(credentials);
    GateApi api = new GateApi(transport(endpoints, signer, errors));
    this.instruments = new GateInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new GateOrders(api, instruments);
    this.account = new GateAccount(api, clock);
    this.events = new GateOrderEvents(connector, scheduler, signer, clock, instruments, orders);
  }

  /** An account at Gate, or at its test network. */
  public static GateSpotExchange open(Environment environment, ApiCredentials credentials) {
    GateEndpoints endpoints = GateEndpoints.of(environment);
    return open(
        endpoints,
        credentials,
        new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)),
        new ExecutorScheduler("gate-spot"));
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static GateSpotExchange openPublic(Environment environment) {
    return open(environment, null);
  }

  static GateSpotExchange open(
      GateEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler) {
    GateSpotExchange exchange = new GateSpotExchange(endpoints, credentials, connector, scheduler);
    // fails at once if Gate cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(
      GateEndpoints endpoints, GateSigner signer, GateErrorMapper errors) {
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
    return ExchangeId.GATE;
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
