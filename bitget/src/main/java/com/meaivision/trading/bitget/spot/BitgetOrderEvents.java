package com.meaivision.trading.bitget.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The account's events from Bitget's private stream: log in, then ask for orders and trades. */
final class BitgetOrderEvents extends StreamedOrderEvents {

  /** Bitget closes a connection that has not pinged for two minutes; this is its advised pace. */
  private static final Heartbeat PING = new Heartbeat("ping", Duration.ofSeconds(25));

  private static final String PONG = "pong";
  private static final String ORDERS = "orders";
  private static final String FILLS = "fill";

  private final BitgetSigner signer;
  private final ServerClock serverClock;
  private final BitgetErrorMapper errors;
  private final BitgetInstruments instruments;
  private final BitgetOrders orders;
  private final BitgetAccount account;
  private final ReadBack readBack;

  private final Set<String> subscribed = new HashSet<>();
  private StreamConnection connection;

  BitgetOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      BitgetSigner signer,
      ServerClock serverClock,
      BitgetErrorMapper errors,
      BitgetInstruments instruments,
      BitgetOrders orders,
      BitgetAccount account,
      ReadBack readBack) {
    super(connector, scheduler);
    this.signer = signer;
    this.serverClock = serverClock;
    this.errors = errors;
    this.instruments = instruments;
    this.orders = orders;
    this.account = account;
    this.readBack = readBack;
  }

  @Override
  protected boolean hasAccount() {
    return signer != null;
  }

  @Override
  protected void greet(StreamConnection fresh) {
    connection = fresh;
    subscribed.clear();
    send("login", List.of(signer.login(serverClock.now())));
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(PING);
  }

  @Override
  public void onMessage(String text) {
    if (PONG.equals(text)) {
      return;
    }
    JsonNode message = JsonUtils.convertToJsonTree(text);
    if (message.has("event")) {
      onNotice(message);
    } else {
      onData(message.path("arg"), message.path("data"));
    }
  }

  private void send(String operation, List<?> arguments) {
    connection.send(JsonUtils.convertToJson(Map.of("op", operation, "args", arguments)));
  }

  private void onNotice(JsonNode notice) {
    String event = notice.path("event").asText();
    switch (event) {
      case "login" -> {
        if (notice.path("code").asInt() == 0) {
          send("subscribe", List.of(channel(ORDERS), channel(FILLS)));
        } else {
          refuse(notice);
        }
      }
      case "subscribe" -> {
        subscribed.add(notice.path("arg").path("channel").asText());
        if (subscribed.containsAll(Set.of(ORDERS, FILLS))) {
          confirmed();
        }
      }
      case "error" -> refuse(notice);
      default -> {
        // nothing else concerns the account
      }
    }
  }

  private void refuse(JsonNode notice) {
    refused(errors.map(false, notice.path("code").asInt(), notice.path("msg").asText()));
  }

  private static Map<String, String> channel(String name) {
    return Map.of("instType", "SPOT", "channel", name, "instId", "default");
  }

  private void onData(JsonNode subscription, JsonNode data) {
    String channel = subscription.path("channel").asText();
    for (JsonNode item : data) {
      if (ORDERS.equals(channel)) {
        onOrder(item);
      } else if (FILLS.equals(channel)) {
        onTrade(item);
      }
    }
  }

  private void onOrder(JsonNode item) {
    Instrument instrument = instrumentOf(item);
    Order order = BitgetOrderMapper.order(item, instrument);
    orders.remember(order);
    deliver(new OrderEvent.OrderUpdated(order));
  }

  /** The push of a trade says nothing of its order as a whole, so the order is read. */
  private void onTrade(JsonNode item) {
    Instrument instrument = instrumentOf(item);
    Fill fill = account.fill(instrument, item);
    Order order =
        readBack
            .await(
                () -> orders.find(instrument, fill.clientOrderId()),
                found -> found.filledQuantity().signum() > 0)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Bitget does not show trade "
                            + fill.tradeId()
                            + " on "
                            + fill.clientOrderId()
                            + " yet"));
    deliver(new OrderEvent.Filled(fill, order));
  }

  /** The two channels name the symbol differently. */
  private Instrument instrumentOf(JsonNode item) {
    String field = optional(item, "symbol").isEmpty() ? "instId" : "symbol";
    return instruments.instrument(text(item, field));
  }
}
