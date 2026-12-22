package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.priceOrNone;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonFields;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.LinkedHashMap;
import java.util.Map;

/** The account's events over Binance's WebSocket API, subscribed with a signed request. */
final class BinanceOrderEvents extends StreamedOrderEvents {

  private final BinanceSigner signer;
  private final ServerClock serverClock;
  private final BinanceInstruments instruments;
  private final BinanceOrders orders;
  private final BinanceErrorMapper errors;

  private int subscriptions;

  BinanceOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      BinanceSigner signer,
      ServerClock serverClock,
      BinanceInstruments instruments,
      BinanceOrders orders,
      BinanceErrorMapper errors) {
    super(connector, scheduler);
    this.signer = signer;
    this.serverClock = serverClock;
    this.instruments = instruments;
    this.orders = orders;
    this.errors = errors;
  }

  @Override
  protected boolean hasAccount() {
    return signer != null;
  }

  @Override
  protected void greet(StreamConnection connection) {
    connection.send(subscription(++subscriptions));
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
      confirmed();
      return;
    }
    JsonNode error = answer.path("error");
    refused(
        errors.map(
            false, error.path("code").asInt(), "subscription: " + error.path("msg").asText()));
  }

  private void onEvent(JsonNode event) {
    switch (event.path("e").asText()) {
      case "executionReport" -> onExecution(event);
      case "eventStreamTerminated", "serverShutdown" -> reconnect("Binance ended the stream");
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
    deliver(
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
        JsonFields.time(event, "T"));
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
        JsonFields.time(event, "T"));
  }
}
