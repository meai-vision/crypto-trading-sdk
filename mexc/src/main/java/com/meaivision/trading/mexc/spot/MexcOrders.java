package com.meaivision.trading.mexc.spot;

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
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
import com.meaivision.trading.base.util.RecentMap;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * MEXC does not say that it refuses a client id used before, so the SDK looks for one before it
 * sends. That catches a repeated call, not two programs sending the same id at once.
 */
final class MexcOrders implements SpotOrders {

  private static final String ORDER = "/api/v3/order";

  private final MexcApi api;
  private final MexcInstruments instruments;
  private final ReadBack readBack;

  /** MEXC's trades and pushes may name an order only by MEXC's id. */
  private final RecentMap<String, ClientOrderId> names = new RecentMap<>();

  MexcOrders(MexcApi api, MexcInstruments instruments, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.readBack = new ReadBack(pause);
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
    return readBack.placed(order, orderId, () -> find(order.instrument(), order.clientOrderId()));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    find(instrument, clientOrderId)
        .filter(order -> order.status().isOpen())
        .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    api.signed(Method.DELETE, ORDER, byName(instrument, clientOrderId), 1, answer -> answer);
    return readBack.cancelled(clientOrderId, () -> find(instrument, clientOrderId));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    return lookUp(byName(instrument, clientOrderId), instrument);
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return openOrders(Map.of("symbol", MexcOrderMapper.symbol(instrument))).stream()
        .map(node -> read(node, instrument))
        .toList();
  }

  /**
   * MEXC's documentation calls the symbol mandatory and warns about leaving it out; the ccxt
   * library leaves it out. Not tried with an account: a refusal surfaces as an exception, never as
   * an empty list.
   */
  @Override
  public List<Order> open() {
    return openOrders(Map.of()).stream()
        .map(node -> read(node, instruments.instrument(text(node, "symbol"))))
        .toList();
  }

  private List<JsonNode> openOrders(Map<String, String> query) {
    return api.signed(
        Method.GET,
        "/api/v3/openOrders",
        query,
        3,
        answer -> {
          List<JsonNode> open = new ArrayList<>();
          answer.forEach(open::add);
          return open;
        });
  }

  /** The caller's name of the order MEXC calls {@code orderId}. */
  ClientOrderId nameOf(String orderId, Instrument instrument) {
    Optional<ClientOrderId> known = names.get(orderId);
    if (known.isPresent()) {
      return known.get();
    }
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", MexcOrderMapper.symbol(instrument));
    query.put("orderId", orderId);
    return lookUp(query, instrument)
        .map(Order::clientOrderId)
        .orElseGet(() -> new ClientOrderId("mexc-" + orderId));
  }

  private void remember(String orderId, ClientOrderId name) {
    names.put(orderId, name);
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

  private static Map<String, String> byName(Instrument instrument, ClientOrderId id) {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("symbol", MexcOrderMapper.symbol(instrument));
    query.put("origClientOrderId", id.value());
    return query;
  }
}
