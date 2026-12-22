package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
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
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The account's events from KuCoin's private stream. A push of a match carries no fee, so the trade
 * is read from the list of trades before it is reported.
 */
final class KucoinOrderEvents extends StreamedOrderEvents {

  /** KuCoin asks for its own ping within 18 seconds. */
  private static final Heartbeat PING =
      new Heartbeat("{\"id\":\"ping\",\"type\":\"ping\"}", Duration.ofSeconds(15));

  private static final String ORDERS = "/spotMarket/tradeOrdersV2";

  private final boolean account;
  private final KucoinInstruments instruments;
  private final KucoinOrders orders;
  private final KucoinAccount trades;
  private final ReadBack readBack;

  KucoinOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      boolean account,
      KucoinInstruments instruments,
      KucoinOrders orders,
      KucoinAccount trades,
      Consumer<Duration> pause) {
    super(connector, scheduler);
    this.account = account;
    this.instruments = instruments;
    this.orders = orders;
    this.trades = trades;
    this.readBack = new ReadBack(pause);
  }

  @Override
  protected boolean hasAccount() {
    return account;
  }

  @Override
  protected void greet(StreamConnection fresh) {
    fresh.send(
        JsonUtils.convertToJson(
            Map.of(
                "id",
                "orders",
                "type",
                "subscribe",
                "topic",
                ORDERS,
                "privateChannel",
                true,
                "response",
                true)));
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(PING);
  }

  @Override
  public void onMessage(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    switch (message.path("type").asText()) {
      case "ack" -> confirmed();
      case "error" -> refused(errorOf(message));
      case "message" -> {
        if (ORDERS.equals(message.path("topic").asText())) {
          onOrder(message.path("data"));
        }
      }
      default -> {
        // pong and the like
      }
    }
  }

  private static SpotException errorOf(JsonNode error) {
    String said = error.path("code").asText() + " " + error.path("data").asText();
    return new AuthenticationException(said);
  }

  private void onOrder(JsonNode pushed) {
    Instrument instrument = instruments.instrument(text(pushed, "symbol"));
    Order order = KucoinOrderMapper.pushed(pushed, instrument);
    orders.remember(order.exchangeOrderId(), order.clientOrderId());
    deliver(new OrderEvent.OrderUpdated(order));
    if ("match".equals(pushed.path("type").asText())) {
      deliver(new OrderEvent.Filled(trade(order, text(pushed, "tradeId")), order));
    }
  }

  /** The list of trades can lag the push. */
  private Fill trade(Order order, String tradeId) {
    // the caller is told of a failure and reconciles with the list of trades later
    return readBack
        .await(() -> listed(order, tradeId), found -> true)
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "KuCoin does not list trade "
                        + tradeId
                        + " of "
                        + order.clientOrderId()
                        + " yet"));
  }

  private Optional<Fill> listed(Order order, String tradeId) {
    return trades.fillsOfOrder(order.instrument(), order.exchangeOrderId()).stream()
        .filter(fill -> fill.tradeId().equals(tradeId))
        .findFirst();
  }
}
