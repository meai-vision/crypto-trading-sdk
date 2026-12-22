package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Gate answers with the order as it stands. It finds an order by the caller's id only while the
 * order is open, so Gate's own id is remembered, and the closed orders are searched without it.
 */
final class GateOrders implements SpotOrders {

  private static final String ORDERS = "/spot/orders";
  private static final int PAGE = 100;

  /** How far into the closed orders an id that is not remembered is looked for. */
  private static final int CLOSED_PAGES = 3;

  private final GateApi api;
  private final GateInstruments instruments;
  private final RecentMap<ClientOrderId, String> exchangeIds = new RecentMap<>();

  GateOrders(GateApi api, GateInstruments instruments) {
    this.api = api;
    this.instruments = instruments;
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      throw new NotSupportedException("Gate's triggered orders carry no id of the caller");
    }
    if (order.type() == SpotOrderType.MARKET && order.side() == Side.BUY) {
      // converting coins to money at the last price would buy another quantity than was asked
      throw new NotSupportedException(
          "Gate sizes a market buy in money; use a limit order that fills at once");
    }
    // Gate does not say that it refuses a text used before
    if (find(order.instrument(), order.clientOrderId()).isPresent()) {
      throw new DuplicateOrderException("Already used: " + order.clientOrderId());
    }
    return api.post(
        ORDERS, GateOrderMapper.body(order), answer -> read(answer, order.instrument()));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    Order open =
        find(instrument, clientOrderId)
            .filter(order -> order.status().isOpen())
            .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    return api.delete(
        ORDERS + "/" + open.exchangeOrderId(),
        pair(instrument),
        answer -> read(answer, instrument));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    String known = exchangeIds.get(clientOrderId).orElse(GateOrderMapper.text(clientOrderId));
    Optional<Order> found = byId(instrument, known);
    return found.isPresent() ? found : closed(instrument, clientOrderId);
  }

  /** By Gate's id, or, while the order is open, by the caller's text. */
  Optional<Order> byId(Instrument instrument, String id) {
    try {
      return Optional.of(
          api.get(ORDERS + "/" + id, pair(instrument), answer -> read(answer, instrument)));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  @Override
  public List<Order> open(Instrument instrument) {
    List<Order> open = new ArrayList<>();
    for (int page = 1; ; page++) {
      JsonNode listed = list(instrument, "open", page);
      listed.forEach(node -> open.add(read(node, instrument)));
      if (listed.size() < PAGE) {
        return open;
      }
    }
  }

  /** Gate lists all pairs at once; the pages count the orders within each pair. */
  @Override
  public List<Order> open() {
    Map<String, Order> open = new LinkedHashMap<>();
    boolean more = true;
    for (int page = 1; more; page++) {
      JsonNode pairs =
          api.get(
              "/spot/open_orders",
              Map.of("limit", Integer.toString(PAGE), "page", Integer.toString(page)),
              answer -> answer);
      more = false;
      for (JsonNode pair : pairs) {
        Instrument instrument = instruments.instrument(text(pair, "currency_pair"));
        for (JsonNode node : pair.path("orders")) {
          Order order = read(node, instrument);
          open.put(order.exchangeOrderId(), order);
        }
        more |= pair.path("orders").size() == PAGE;
      }
    }
    return List.copyOf(open.values());
  }

  private Optional<Order> closed(Instrument instrument, ClientOrderId id) {
    for (int page = 1; page <= CLOSED_PAGES; page++) {
      JsonNode listed = list(instrument, "finished", page);
      for (JsonNode node : listed) {
        if (GateOrderMapper.text(id).equals(optional(node, "text"))) {
          return Optional.of(read(node, instrument));
        }
      }
      if (listed.size() < PAGE) {
        break;
      }
    }
    return Optional.empty();
  }

  private JsonNode list(Instrument instrument, String status, int page) {
    Map<String, String> query = new LinkedHashMap<>(pair(instrument));
    query.put("status", status);
    query.put("limit", Integer.toString(PAGE));
    query.put("page", Integer.toString(page));
    return api.get(ORDERS, query, answer -> answer);
  }

  private Order read(JsonNode node, Instrument instrument) {
    Order order = GateOrderMapper.order(node, instrument);
    exchangeIds.put(order.clientOrderId(), order.exchangeOrderId());
    return order;
  }

  private static Map<String, String> pair(Instrument instrument) {
    return Map.of("currency_pair", GateOrderMapper.pair(instrument));
  }
}
