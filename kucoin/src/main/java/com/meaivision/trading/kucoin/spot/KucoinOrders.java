package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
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
 * KuCoin only acknowledges an order or a cancellation and carries it out afterwards, so what became
 * of it is read back. The order is never sent a second time for that.
 */
final class KucoinOrders implements SpotOrders {

  private static final String ORDERS = "/api/v1/hf/orders";
  private static final int LOOKUPS = 10;
  private static final Duration BETWEEN_LOOKUPS = Duration.ofMillis(200);
  private static final int REMEMBERED_IDS = 10_000;

  private final KucoinApi api;
  private final Consumer<Duration> pause;

  /** KuCoin's trades name an order only by KuCoin's id. */
  private final Map<String, ClientOrderId> names =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ClientOrderId> eldest) {
          return size() > REMEMBERED_IDS;
        }
      };

  KucoinOrders(KucoinApi api, Consumer<Duration> pause) {
    this.api = api;
    this.pause = pause;
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      throw new NotSupportedException("Conditional orders are not offered on KuCoin yet");
    }
    String orderId = api.post(ORDERS, KucoinOrderMapper.body(order), data -> text(data, "orderId"));
    remember(orderId, order.clientOrderId());
    return await(order.instrument(), order.clientOrderId(), listed -> true)
        .orElseGet(() -> accepted(order, orderId));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    find(instrument, clientOrderId)
        .filter(order -> order.status().isOpen())
        .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    api.delete(byName(clientOrderId), symbol(instrument), data -> data);
    return afterCancel(instrument, clientOrderId);
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return lookUp(byName(clientOrderId), instrument);
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return api.get(
        ORDERS + "/active",
        symbol(instrument),
        data -> {
          List<Order> open = new ArrayList<>();
          data.forEach(node -> open.add(read(node, instrument)));
          return open;
        });
  }

  /** The caller's name of the order KuCoin calls {@code orderId}. */
  ClientOrderId nameOf(String orderId, Instrument instrument) {
    synchronized (names) {
      ClientOrderId known = names.get(orderId);
      if (known != null) {
        return known;
      }
    }
    return lookUp(ORDERS + "/" + orderId, instrument)
        .map(Order::clientOrderId)
        .orElseGet(() -> new ClientOrderId("kucoin-" + orderId));
  }

  void remember(String orderId, ClientOrderId name) {
    synchronized (names) {
      names.put(orderId, name);
    }
  }

  private Optional<Order> lookUp(String path, Instrument instrument) {
    try {
      JsonNode found = api.get(path, symbol(instrument), data -> data);
      return found.hasNonNull("id") ? Optional.of(read(found, instrument)) : Optional.empty();
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  private Order read(JsonNode node, Instrument instrument) {
    Order order = KucoinOrderMapper.order(node, instrument);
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

  private static String byName(ClientOrderId id) {
    return ORDERS + "/client-order/" + id.value();
  }

  private static Map<String, String> symbol(Instrument instrument) {
    return Map.of("symbol", KucoinOrderMapper.symbol(instrument));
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
