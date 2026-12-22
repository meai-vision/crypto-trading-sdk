package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The account's events from Gate's stream: one signed subscription for orders, one for trades. */
final class GateOrderEvents extends StreamedOrderEvents {

  private static final String ORDERS = "spot.orders";
  private static final String TRADES = "spot.usertrades";

  private final GateSigner signer;
  private final ServerClock serverClock;
  private final GateInstruments instruments;
  private final GateOrders orders;

  private final Set<String> subscribed = new HashSet<>();

  GateOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      GateSigner signer,
      ServerClock serverClock,
      GateInstruments instruments,
      GateOrders orders) {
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
  protected void greet(StreamConnection connection) {
    subscribed.clear();
    long time = serverClock.now().getEpochSecond();
    for (String channel : List.of(ORDERS, TRADES)) {
      connection.send(
          JsonUtils.convertToJson(
              Map.of(
                  "time",
                  time,
                  "channel",
                  channel,
                  "event",
                  "subscribe",
                  "payload",
                  List.of("!all"),
                  "auth",
                  signer.subscription(channel, time))));
    }
  }

  @Override
  public void onMessage(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    String channel = message.path("channel").asText();
    switch (message.path("event").asText()) {
      case "subscribe" -> onSubscribed(channel, message.path("error"));
      case "update" -> message.path("result").forEach(item -> onData(channel, item));
      default -> {
        // pong and the like
      }
    }
  }

  private void onSubscribed(String channel, JsonNode error) {
    if (!error.isNull() && !error.isMissingNode()) {
      refused(new AuthenticationException(channel + ": " + error.path("message").asText()));
      return;
    }
    subscribed.add(channel);
    if (subscribed.containsAll(Set.of(ORDERS, TRADES))) {
      confirmed();
    }
  }

  private void onData(String channel, JsonNode item) {
    Instrument instrument = instruments.instrument(text(item, "currency_pair"));
    if (ORDERS.equals(channel)) {
      deliver(new OrderEvent.OrderUpdated(GateOrderMapper.order(item, instrument)));
    } else if (TRADES.equals(channel)) {
      onTrade(instrument, item);
    }
  }

  /** The push of a trade says nothing of its order as a whole, so the order is read. */
  private void onTrade(Instrument instrument, JsonNode item) {
    Fill fill = GateAccount.fill(instrument, item);
    Order order =
        orders
            .byId(instrument, fill.exchangeOrderId())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Gate does not show the order of trade " + fill.tradeId() + " yet"));
    deliver(new OrderEvent.Filled(fill, order));
  }
}
