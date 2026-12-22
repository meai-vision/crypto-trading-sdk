package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * OKX only acknowledges an order or a cancellation and carries it out afterwards, so what became of
 * it is read back. The order is never sent a second time for that.
 */
final class OkxOrders implements SpotOrders {

  static final int PAGE = 100;

  private final OkxApi api;
  private final OkxInstruments instruments;
  private final OkxAlgoOrders algos;
  private final ReadBack readBack;

  OkxOrders(OkxApi api, OkxInstruments instruments, OkxAlgoOrders algos, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.algos = algos;
    this.readBack = new ReadBack(pause);
  }

  @Override
  public Order place(NewOrder order) {
    return order.isConditional() ? placeWaiting(order) : placeNow(order);
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    Order open =
        find(instrument, clientOrderId)
            .filter(order -> order.status().isOpen())
            .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    if (open.trigger() != null
        && algos.find(clientOrderId).filter(OkxOrders::isWaiting).isPresent()) {
      algos.cancel(instrument, clientOrderId);
    } else {
      api.post(
          "/api/v5/trade/cancel-order",
          Map.of("instId", OkxOrderMapper.instId(instrument), "ordId", open.exchangeOrderId()),
          data -> data);
    }
    return readBack.cancelled(clientOrderId, () -> find(instrument, clientOrderId));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    Optional<JsonNode> ordinary = ordinary(instrument, Map.of("clOrdId", clientOrderId.value()));
    if (ordinary.isPresent()) {
      return ordinary.map(node -> read(node, instrument));
    }
    return algos.find(clientOrderId).map(algo -> readAlgo(algo, instrument));
  }

  @Override
  public List<Order> open(Instrument instrument) {
    List<Order> open = new ArrayList<>();
    for (JsonNode node : pending(Map.of("instId", OkxOrderMapper.instId(instrument)))) {
      open.add(read(node, instrument));
    }
    for (JsonNode algo : algos.waiting(instrument)) {
      open.add(readAlgo(algo, instrument));
    }
    return open;
  }

  @Override
  public List<Order> open() {
    List<Order> open = new ArrayList<>();
    for (JsonNode node : pending(Map.of())) {
      open.add(read(node, instrumentOf(node)));
    }
    for (JsonNode algo : algos.waiting()) {
      open.add(readAlgo(algo, instrumentOf(algo)));
    }
    return open;
  }

  private Instrument instrumentOf(JsonNode order) {
    return instruments.instrument(text(order, "instId"));
  }

  private List<JsonNode> pending(Map<String, String> which) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("instType", OkxOrderMapper.SPOT);
    query.putAll(which);
    query.put("limit", Integer.toString(PAGE));
    List<JsonNode> pending = new ArrayList<>();
    JsonNode page;
    do {
      page = api.get("/api/v5/trade/orders-pending", query, data -> data);
      page.forEach(pending::add);
      if (!page.isEmpty()) {
        query.put("after", page.get(page.size() - 1).path("ordId").asText());
      }
    } while (page.size() == PAGE);
    return pending;
  }

  private Order placeNow(NewOrder order) {
    String orderId =
        api.post(
            "/api/v5/trade/order", OkxOrderMapper.body(order), data -> text(data.path(0), "ordId"));
    return readBack.placed(order, orderId, () -> find(order.instrument(), order.clientOrderId()));
  }

  private Order placeWaiting(NewOrder order) {
    requireNotReached(order);
    String algoId = algos.place(order);
    Order placed =
        readBack.placed(order, algoId, () -> find(order.instrument(), order.clientOrderId()));
    if (placed.status() == SpotOrderStatus.REJECTED) {
      throw new OrderRejectedException("OKX could not carry out " + order.clientOrderId());
    }
    requireStillAhead(order);
    return placed;
  }

  /**
   * OKX takes the direction from where the price is, so a trigger already passed would become an
   * order for the opposite move: a stop under the price would turn into a buy of the recovery.
   */
  private void requireNotReached(NewOrder order) {
    BigDecimal last = instruments.lastPrice(order.instrument());
    if (order.trigger().isReachedBy(last)) {
      throw new OrderRejectedException(
          "The price " + last + " has already reached the trigger " + order.trigger().price());
    }
  }

  /**
   * The price can pass the trigger between the look and the placement, and OKX does not tell which
   * direction it then took. An order still waiting with its trigger passed is withdrawn.
   */
  private void requireStillAhead(NewOrder order) {
    boolean waiting = algos.find(order.clientOrderId()).filter(OkxOrders::isWaiting).isPresent();
    if (waiting && order.trigger().isReachedBy(instruments.lastPrice(order.instrument()))) {
      try {
        algos.cancel(order.instrument(), order.clientOrderId());
      } catch (SpotException e) {
        // it may have fired meanwhile, so the program must not take it for refused
        throw new OutcomeUnknownException(
            "Cannot withdraw " + order.clientOrderId() + "; look it up", e);
      }
      throw new OrderRejectedException(
          "The price passed the trigger while the order was placed; it was cancelled");
    }
  }

  private Optional<JsonNode> ordinary(Instrument instrument, Map<String, String> which) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("instId", OkxOrderMapper.instId(instrument));
    query.putAll(which);
    try {
      JsonNode data = api.get("/api/v5/trade/order", query, answer -> answer);
      return data.isEmpty() ? Optional.empty() : Optional.of(data.get(0));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  private Order read(JsonNode node, Instrument instrument) {
    return OkxOrderMapper.order(node, instrument, algos.triggerOf(OkxOrderMapper.clientId(node)));
  }

  /** A triggered order is reported as the ordinary order it made, under the caller's name. */
  private Order readAlgo(JsonNode algo, Instrument instrument) {
    Trigger trigger = algos.triggerOf(algo, instrument);
    List<String> made = OkxAlgoOrders.madeBy(algo);
    if (made.isEmpty()) {
      return OkxOrderMapper.waiting(algo, instrument, trigger);
    }
    JsonNode child =
        ordinary(instrument, Map.of("ordId", made.getFirst()))
            .orElseThrow(
                () -> new OutcomeUnknownException("A triggered order cannot be read back yet"));
    Order order = OkxOrderMapper.order(child, instrument, trigger);
    return renamed(order, optional(algo, "algoClOrdId"));
  }

  private static Order renamed(Order order, String name) {
    if (name.isEmpty()) {
      return order;
    }
    return new Order(
        order.instrument(),
        new ClientOrderId(name),
        order.exchangeOrderId(),
        order.side(),
        order.type(),
        order.quantity(),
        order.price(),
        order.trigger(),
        order.filledQuantity(),
        order.status(),
        order.updatedAt());
  }

  private static boolean isWaiting(JsonNode algo) {
    return "live".equals(optional(algo, "state"));
  }
}
