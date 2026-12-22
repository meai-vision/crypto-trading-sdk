package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * OKX only acknowledges an order or a cancellation and carries it out afterwards, so what became of
 * it is read back. The order is never sent a second time for that.
 */
final class OkxOrders implements SpotOrders {

  static final int PAGE = 100;
  private static final int LOOKUPS = 10;
  private static final Duration BETWEEN_LOOKUPS = Duration.ofMillis(200);

  private final OkxApi api;
  private final OkxInstruments instruments;
  private final OkxAlgoOrders algos;
  private final Consumer<Duration> pause;

  OkxOrders(OkxApi api, OkxInstruments instruments, OkxAlgoOrders algos, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.algos = algos;
    this.pause = pause;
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
    return afterCancel(instrument, clientOrderId);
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
    Map<String, String> query = new LinkedHashMap<>();
    query.put("instType", OkxOrderMapper.SPOT);
    query.put("instId", OkxOrderMapper.instId(instrument));
    query.put("limit", Integer.toString(PAGE));
    JsonNode page;
    do {
      page = api.get("/api/v5/trade/orders-pending", query, data -> data);
      for (JsonNode node : page) {
        open.add(read(node, instrument));
      }
      if (!page.isEmpty()) {
        query.put("after", page.get(page.size() - 1).path("ordId").asText());
      }
    } while (page.size() == PAGE);
    for (JsonNode algo : algos.waiting(instrument)) {
      open.add(readAlgo(algo, instrument));
    }
    return open;
  }

  private Order placeNow(NewOrder order) {
    String orderId =
        api.post(
            "/api/v5/trade/order", OkxOrderMapper.body(order), data -> text(data.path(0), "ordId"));
    return await(order.instrument(), order.clientOrderId(), listed -> true)
        .orElseGet(() -> accepted(order, orderId));
  }

  private Order placeWaiting(NewOrder order) {
    requireNotReached(order);
    String algoId = algos.place(order);
    Order placed =
        await(order.instrument(), order.clientOrderId(), listed -> true)
            .orElseGet(() -> accepted(order, algoId));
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

  private Order afterCancel(Instrument instrument, ClientOrderId id) {
    String message = "The cancellation was accepted, but cannot be read back: " + id;
    Optional<Order> closed;
    try {
      closed = await(instrument, id, order -> !order.status().isOpen());
    } catch (SpotException e) {
      throw new OutcomeUnknownException(message, e);
    }
    return closed.orElseThrow(() -> new OutcomeUnknownException(message));
  }

  private Optional<Order> await(Instrument instrument, ClientOrderId id, Predicate<Order> wanted) {
    for (int lookup = 0; lookup < LOOKUPS; lookup++) {
      Optional<Order> found = find(instrument, id).filter(wanted);
      if (found.isPresent()) {
        return found;
      }
      pause.accept(BETWEEN_LOOKUPS);
    }
    return Optional.empty();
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

  /** Acknowledged but not listed yet: all that is known is that it was taken. */
  private static Order accepted(NewOrder order, String exchangeId) {
    return new Order(
        order.instrument(),
        order.clientOrderId(),
        exchangeId,
        order.side(),
        order.type(),
        order.quantity(),
        order.price(),
        order.trigger(),
        BigDecimal.ZERO,
        SpotOrderStatus.NEW,
        Instant.now());
  }
}
