package com.meaivision.trading.mexc.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The account's events from MEXC's private stream: answers to requests come as JSON, the events
 * themselves as protocol buffers. The field numbers are those of MEXC's published definitions.
 */
final class MexcOrderEvents extends StreamedOrderEvents {

  private static final Heartbeat PING =
      new Heartbeat("{\"method\":\"PING\"}", Duration.ofSeconds(20));

  private static final String ORDERS = "spot@private.orders.v3.api.pb";
  private static final String DEALS = "spot@private.deals.v3.api.pb";

  private static final int WRAPPER_SYMBOL = 3;
  private static final int WRAPPER_SENT = 6;
  private static final int WRAPPER_ORDER = 304;
  private static final int WRAPPER_DEAL = 306;

  private final boolean account;
  private final MexcInstruments instruments;
  private final MexcOrders orders;
  private final ReadBack readBack;

  MexcOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      boolean account,
      MexcInstruments instruments,
      MexcOrders orders,
      ReadBack readBack) {
    super(connector, scheduler);
    this.account = account;
    this.instruments = instruments;
    this.orders = orders;
    this.readBack = readBack;
  }

  @Override
  protected boolean hasAccount() {
    return account;
  }

  @Override
  protected void greet(StreamConnection fresh) {
    fresh.send(
        JsonUtils.convertToJson(
            Map.of("method", "SUBSCRIPTION", "params", List.of(ORDERS, DEALS))));
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(PING);
  }

  /** MEXC answers with code 0 even when it did not subscribe, and says so in the text. */
  @Override
  public void onMessage(String text) {
    JsonNode answer = JsonUtils.convertToJsonTree(text);
    String said = answer.path("msg").asText();
    if ("PONG".equals(said)) {
      return;
    }
    if (said.startsWith("Not Subscribed") || answer.path("code").asInt() != 0) {
      refused(new SpotException("MEXC refused the subscription: " + said));
    } else if (said.contains(ORDERS) && said.contains(DEALS)) {
      confirmed();
    }
  }

  @Override
  public boolean readsBinary() {
    return true;
  }

  @Override
  public void onBinary(byte[] data) {
    ProtoMessage push = ProtoMessage.parse(data);
    String symbol = push.text(WRAPPER_SYMBOL);
    push.message(WRAPPER_ORDER)
        .ifPresent(order -> onOrder(symbol, order, push.number(WRAPPER_SENT)));
    push.message(WRAPPER_DEAL).ifPresent(deal -> onDeal(symbol, deal));
  }

  private void onOrder(String symbol, ProtoMessage pushed, long sent) {
    Instrument instrument = instruments.instrument(symbol);
    String id = pushed.text(1);
    String clientId = pushed.text(2);
    // MEXC's own documents disagree on which of the two is the order's id
    String orderId = id.isEmpty() ? clientId : id;
    ClientOrderId name =
        id.isEmpty() || clientId.isEmpty()
            ? orders.nameOf(orderId, instrument)
            : new ClientOrderId(clientId);
    SpotOrderType type = type(pushed.number(7));
    deliver(
        new OrderEvent.OrderUpdated(
            new Order(
                instrument,
                name,
                orderId,
                pushed.number(8) == 1 ? Side.BUY : Side.SELL,
                type,
                decimal(pushed.text(4)),
                type == SpotOrderType.MARKET ? null : decimal(pushed.text(3)),
                null,
                decimal(pushed.text(13)),
                status(pushed.number(15)),
                Instant.ofEpochMilli(sent != 0 ? sent : pushed.number(16)))));
  }

  private void onDeal(String symbol, ProtoMessage deal) {
    Instrument instrument = instruments.instrument(symbol);
    String orderId = deal.text(9);
    String clientId = deal.text(8);
    ClientOrderId name =
        clientId.isEmpty() ? orders.nameOf(orderId, instrument) : new ClientOrderId(clientId);
    Fill fill =
        new Fill(
            instrument,
            deal.text(7),
            name,
            orderId,
            deal.number(4) == 1 ? Side.BUY : Side.SELL,
            decimal(deal.text(1)),
            decimal(deal.text(2)),
            decimal(deal.text(10)),
            deal.text(11),
            Instant.ofEpochMilli(deal.number(12)));
    // the push of a trade says nothing of its order as a whole
    Order order =
        readBack
            .await(
                () -> orders.find(instrument, name), found -> found.filledQuantity().signum() > 0)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "MEXC does not show trade " + fill.tradeId() + " on " + name + " yet"));
    deliver(new OrderEvent.Filled(fill, order));
  }

  private static BigDecimal decimal(String text) {
    return text.isEmpty() ? BigDecimal.ZERO : new BigDecimal(text);
  }

  private static SpotOrderType type(long code) {
    return switch ((int) code) {
      case 5 -> SpotOrderType.MARKET;
      case 2 -> SpotOrderType.LIMIT_MAKER;
      default -> SpotOrderType.LIMIT;
    };
  }

  private static SpotOrderStatus status(long code) {
    return switch ((int) code) {
      case 1 -> SpotOrderStatus.NEW;
      case 2 -> SpotOrderStatus.FILLED;
      case 3 -> SpotOrderStatus.PARTIALLY_FILLED;
      case 4, 5 -> SpotOrderStatus.CANCELED;
      default -> throw new IllegalStateException("Unknown order status " + code);
    };
  }
}
