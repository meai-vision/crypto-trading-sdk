package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.ProtectiveOrders;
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
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * KuCoin spot, on the high frequency order endpoints.
 *
 * <p><b>Real money only:</b> KuCoin has no test network. Conditional orders are not offered: KuCoin
 * does not document which order a fired stop becomes, so a program could not tell whether its stop
 * was carried out.
 */
public final class KucoinSpotExchange implements SpotExchange {

  private static final URI REST = URI.create("https://api.kucoin.com");

  /** Well under KuCoin's allowance for the spot resource pool. */
  private static final int REQUESTS = 100;

  private static final Duration WINDOW = Duration.ofSeconds(3);
  private static final Capabilities CAPABILITIES = new Capabilities(false, false, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final KucoinApi api;
  private final KucoinInstruments instruments;
  private final KucoinOrders orders;
  private final KucoinAccount account;
  private final KucoinOrderEvents events;
  private final ClockKeeper clockKeeper;

  private KucoinSpotExchange(
      URI rest,
      ApiCredentials credentials,
      Function<Supplier<URI>, StreamConnector> socket,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    KucoinErrorMapper errors = new KucoinErrorMapper(this::resyncClock);
    KucoinSigner signer = credentials == null ? null : new KucoinSigner(credentials);
    this.api = new KucoinApi(transport(rest, signer, errors), errors);
    this.instruments = new KucoinInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new KucoinOrders(api, instruments, pause);
    this.account = new KucoinAccount(api, orders, clock);
    this.events =
        new KucoinOrderEvents(
            new KucoinStreamConnector(socket.apply(this::streamAddress)),
            scheduler,
            signer != null,
            instruments,
            orders,
            account,
            pause);
  }

  /**
   * An account at KuCoin.
   *
   * @throws NotSupportedException for {@link Environment#TEST}: nothing is done with real money on
   *     behalf of a program that asked for play money
   */
  public static KucoinSpotExchange open(Environment environment, ApiCredentials credentials) {
    if (environment != Environment.PRODUCTION) {
      throw new NotSupportedException("KuCoin has no test network");
    }
    return open(
        REST,
        credentials,
        address -> new JdkStreamConnector(address, Duration.ofSeconds(10)),
        new ExecutorScheduler("kucoin-spot"),
        Pauses::sleep);
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static KucoinSpotExchange openPublic() {
    return open(Environment.PRODUCTION, null);
  }

  static KucoinSpotExchange open(
      URI rest,
      ApiCredentials credentials,
      Function<Supplier<URI>, StreamConnector> socket,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    KucoinSpotExchange exchange =
        new KucoinSpotExchange(rest, credentials, socket, scheduler, pause);
    // fails at once if KuCoin cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(URI rest, KucoinSigner signer, KucoinErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(rest, new WindowRateLimiter(REQUESTS, WINDOW), errors);
    if (signer != null) {
      builder.signer(signer, clock);
    }
    return builder.build();
  }

  /** KuCoin hands out the stream's address, with a token, for each connection. */
  private URI streamAddress() {
    JsonNode token = api.post("/api/v1/bullet-private", null, data -> data);
    String endpoint = text(token.path("instanceServers").path(0), "endpoint");
    return URI.create(
        endpoint + "?token=" + text(token, "token") + "&connectId=" + UUID.randomUUID());
  }

  /** The error mapper is built before the clock keeper is, hence the indirection. */
  private void resyncClock() {
    clockKeeper.resyncQuietly();
  }

  @Override
  public ExchangeId id() {
    return ExchangeId.KUCOIN;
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
