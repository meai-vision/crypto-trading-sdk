package com.meaivision.trading.bitget.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.util.RecentMap;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

final class BitgetOrders implements SpotOrders {

  private static final String INFO = "/api/v2/spot/trade/orderInfo";
  private static final int PAGE = 100;

  private final BitgetApi api;
  private final BitgetInstruments instruments;
  private final ReadBack readBack;

  /** Bitget's trades name an order only by Bitget's id. */
  private final RecentMap<String, ClientOrderId> names = new RecentMap<>();

  BitgetOrders(BitgetApi api, BitgetInstruments instruments, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.readBack = new ReadBack(pause);
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      throw new NotSupportedException("Conditional orders are not offered on Bitget yet");
    }
    if (order.type() == SpotOrderType.MARKET && order.side() == Side.BUY) {
      // converting coins to money at the last price would buy another quantity than was asked
      throw new NotSupportedException(
          "Bitget sizes a market buy in money; use a limit order that fills at once");
    }
    // Bitget documents no refusal of a client id used before
    if (find(order.instrument(), order.clientOrderId()).isPresent()) {
      throw new DuplicateOrderException("Already used: " + order.clientOrderId());
    }
    String orderId =
        api.post(
            "/api/v2/spot/trade/place-order",
            BitgetOrderMapper.body(order),
            data -> text(data, "orderId"));
    names.put(orderId, order.clientOrderId());
    return readBack.placed(order, orderId, () -> find(order.instrument(), order.clientOrderId()));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    find(instrument, clientOrderId)
        .filter(order -> order.status().isOpen())
        .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    api.post(
        "/api/v2/spot/trade/cancel-order",
        Map.of("symbol", BitgetOrderMapper.symbol(instrument), "clientOid", clientOrderId.value()),
        data -> data);
    return readBack.cancelled(clientOrderId, () -> find(instrument, clientOrderId));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return lookUp(Map.of("clientOid", clientOrderId.value()), instrument);
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return unfilled(Map.of("symbol", BitgetOrderMapper.symbol(instrument))).stream()
        .map(node -> read(node, instrument))
        .toList();
  }

  @Override
  public List<Order> open() {
    return unfilled(Map.of()).stream()
        .map(node -> read(node, instruments.instrument(text(node, "symbol"))))
        .toList();
  }

  private List<JsonNode> unfilled(Map<String, String> which) {
    Map<String, String> query = new LinkedHashMap<>(which);
    query.put("limit", Integer.toString(PAGE));
    List<JsonNode> unfilled = new ArrayList<>();
    JsonNode page;
    do {
      page = api.get("/api/v2/spot/trade/unfilled-orders", query, data -> data);
      page.forEach(unfilled::add);
      if (!page.isEmpty()) {
        query.put("idLessThan", page.get(page.size() - 1).path("orderId").asText());
      }
    } while (page.size() == PAGE);
    return unfilled;
  }

  /** The caller's name of the order Bitget calls {@code orderId}. */
  ClientOrderId nameOf(String orderId, Instrument instrument) {
    return names
        .get(orderId)
        .or(() -> lookUp(Map.of("orderId", orderId), instrument).map(Order::clientOrderId))
        .orElseGet(() -> new ClientOrderId("bitget-" + orderId));
  }

  void remember(Order order) {
    names.put(order.exchangeOrderId(), order.clientOrderId());
  }

  private Optional<Order> lookUp(Map<String, String> query, Instrument instrument) {
    try {
      JsonNode found = api.get(INFO, query, data -> data);
      return found.isEmpty() ? Optional.empty() : Optional.of(read(found.get(0), instrument));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  private Order read(JsonNode node, Instrument instrument) {
    Order order = BitgetOrderMapper.order(node, instrument);
    remember(order);
    return order;
  }
}
