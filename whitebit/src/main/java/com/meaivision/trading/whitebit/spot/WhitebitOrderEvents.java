package com.meaivision.trading.whitebit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The account's events from WhiteBIT's stream: log in with a token, then ask for the orders of
 * every spot market and for all trades.
 */
final class WhitebitOrderEvents extends StreamedOrderEvents {

  private static final int LOGIN = 0;
  private static final int ORDERS = 1;
  private static final int TRADES = 2;
  private static final int PING = 3;

  private static final Heartbeat BEAT =
      new Heartbeat(request(PING, "ping", List.of()), Duration.ofSeconds(30));

  /** How many fields a pushed trade has, up to the asset its fee is charged in. */
  private static final int TRADE_FIELDS = 11;

  private final Supplier<String> token;
  private final boolean account;
  private final WhitebitInstruments instruments;
  private final WhitebitOrders orders;

  private final Set<Integer> subscribed = new HashSet<>();
  private StreamConnection connection;

  WhitebitOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      Supplier<String> token,
      boolean account,
      WhitebitInstruments instruments,
      WhitebitOrders orders) {
    super(connector, scheduler);
    this.token = token;
    this.account = account;
    this.instruments = instruments;
    this.orders = orders;
  }

  @Override
  protected boolean hasAccount() {
    return account;
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(BEAT);
  }

  @Override
  protected void greet(StreamConnection fresh) {
    connection = fresh;
    subscribed.clear();
    try {
      fresh.send(request(LOGIN, "authorize", List.of(token.get(), "public")));
    } catch (SpotException e) {
      refused(e);
    }
  }

  @Override
  public void onMessage(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    switch (message.path("method").asText()) {
      case "ordersPending_update" -> onOrder(message.path("params"));
      case "deals_update" -> onTrade(message.path("params"));
      default -> onAnswer(message);
    }
  }

  private void onAnswer(JsonNode message) {
    int id = message.path("id").asInt(-1);
    JsonNode error = message.path("error");
    if (!error.isNull() && !error.isMissingNode()) {
      refused(new AuthenticationException("request " + id + ": " + error));
      return;
    }
    if (id == LOGIN) {
      // a new pair's orders are heard of after the next reconnection
      connection.send(request(ORDERS, "ordersPending_subscribe", instruments.marketNames()));
      connection.send(request(TRADES, "deals_subscribe", List.of(List.of())));
    } else if (id == ORDERS || id == TRADES) {
      subscribed.add(id);
      if (subscribed.size() == 2) {
        confirmed();
      }
    }
  }

  private void onOrder(JsonNode params) {
    JsonNode node = params.path(1);
    Instrument instrument = instruments.instrument(node.path("market").asText());
    Order order = WhitebitOrderMapper.pushed(node, instrument, params.path(0).asInt());
    deliver(new OrderEvent.OrderUpdated(orders.remembered(order)));
  }

  /** Id, time, market, order, price, amount, fee, client's id, side, role, asset of the fee. */
  private void onTrade(JsonNode trade) {
    if (trade.size() < TRADE_FIELDS) {
      throw new IllegalStateException("A trade with " + trade.size() + " fields");
    }
    Instrument instrument = instruments.instrument(trade.get(2).asText());
    String orderId = trade.get(3).asText();
    Fill fill =
        new Fill(
            instrument,
            trade.get(0).asText(),
            WhitebitOrderMapper.clientId(trade.get(7).asText(), orderId),
            orderId,
            WhitebitOrderMapper.pushedSide(trade.get(8).asInt()),
            new BigDecimal(trade.get(4).asText()),
            new BigDecimal(trade.get(5).asText()),
            new BigDecimal(trade.get(6).asText()),
            trade.get(10).asText(),
            WhitebitOrderMapper.seconds(trade.get(1).asText()));
    deliver(new OrderEvent.Filled(fill, orders.ofTrade(instrument, orderId, fill.quantity())));
  }

  private static String request(int id, String method, Object params) {
    return JsonUtils.convertToJson(Map.of("id", id, "method", method, "params", params));
  }
}
