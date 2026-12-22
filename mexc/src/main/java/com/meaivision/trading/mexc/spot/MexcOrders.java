package com.meaivision.trading.mexc.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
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
 * MEXC does not say that it refuses a client id used before, so the SDK looks for one before it
 * sends. That catches a repeated call, not two programs sending the same id at once.
 */
final class MexcOrders implements SpotOrders {

  private static final String ORDER = "/api/v3/order";
  private static final int LOOKUPS = 10;
  private static final Duration BETWEEN_LOOKUPS = Duration.ofMillis(200);
  private static final int REMEMBERED_IDS = 10_000;

  private final MexcApi api;
  private final Consumer<Duration> pause;

  /** MEXC's trades and pushes may name an order only by MEXC's id. */
  private final Map<String, ClientOrderId> names =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ClientOrderId> eldest) {
          return size() > REMEMBERED_IDS;
        }
      };

  MexcOrders(MexcApi api, Consumer<Duration> pause) {
    this.api = api;
    this.pause = pause;
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      throw new NotSupportedException("MEXC's API places no conditional orders");
    }
    if (find(order.instrument(), order.clientOrderId()).isPresent()) {
      throw new DuplicateOrderException("Already used: " + order.clientOrderId());
    }
    String orderId =
        api.signed(
            Method.POST,
            ORDER,
            MexcOrderMapper.parameters(order),
            1,
            answer -> text(answer, "orderId"));
    remember(orderId, order.clientOrderId());
    return await(order.instrument(), order.clientOrderId(), listed -> true)
        .orElseGet(() -> accepted(order, orderId));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    find(instrument, clientOrderId)
        .filter(order -> order.status().isOpen())
        .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    api.signed(Method.DELETE, ORDER, byName(instrument, clientOrderId), 1, answer -> answer);
    return afterCancel(instrument, clientOrderId);
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return lookUp(byName(instrument, clientOrderId), instrument);
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return api.signed(
        Method.GET,
        "/api/v3/openOrders",
        Map.of("symbol", MexcOrderMapper.symbol(instrument)),
        3,
        answer -> {
          List<Order> open = new ArrayList<>();
          answer.forEach(node -> open.add(read(node, instrument)));
          return open;
        });
  }

  /** The caller's name of the order MEXC calls {@code orderId}. */
  ClientOrderId nameOf(String orderId, Instrument instrument) {
    synchronized (names) {
      ClientOrderId known = names.get(orderId);
      if (known != null) {
        return known;
      }
    }
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", MexcOrderMapper.symbol(instrument));
    query.put("orderId", orderId);
    return lookUp(query, instrument)
        .map(Order::clientOrderId)
        .orElseGet(() -> new ClientOrderId("mexc-" + orderId));
  }

  private void remember(String orderId, ClientOrderId name) {
    synchronized (names) {
      names.put(orderId, name);
    }
  }

  private Optional<Order> lookUp(Map<String, String> query, Instrument instrument) {
    try {
      JsonNode found = api.signed(Method.GET, ORDER, query, 2, answer -> answer);
      return found.hasNonNull("orderId") ? Optional.of(read(found, instrument)) : Optional.empty();
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  private Order read(JsonNode node, Instrument instrument) {
    Order order = MexcOrderMapper.order(node, instrument);
    remember(order.exchangeOrderId(), order.clientOrderId());
    return order;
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

  Optional<Order> await(Instrument instrument, ClientOrderId id, Predicate<Order> wanted) {
    for (int lookup = 0; lookup < LOOKUPS; lookup++) {
      Optional<Order> found = find(instrument, id).filter(wanted);
      if (found.isPresent()) {
        return found;
      }
      pause.accept(BETWEEN_LOOKUPS);
    }
    return Optional.empty();
  }

  private static Map<String, String> byName(Instrument instrument, ClientOrderId id) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", MexcOrderMapper.symbol(instrument));
    query.put("origClientOrderId", id.value());
    return query;
  }

  /** Acknowledged but not listed yet: all that is known is that it was taken. */
  private static Order accepted(NewOrder order, String orderId) {
    return new Order(
        order.instrument(),
        order.clientOrderId(),
        orderId,
        order.side(),
        order.type(),
        order.quantity(),
        order.price(),
        null,
        BigDecimal.ZERO,
        SpotOrderStatus.NEW,
        Instant.now());
  }
}
