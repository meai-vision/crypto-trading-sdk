package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ProtectiveOrders;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
import com.meaivision.trading.base.transport.http.ServerClock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/** Binance spot orders, including the one-cancels-other pair. */
final class BinanceOrders implements SpotOrders, ProtectiveOrders {

  private static final String ORDER = "/api/v3/order";
  private static final int REMEMBERED_IDS = 10_000;

  private final BinanceApi api;
  private final BinanceInstruments instruments;
  private final ServerClock clock;

  /** Binance's order number to the caller's id, which its list of trades does not carry. */
  private final Map<String, ClientOrderId> ids =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ClientOrderId> eldest) {
          return size() > REMEMBERED_IDS;
        }
      };

  BinanceOrders(BinanceApi api, BinanceInstruments instruments, ServerClock clock) {
    this.api = api;
    this.instruments = instruments;
    this.clock = clock;
  }

  @Override
  public Order place(NewOrder order) {
    return remember(
        api.signed(
            Method.POST,
            ORDER,
            BinanceOrderMapper.parameters(order),
            1,
            answer -> BinanceOrderMapper.placed(order, answer, clock.now())));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    // For half of a pair Binance answers about the whole pair, with no order at the top, in a shape
    // its documentation does not give for this call: the order is then read instead of guessed at.
    Optional<Order> answered =
        api.signed(
            Method.DELETE,
            ORDER,
            byId(instrument, clientOrderId),
            1,
            answer ->
                answer.has("side")
                    ? Optional.of(BinanceOrderMapper.order(answer, instrument, clientOrderId))
                    : Optional.empty());
    return answered.orElseGet(() -> readCanceled(instrument, clientOrderId));
  }

  /** The cancellation is done, so a failure to read it must not look as if nothing happened. */
  private Order readCanceled(Instrument instrument, ClientOrderId clientOrderId) {
    String message = "The cancellation was accepted, but cannot be read back: " + clientOrderId;
    Optional<Order> found;
    try {
      found = find(instrument, clientOrderId);
    } catch (SpotException e) {
      throw new OutcomeUnknownException(message, e);
    }
    return found.orElseThrow(() -> new OutcomeUnknownException(message));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    try {
      return Optional.of(
          remember(
              api.signed(
                  Method.GET,
                  ORDER,
                  byId(instrument, clientOrderId),
                  4,
                  answer -> BinanceOrderMapper.order(answer, instrument, clientOrderId))));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return openOrders(Map.of("symbol", BinanceOrderMapper.symbol(instrument)), 6).stream()
        .map(node -> listed(node, instrument))
        .toList();
  }

  @Override
  public List<Order> open() {
    return openOrders(Map.of(), 80).stream()
        .map(node -> listed(node, instruments.instrument(text(node, "symbol"))))
        .toList();
  }

  private List<JsonNode> openOrders(Map<String, String> parameters, int weight) {
    return api.signed(
        Method.GET,
        "/api/v3/openOrders",
        parameters,
        weight,
        answer -> {
          List<JsonNode> open = new ArrayList<>();
          answer.forEach(open::add);
          return open;
        });
  }

  private Order listed(JsonNode node, Instrument instrument) {
    ClientOrderId id = new ClientOrderId(text(node, "clientOrderId"));
    return remember(BinanceOrderMapper.order(node, instrument, id));
  }

  @Override
  public List<Order> place(ProtectiveExit exit) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", BinanceOrderMapper.symbol(exit.instrument()));
    parameters.put("side", exit.take().side().name());
    parameters.put("quantity", exit.quantity().toPlainString());
    parameters.put("aboveType", "LIMIT_MAKER");
    parameters.put("abovePrice", exit.takePrice().toPlainString());
    parameters.put("aboveClientOrderId", exit.takeId().value());
    parameters.put("belowType", "STOP_LOSS");
    parameters.put("belowStopPrice", exit.stopPrice().toPlainString());
    parameters.put("belowClientOrderId", exit.stopId().value());
    parameters.put("newOrderRespType", "RESULT");
    return api.signed(
        Method.POST,
        "/api/v3/orderList/oco",
        parameters,
        1,
        answer ->
            List.of(
                leg(answer, exit.instrument(), exit.takeId()),
                leg(answer, exit.instrument(), exit.stopId())));
  }

  /** Cancelling either order of a pair withdraws both at Binance. */
  @Override
  public void cancelPair(Instrument instrument, ClientOrderId eitherId) {
    cancel(instrument, eitherId);
  }

  /**
   * The caller's ids of orders known by Binance's numbers. Those not seen are read a page at a
   * time: one call for each would spend the minute's limit, and an exit would have to wait for it.
   */
  Map<String, ClientOrderId> idsOf(Instrument instrument, Collection<String> orderIds) {
    Map<String, ClientOrderId> found = new HashMap<>();
    TreeSet<Long> unknown = new TreeSet<>();
    synchronized (ids) {
      for (String orderId : orderIds) {
        ClientOrderId known = ids.get(orderId);
        if (known != null) {
          found.put(orderId, known);
        } else {
          unknown.add(Long.parseLong(orderId));
        }
      }
    }
    while (!unknown.isEmpty()) {
      long first = unknown.first();
      for (Map.Entry<Long, ClientOrderId> order : ordersFrom(instrument, first).entrySet()) {
        if (unknown.remove(order.getKey())) {
          found.put(order.getKey().toString(), order.getValue());
          remember(order.getKey().toString(), order.getValue());
        }
      }
      // Binance no longer has it: the fill is still reported, under a name that says whose it is
      if (unknown.remove(first)) {
        found.put(Long.toString(first), new ClientOrderId("binance-" + first));
      }
    }
    return found;
  }

  private Map<Long, ClientOrderId> ordersFrom(Instrument instrument, long orderId) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", BinanceOrderMapper.symbol(instrument));
    parameters.put("orderId", Long.toString(orderId));
    parameters.put("limit", "1000");
    return api.signed(
        Method.GET,
        "/api/v3/allOrders",
        parameters,
        20,
        answer -> {
          Map<Long, ClientOrderId> page = new HashMap<>();
          for (JsonNode node : answer) {
            page.put(
                Long.valueOf(text(node, "orderId")),
                new ClientOrderId(text(node, "clientOrderId")));
          }
          return page;
        });
  }

  void remember(String orderId, ClientOrderId id) {
    synchronized (ids) {
      ids.put(orderId, id);
    }
  }

  private Order remember(Order order) {
    remember(order.exchangeOrderId(), order.clientOrderId());
    return order;
  }

  private Order leg(JsonNode answer, Instrument instrument, ClientOrderId id) {
    for (JsonNode report : answer.path("orderReports")) {
      if (id.value().equals(report.path("clientOrderId").asText())) {
        return remember(BinanceOrderMapper.order(report, instrument, id));
      }
    }
    throw new IllegalStateException("No report of order " + id);
  }

  private static Map<String, String> byId(Instrument instrument, ClientOrderId clientOrderId) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", BinanceOrderMapper.symbol(instrument));
    parameters.put("origClientOrderId", clientOrderId.value());
    return parameters;
  }
}
