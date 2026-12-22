package com.meaivision.trading.binance.spot;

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
 * Binance spot behind the SDK's contract. One instance per account: its clients, limits and stream
 * are shared by everything it returns.
 */
public final class BinanceSpotExchange implements SpotExchange {

  /** Binance allows 6000 a minute per address; the rest is left to whoever shares it. */
  private static final int WEIGHT_PER_MINUTE = 5000;

  private static final Duration CLOCK_CHECK = Duration.ofMinutes(30);
  private static final System.Logger LOG = System.getLogger(BinanceSpotExchange.class.getName());

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final BinanceInstruments instruments;
  private final BinanceOrders orders;
  private final BinanceAccount account;
  private final BinanceOrderEvents events;

  private BinanceSpotExchange(
      BinanceEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler) {
    this.scheduler = scheduler;
    BinanceErrorMapper errors = new BinanceErrorMapper(this::syncClockQuietly);
    BinanceSigner signer = credentials == null ? null : new BinanceSigner(credentials);
    BinanceApi api = new BinanceApi(transport(endpoints, signer, errors));
    this.instruments = new BinanceInstruments(api, Clock.systemUTC());
    this.orders = new BinanceOrders(api, clock);
    this.account = new BinanceAccount(api, orders);
    this.events =
        new BinanceOrderEvents(connector, scheduler, signer, clock, instruments, orders, errors);
  }

  /** An account at Binance, or at its test network. */
  public static BinanceSpotExchange open(Environment environment, ApiCredentials credentials) {
    BinanceEndpoints endpoints = BinanceEndpoints.of(environment);
    return open(
        endpoints,
        credentials,
        new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)),
        new ExecutorScheduler("binance-spot"));
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static BinanceSpotExchange openPublic(Environment environment) {
    return open(environment, null);
  }

  static BinanceSpotExchange open(
      BinanceEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler) {
    BinanceSpotExchange exchange =
        new BinanceSpotExchange(endpoints, credentials, connector, scheduler);
    // fails at once if Binance cannot be reached, and signed calls need its time
    try {
      exchange.clock.sync(exchange.instruments::serverTime);
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    exchange.keepClock();
    return exchange;
  }

  private HttpTransport transport(
      BinanceEndpoints endpoints, BinanceSigner signer, BinanceErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(
            endpoints.rest(),
            new WindowRateLimiter(WEIGHT_PER_MINUTE, Duration.ofMinutes(1)),
            errors);
    if (signer != null) {
      builder.signer(signer, clock);
    }
    return builder.build();
  }

  private void keepClock() {
    scheduler.schedule(
        () -> {
          syncClockQuietly();
          keepClock();
        },
        CLOCK_CHECK);
  }

  private void syncClockQuietly() {
    try {
      clock.sync(instruments::serverTime);
    } catch (SpotException e) {
      LOG.log(System.Logger.Level.WARNING, "Cannot read Binance's time: " + e.getMessage());
    }
  }

  @Override
  public ExchangeId id() {
    return ExchangeId.BINANCE;
  }

  @Override
  public Capabilities capabilities() {
    return Capabilities.ALL;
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
    return Optional.of(orders);
  }

  @Override
  public void close() {
    events.close();
    if (scheduler instanceof ExecutorScheduler executor) {
      executor.close();
    }
  }
}
