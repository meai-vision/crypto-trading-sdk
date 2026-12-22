package com.meaivision.trading.mexc.spot;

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
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * MEXC spot.
 *
 * <p><b>Real money only:</b> MEXC has no test network. Its API places no conditional orders, so
 * there is no stop on the exchange: a program watches the price and sells itself.
 */
public final class MexcSpotExchange implements SpotExchange {

  private static final URI REST = URI.create("https://api.mexc.com");
  private static final String STREAM = "wss://wbs-api.mexc.com/ws";

  /** MEXC allows 300 of weight in ten seconds from an address; some are left for others. */
  private static final int WEIGHT = 250;

  private static final Duration WINDOW = Duration.ofSeconds(10);
  private static final Capabilities CAPABILITIES = new Capabilities(false, false, false, false);

  private final ServerClock clock = new ServerClock();
  private final Scheduler scheduler;
  private final MexcInstruments instruments;
  private final MexcOrders orders;
  private final MexcAccount account;
  private final MexcOrderEvents events;
  private final ClockKeeper clockKeeper;

  private MexcSpotExchange(
      URI rest,
      ApiCredentials credentials,
      Function<Supplier<URI>, StreamConnector> socket,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    this.scheduler = scheduler;
    MexcErrorMapper errors = new MexcErrorMapper(this::resyncClock);
    MexcSigner signer = credentials == null ? null : new MexcSigner(credentials);
    MexcApi api = new MexcApi(transport(rest, signer, errors), errors);
    this.instruments = new MexcInstruments(api, Clock.systemUTC());
    this.clockKeeper = new ClockKeeper(clock, instruments::serverTime, scheduler);
    this.orders = new MexcOrders(api, instruments, pause);
    this.account = new MexcAccount(api, orders, clock);
    MexcListenKey listenKey = new MexcListenKey(api, scheduler);
    this.events =
        new MexcOrderEvents(
            socket.apply(() -> URI.create(STREAM + "?listenKey=" + listenKey.current())),
            scheduler,
            signer != null,
            instruments,
            orders,
            new ReadBack(pause));
  }

  /**
   * An account at MEXC.
   *
   * @throws NotSupportedException for {@link Environment#TEST}: nothing is done with real money on
   *     behalf of a program that asked for play money
   */
  public static MexcSpotExchange open(Environment environment, ApiCredentials credentials) {
    if (environment != Environment.PRODUCTION) {
      throw new NotSupportedException("MEXC has no test network");
    }
    return open(
        REST,
        credentials,
        address -> new JdkStreamConnector(address, Duration.ofSeconds(10)),
        new ExecutorScheduler("mexc-spot"),
        Pauses::sleep);
  }

  /** Public data only: no keys, so no account, orders or events. */
  public static MexcSpotExchange openPublic() {
    return open(Environment.PRODUCTION, null);
  }

  static MexcSpotExchange open(
      URI rest,
      ApiCredentials credentials,
      Function<Supplier<URI>, StreamConnector> socket,
      Scheduler scheduler,
      Consumer<Duration> pause) {
    MexcSpotExchange exchange = new MexcSpotExchange(rest, credentials, socket, scheduler, pause);
    // fails at once if MEXC cannot be reached, and signed calls need its time
    try {
      exchange.clockKeeper.start();
    } catch (SpotException e) {
      exchange.close();
      throw e;
    }
    return exchange;
  }

  private HttpTransport transport(URI rest, MexcSigner signer, MexcErrorMapper errors) {
    JdkHttpTransport.Builder builder =
        JdkHttpTransport.to(rest, new WindowRateLimiter(WEIGHT, WINDOW), errors);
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
    return ExchangeId.MEXC;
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
