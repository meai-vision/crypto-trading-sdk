package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.util.RecentMap;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The orders that wait for a price, which OKX keeps apart from the ordinary ones. */
final class OkxAlgoOrders {

  private final OkxApi api;
  private final OkxInstruments instruments;

  /** What the orders placed here wait for: OKX does not name a trigger's direction. */
  private final RecentMap<ClientOrderId, Trigger> triggers = new RecentMap<>();

  OkxAlgoOrders(OkxApi api, OkxInstruments instruments) {
    this.api = api;
    this.instruments = instruments;
  }

  /** Returns OKX's id of the waiting order. */
  String place(NewOrder order) {
    Map<String, String> body = OkxOrderMapper.algoBody(order);
    // kept before sending: the order may be taken even when the answer is lost
    triggers.put(order.clientOrderId(), order.trigger());
    return api.post("/api/v5/trade/order-algo", body, data -> text(data.path(0), "algoId"));
  }

  void cancel(Instrument instrument, ClientOrderId id) {
    api.post(
        "/api/v5/trade/cancel-algos",
        List.of(Map.of("instId", OkxOrderMapper.instId(instrument), "algoClOrdId", id.value())),
        data -> data);
  }

  Optional<JsonNode> find(ClientOrderId id) {
    try {
      JsonNode data =
          api.get("/api/v5/trade/order-algo", Map.of("algoClOrdId", id.value()), answer -> answer);
      return data.isEmpty() ? Optional.empty() : Optional.of(data.get(0));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  List<JsonNode> waiting(Instrument instrument) {
    return list("/api/v5/trade/orders-algo-pending", query(instrument));
  }

  /** The waiting orders of all instruments. */
  List<JsonNode> waiting() {
    return list("/api/v5/trade/orders-algo-pending", query());
  }

  /** The name of each conditional order behind the ordinary orders it made, by their ids. */
  Map<String, String> namesByOrderId(Instrument instrument) {
    Map<String, String> query = query(instrument);
    query.put("state", "effective");
    Map<String, String> names = new LinkedHashMap<>();
    for (JsonNode algo : list("/api/v5/trade/orders-algo-history", query)) {
      String name = optional(algo, "algoClOrdId");
      if (!name.isEmpty()) {
        madeBy(algo).forEach(orderId -> names.put(orderId, name));
      }
    }
    return names;
  }

  /** The ids of the ordinary orders a triggered order made. */
  static List<String> madeBy(JsonNode algo) {
    List<String> made = new ArrayList<>();
    algo.path("ordIdList").forEach(orderId -> made.add(orderId.asText()));
    String single = optional(algo, "ordId");
    if (made.isEmpty() && !single.isEmpty()) {
      made.add(single);
    }
    return made;
  }

  /**
   * The trigger of a conditional order: as placed here, or for one still waiting, the side of the
   * present price it lies on. A fired order placed elsewhere has none to tell.
   */
  Trigger triggerOf(JsonNode algo, Instrument instrument) {
    Trigger known = triggerOf(OkxOrderMapper.clientId(algo));
    if (known != null || !"live".equals(optional(algo, "state"))) {
      return known;
    }
    BigDecimal price = number(algo, "triggerPx");
    return new Trigger(
        price,
        price.compareTo(instruments.lastPrice(instrument)) > 0
            ? Trigger.Direction.RISES_TO
            : Trigger.Direction.FALLS_TO);
  }

  Trigger triggerOf(ClientOrderId id) {
    return triggers.get(id).orElse(null);
  }

  private List<JsonNode> list(String path, Map<String, String> query) {
    List<JsonNode> all = new ArrayList<>();
    JsonNode page;
    do {
      page = api.get(path, query, data -> data);
      page.forEach(all::add);
      if (!page.isEmpty()) {
        query.put("after", page.get(page.size() - 1).path("algoId").asText());
      }
    } while (page.size() == OkxOrders.PAGE);
    return all;
  }

  private static Map<String, String> query(Instrument instrument) {
    Map<String, String> query = query();
    query.put("instId", OkxOrderMapper.instId(instrument));
    return query;
  }

  private static Map<String, String> query() {
    Map<String, String> query = new LinkedHashMap<>();
    query.put("ordType", OkxOrderMapper.TRIGGER);
    query.put("instType", OkxOrderMapper.SPOT);
    query.put("limit", Integer.toString(OkxOrders.PAGE));
    return query;
  }
}
