package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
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
import com.meaivision.trading.base.util.RecentMap;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Bybit only acknowledges an order or a cancellation and carries it out afterwards, so what became
 * of it is read back. The order is never sent a second time for that.
 */
final class BybitOrders implements SpotOrders {

  private static final String REALTIME = "/v5/order/realtime";
  private static final String HISTORY = "/v5/order/history";

  private final BybitApi api;
  private final BybitInstruments instruments;
  private final ReadBack readBack;

  /** What the orders placed here wait for: Bybit does not name a spot trigger's direction. */
  private final RecentMap<ClientOrderId, Trigger> triggers = new RecentMap<>();

  BybitOrders(BybitApi api, BybitInstruments instruments, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.readBack = new ReadBack(pause);
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      requireNotReached(order);
    }
    // kept before sending: the order may be taken even when the answer is lost
    remember(order);
    String orderId =
        api.post(
            "/v5/order/create", BybitOrderMapper.body(order), result -> text(result, "orderId"));
    Optional<JsonNode> listed =
        readBack.await(() -> lookUp(order.instrument(), order.clientOrderId()), node -> true);
    if (listed.isEmpty()) {
      return ReadBack.acknowledged(order, orderId);
    }
    Order placed = read(listed.get(), order.instrument());
    if (placed.status() == SpotOrderStatus.REJECTED) {
      throw new OrderRejectedException(listed.get().path("rejectReason").asText("refused"));
    }
    if (order.isConditional() && placed.status().isOpen()) {
      requireDirection(order, listed.get());
    }
    return placed;
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    JsonNode waiting =
        lookUp(instrument, clientOrderId)
            .filter(node -> isOpen(node))
            .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    Map<String, String> body = new LinkedHashMap<>();
    body.put("category", BybitOrderMapper.CATEGORY);
    body.put("symbol", BybitOrderMapper.symbol(instrument));
    body.put("orderLinkId", clientOrderId.value());
    // a conditional order is cancelled as such only until it has triggered
    boolean untriggered = "Untriggered".equals(waiting.path("orderStatus").asText());
    body.put("orderFilter", untriggered ? BybitOrderMapper.CONDITIONAL : BybitOrderMapper.PLAIN);
    api.post("/v5/order/cancel", body, result -> text(result, "orderId"));
    return readBack.cancelled(clientOrderId, () -> find(instrument, clientOrderId));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return lookUp(instrument, clientOrderId).map(node -> read(node, instrument));
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return openOrders(spotSymbol(instrument)).stream().map(node -> read(node, instrument)).toList();
  }

  @Override
  public List<Order> open() {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("category", BybitOrderMapper.CATEGORY);
    return openOrders(query).stream()
        .map(node -> read(node, instruments.instrument(text(node, "symbol"))))
        .toList();
  }

  private List<JsonNode> openOrders(Map<String, String> query) {
    List<JsonNode> open = new ArrayList<>();
    query.put("openOnly", "0");
    query.put("limit", "50");
    String cursor = "";
    do {
      if (!cursor.isEmpty()) {
        query.put("cursor", cursor);
      }
      JsonNode page = api.get(REALTIME, query, result -> result);
      page.path("list").forEach(open::add);
      cursor = page.path("list").isEmpty() ? "" : page.path("nextPageCursor").asText("");
    } while (!cursor.isEmpty());
    return open;
  }

  /** The trigger of an order placed here, or null. */
  Trigger triggerOf(ClientOrderId id) {
    return triggers.get(id).orElse(null);
  }

  private void remember(NewOrder order) {
    if (order.isConditional()) {
      triggers.put(order.clientOrderId(), order.trigger());
    }
  }

  private Order read(JsonNode node, Instrument instrument) {
    Trigger known = triggerOf(BybitOrderMapper.clientId(node));
    return BybitOrderMapper.order(node, instrument, known == null ? null : known.direction());
  }

  /**
   * Bybit takes the direction from where the price is, so a trigger already passed would become an
   * order for the opposite move: a stop under the price would turn into a buy of the recovery.
   */
  private void requireNotReached(NewOrder order) {
    BigDecimal last = instruments.lastPrice(order.instrument());
    if (order.trigger().isReachedBy(last)) {
      throw new OrderRejectedException(
          "The price " + last + " has already reached the trigger " + order.trigger().price());
    }
  }

  /** The price can pass the trigger between the look and the placement. */
  private void requireDirection(NewOrder order, JsonNode listed) {
    BigDecimal placedAt = number(listed, "basePrice");
    if (!order.trigger().isReachedBy(placedAt)) {
      return;
    }
    try {
      cancel(order.instrument(), order.clientOrderId());
    } catch (SpotException e) {
      // it may have fired meanwhile, so the program must not take it for refused
      throw new OutcomeUnknownException(
          "Cannot withdraw " + order.clientOrderId() + "; look it up", e);
    }
    throw new OrderRejectedException(
        "The price passed the trigger while the order was placed; it was cancelled");
  }

  /** Open and lately closed orders first; the history holds what those have dropped. */
  private Optional<JsonNode> lookUp(Instrument instrument, ClientOrderId id) {
    Map<String, String> query = spotSymbol(instrument);
    query.put("orderLinkId", id.value());
    Optional<JsonNode> recent = first(REALTIME, query);
    return recent.isPresent() ? recent : first(HISTORY, query);
  }

  private Optional<JsonNode> first(String path, Map<String, String> query) {
    JsonNode list = api.get(path, query, result -> result.path("list"));
    return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
  }

  private static boolean isOpen(JsonNode node) {
    return BybitOrderMapper.status(text(node, "orderStatus")).isOpen();
  }

  private static Map<String, String> spotSymbol(Instrument instrument) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("category", BybitOrderMapper.CATEGORY);
    query.put("symbol", BybitOrderMapper.symbol(instrument));
    return query;
  }
}
