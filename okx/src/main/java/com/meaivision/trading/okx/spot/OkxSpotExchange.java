package com.meaivision.trading.okx.spot;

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
 * OKX spot on a trading account in Spot mode.
 *
 * <p>OKX does offer a take and a stop as one order, but under a single client id, while the SDK
 * names each of the two; until the SDK can say that, {@link #protection} is empty here.
 */
public final class OkxSpotExchange implements SpotExchange {

  /** OKX limits each call by itself; this keeps a program under the usual ones. */
  private static final int REQUESTS = 40;

  private static final Duration WINDOW = Duration.ofSeconds(2);
  private static final Capabilities CAPABILITIES = new Capabilities(true, true, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final OkxInstruments instruments;
  private final OkxOrders orders;
  private final OkxAccount account;
  private final OkxOrderEvents events;
  private final ClockKeeper clockKeeper;

  private OkxSpotExchange(
      OkxEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    OkxErrorMapper errors = new OkxErrorMapper(this::resyncClock);
    OkxSigner signer = credentials == null ? null : new OkxSigner(credentials);
    OkxApi api = new OkxApi(transport(endpoints, signer, errors), errors, endpoints.demo());
    this.instruments = new OkxInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    OkxAlgoOrders algos = new OkxAlgoOrders(api, instruments);
    this.orders = new OkxOrders(api, instruments, algos, pause);
    this.account = new OkxAccount(api, algos);
    this.events =
        new OkxOrderEvents(connector, scheduler, signer, errors, clock, instruments, algos);
  }

  /** An account at OKX, or at its demo trading, which has keys of its own. */
  public static OkxSpotExchange open(Environment environment, ApiCredentials credentials) {
    OkxEndpoints endpoints = OkxEndpoints.of(environment);
    return open(
        endpoints,
        credentials,
        new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)),
        new ExecutorScheduler("okx-spot"),
        Pauses::sleep);
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static OkxSpotExchange openPublic(Environment environment) {
    return open(environment, null);
  }

  static OkxSpotExchange open(
      OkxEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    OkxSpotExchange exchange =
        new OkxSpotExchange(endpoints, credentials, connector, scheduler, pause);
    // fails at once if OKX cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(OkxEndpoints endpoints, OkxSigner signer, OkxErrorMapper errors) {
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
    return ExchangeId.OKX;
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
