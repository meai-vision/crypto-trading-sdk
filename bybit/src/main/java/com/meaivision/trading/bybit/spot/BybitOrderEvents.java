package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.priceOrNone;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The account's events from Bybit's private stream: log in, then ask for orders and executions. */
final class BybitOrderEvents extends StreamedOrderEvents {

  /** Bybit counts its own ping message as a sign of life. */
  private static final Heartbeat PING = new Heartbeat("{\"op\":\"ping\"}", Duration.ofSeconds(20));

  private static final String ORDERS = "order.spot";
  private static final String EXECUTIONS = "execution.spot";

  private final BybitSigner signer;
  private final ServerClock serverClock;
  private final BybitInstruments instruments;
  private final BybitOrders orders;

  private StreamConnection connection;

  BybitOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      BybitSigner signer,
      ServerClock serverClock,
      BybitInstruments instruments,
      BybitOrders orders) {
    super(connector, scheduler);
    this.signer = signer;
    this.serverClock = serverClock;
    this.instruments = instruments;
    this.orders = orders;
  }

  @Override
  protected boolean hasAccount() {
    return signer != null;
  }

  @Override
  protected void greet(StreamConnection fresh) {
    connection = fresh;
    send("auth", signer.loginArguments(serverClock.now()));
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(PING);
  }

  @Override
  public void onMessage(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    if (message.has("topic")) {
      onData(message.get("topic").asText(), message.path("data"));
    } else {
      onAnswer(message);
    }
  }

  private void send(String operation, List<?> arguments) {
    connection.send(JsonUtils.convertToJson(Map.of("op", operation, "args", arguments)));
  }

  private void onAnswer(JsonNode answer) {
    String operation = answer.path("op").asText();
    if (!"auth".equals(operation) && !"subscribe".equals(operation)) {
      return;
    }
    if (!answer.path("success").asBoolean()) {
      refused(new AuthenticationException(operation + ": " + answer.path("ret_msg").asText()));
    } else if ("auth".equals(operation)) {
      send("subscribe", List.of(ORDERS, EXECUTIONS));
    } else {
      confirmed();
    }
  }

  private void onData(String topic, JsonNode data) {
    for (JsonNode item : data) {
      if (!BybitOrderMapper.CATEGORY.equals(item.path("category").asText())) {
        continue;
      }
      if (topic.startsWith("order")) {
        deliver(new OrderEvent.OrderUpdated(order(item)));
      } else if ("Trade".equals(item.path("execType").asText("Trade"))) {
        onExecution(item);
      }
    }
  }

  private Order order(JsonNode item) {
    Instrument instrument = instruments.instrument(text(item, "symbol"));
    Trigger known = orders.triggerOf(BybitOrderMapper.clientId(item));
    return BybitOrderMapper.order(item, instrument, known == null ? null : known.direction());
  }

  /** An execution carries the order's figures, so the fill does not wait for the order's event. */
  private void onExecution(JsonNode item) {
    Instrument instrument = instruments.instrument(text(item, "symbol"));
    Fill fill = BybitAccount.fill(instrument, item);
    BigDecimal quantity = number(item, "orderQty");
    BigDecimal left = number(item, "leavesQty");
    SpotOrderType type =
        "Market".equals(text(item, "orderType")) ? SpotOrderType.MARKET : SpotOrderType.LIMIT;
    Order order =
        new Order(
            instrument,
            fill.clientOrderId(),
            fill.exchangeOrderId(),
            fill.side(),
            type,
            quantity,
            type == SpotOrderType.MARKET ? null : priceOrNone(item, "orderPrice"),
            orders.triggerOf(fill.clientOrderId()),
            quantity.subtract(left),
            left.signum() == 0 ? SpotOrderStatus.FILLED : SpotOrderStatus.PARTIALLY_FILLED,
            fill.time());
    deliver(new OrderEvent.Filled(fill, order));
  }
}
