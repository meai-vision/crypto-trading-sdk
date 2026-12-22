package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.binance.spot.BinanceJson.number;
import static com.meaivision.trading.binance.spot.BinanceJson.priceOrNone;
import static com.meaivision.trading.binance.spot.BinanceJson.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.OrderEvents;
import com.meaivision.trading.base.spot.OrderListeners;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.ReconnectingStream;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamListener;
import com.meaivision.trading.base.transport.stream.StreamPolicy;
import com.meaivision.trading.base.util.JsonUtils;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The account's events over Binance's WebSocket API, subscribed with a signed request. The stream
 * opens with the first subscriber. Everything but {@link #subscribe} runs on the stream's thread.
 */
final class BinanceOrderEvents implements OrderEvents, StreamListener, AutoCloseable {

  /** A subscription Binance never answered would leave a healthy looking, silent connection. */
  private static final Duration CONFIRMATION = Duration.ofSeconds(10);

  private final OrderListeners listeners = new OrderListeners();
  private final BinanceSigner signer;
  private final ServerClock serverClock;
  private final BinanceInstruments instruments;
  private final BinanceOrders orders;
  private final BinanceErrorMapper errors;
  private final Scheduler scheduler;
  private final ReconnectingStream stream;

  private boolean started;
  private boolean live;
  private int attempt;

  BinanceOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      BinanceSigner signer,
      ServerClock serverClock,
      BinanceInstruments instruments,
      BinanceOrders orders,
      BinanceErrorMapper errors) {
    this.signer = signer;
    this.serverClock = serverClock;
    this.instruments = instruments;
    this.orders = orders;
    this.errors = errors;
    this.scheduler = scheduler;
    this.stream =
        new ReconnectingStream(connector, this, StreamPolicy.DEFAULT, scheduler, Clock.systemUTC());
  }

  @Override
  public Subscription subscribe(OrderEventListener listener) {
    if (signer == null) {
      throw new IllegalStateException("No keys were given, there are no account events");
    }
    Subscription subscription = listeners.add(listener);
    scheduler.execute(() -> welcome(listener));
    return subscription;
  }

  private void welcome(OrderEventListener listener) {
    if (!started) {
      started = true;
      stream.start();
    } else if (live) {
      listeners.deliver(listener, new OrderEvent.Resynced());
    }
  }

  @Override
  public void onConnected(StreamConnection connection, boolean again) {
    int mine = ++attempt;
    live = false;
    connection.send(subscription(mine));
    scheduler.schedule(
        () -> {
          if (!live && mine == attempt) {
            stream.reconnect("the subscription was not confirmed");
          }
        },
        CONFIRMATION);
  }

  private String subscription(int id) {
    Map<String, Object> parameters =
        new LinkedHashMap<>(signer.webSocketParameters(serverClock.now()));
    parameters.computeIfPresent("timestamp", (name, value) -> Long.valueOf((String) value));
    parameters.computeIfPresent("recvWindow", (name, value) -> Long.valueOf((String) value));
    return JsonUtils.convertToJson(
        Map.of(
            "id",
            "subscribe" + id,
            "method",
            "userDataStream.subscribe.signature",
            "params",
            parameters));
  }

  @Override
  public void onMessage(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    if (message.has("event")) {
      onEvent(message.get("event"));
    } else if (message.has("status")) {
      onAnswer(message);
    }
  }

  private void onAnswer(JsonNode answer) {
    if (answer.path("status").asInt() == 200) {
      live = true;
      listeners.deliver(new OrderEvent.Resynced());
      return;
    }
    JsonNode error = answer.path("error");
    listeners.fail(
        errors.map(
            false, error.path("code").asInt(), "subscription: " + error.path("msg").asText()));
    stream.reconnect("the subscription was refused");
  }

  private void onEvent(JsonNode event) {
    switch (event.path("e").asText()) {
      case "executionReport" -> onExecution(event);
      case "eventStreamTerminated", "serverShutdown" ->
          stream.reconnect("Binance ended the stream");
      default -> {
        // balances and lists: nothing the order events need
      }
    }
  }

  private void onExecution(JsonNode event) {
    Instrument instrument = instruments.instrument(text(event, "s"));
    Order order = order(event, instrument);
    orders.remember(order.exchangeOrderId(), order.clientOrderId());
    boolean traded = "TRADE".equals(text(event, "x"));
    listeners.deliver(
        traded
            ? new OrderEvent.Filled(fill(event, order), order)
            : new OrderEvent.OrderUpdated(order));
  }

  private static Order order(JsonNode event, Instrument instrument) {
    Side side = Side.valueOf(text(event, "S"));
    String type = text(event, "o");
    // after a cancellation "c" names the cancel request and "C" the order
    String original = event.path("C").asText("");
    String id = original.isEmpty() ? text(event, "c") : original;
    return new Order(
        instrument,
        new ClientOrderId(id),
        text(event, "i"),
        side,
        BinanceOrderMapper.sdkType(type),
        number(event, "q"),
        priceOrNone(event, "p"),
        BinanceOrderMapper.trigger(type, side, priceOrNone(event, "P")),
        number(event, "z"),
        BinanceOrderMapper.status(text(event, "X")),
        BinanceJson.time(event, "T"));
  }

  private static Fill fill(JsonNode event, Order order) {
    JsonNode feeAsset = event.get("N");
    return new Fill(
        order.instrument(),
        text(event, "t"),
        order.clientOrderId(),
        order.exchangeOrderId(),
        order.side(),
        number(event, "L"),
        number(event, "l"),
        number(event, "n"),
        // no asset is named when nothing was charged
        feeAsset == null || feeAsset.isNull() ? order.instrument().quote() : feeAsset.asText(),
        BinanceJson.time(event, "T"));
  }

  @Override
  public void onDisconnected(String reason) {
    if (live) {
      live = false;
      listeners.deliver(new OrderEvent.Disconnected(reason));
    }
  }

  @Override
  public void onFailure(Throwable failure) {
    listeners.fail(failure);
  }

  @Override
  public void close() {
    stream.close();
  }
}
