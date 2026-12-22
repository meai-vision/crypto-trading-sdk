package com.meaivision.trading.whitebit.spot;

import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.ReadBack;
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
import com.meaivision.trading.base.util.JsonFields;
import com.meaivision.trading.base.util.Pauses;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * WhiteBIT spot, on the trading balance.
 *
 * <p>Conditional orders work as stops only: a sale when the price falls, a limit purchase when it
 * rises. There is no one-cancels-other on spot.
 */
public final class WhitebitSpotExchange implements SpotExchange {

  /** Well inside WhiteBIT's ten thousand calls in ten seconds. */
  private static final int REQUESTS = 100;

  private static final Duration WINDOW = Duration.ofSeconds(1);
  private static final Capabilities CAPABILITIES = new Capabilities(true, true, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final WhitebitInstruments instruments;
  private final WhitebitOrders orders;
  private final WhitebitAccount account;
  private final WhitebitOrderEvents events;
  private final ClockKeeper clockKeeper;

  private WhitebitSpotExchange(
      WhitebitEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    WhitebitErrorMapper errors = new WhitebitErrorMapper(this::resyncClock);
    WhitebitApi api = new WhitebitApi(transport(endpoints, credentials, errors));
    this.instruments = new WhitebitInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new WhitebitOrders(api, instruments, new ReadBack(pause));
    this.account = new WhitebitAccount(api, clock);
    this.events =
        new WhitebitOrderEvents(
            connector,
            scheduler,
            () ->
                api.query(
                    "/api/v4/profile/websocket_token",
                    Map.of(),
                    answer -> JsonFields.text(answer, "websocket_token")),
            credentials != null,
            instruments,
            orders);
  }

  /** An account at WhiteBIT. There is no test network: this is real money. */
  public static WhitebitSpotExchange open(Environment environment, ApiCredentials credentials) {
    WhitebitEndpoints endpoints = WhitebitEndpoints.of(environment);
    return open(
        endpoints,
        credentials,
        new JdkStreamConnector(endpoints.webSocket(), Duration.ofSeconds(10)),
        new ExecutorScheduler("whitebit-spot"),
        Pauses::sleep);
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static WhitebitSpotExchange openPublic() {
    return open(Environment.PRODUCTION, null);
  }

  static WhitebitSpotExchange open(
      WhitebitEndpoints endpoints,
      ApiCredentials credentials,
      StreamConnector connector,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    WhitebitSpotExchange exchange =
        new WhitebitSpotExchange(endpoints, credentials, connector, scheduler, pause);
    // fails at once if WhiteBIT cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(
      WhitebitEndpoints endpoints, ApiCredentials credentials, WhitebitErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(endpoints.rest(), new WindowRateLimiter(REQUESTS, WINDOW), errors);
    if (credentials != null) {
      builder.signer(new WhitebitSigner(credentials), clock);
    }
    return builder.build();
  }

  /** The error mapper is built before the clock keeper is, hence the indirection. */
  private void resyncClock() {
    clockKeeper.resyncQuietly();
  }

  @Override
  public ExchangeId id() {
    return ExchangeId.WHITEBIT;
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
