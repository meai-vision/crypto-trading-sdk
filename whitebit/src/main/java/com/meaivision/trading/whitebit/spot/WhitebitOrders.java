package com.meaivision.trading.whitebit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.util.RecentMap;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * WhiteBIT answers with the order as it stands. It writes its history some time after an order has
 * closed, so the closed orders this program has seen are remembered too.
 */
final class WhitebitOrders implements SpotOrders {

  private static final String OPEN = "/api/v4/orders";
  private static final String HISTORY = "/api/v4/trade-account/order/history";
  private static final int PAGE = 100;

  private final WhitebitApi api;
  private final WhitebitInstruments instruments;
  private final ReadBack readBack;

  /** By WhiteBIT's id. An order that has closed never changes again. */
  private final RecentMap<String, Order> closed = new RecentMap<>();

  private final RecentMap<ClientOrderId, String> exchangeIds = new RecentMap<>();

  WhitebitOrders(WhitebitApi api, WhitebitInstruments instruments, ReadBack readBack) {
    this.api = api;
    this.instruments = instruments;
    this.readBack = readBack;
  }

  @Override
  public Order place(NewOrder order) {
    Map<String, Object> body = WhitebitOrderMapper.body(order);
    if (order.isConditional()) {
      requireNotReached(order);
    }
    return remembered(
        api.change(
            WhitebitOrderMapper.path(order),
            body,
            answer -> WhitebitOrderMapper.listed(answer, order.instrument(), false)));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("market", WhitebitOrderMapper.market(instrument));
    body.put("clientOrderId", clientOrderId.value());
    return remembered(
        api.change(
            "/api/v4/order/cancel",
            body,
            answer -> WhitebitOrderMapper.listed(answer, instrument, true)));
  }

  @Override
  public Optional<Order> find(Instrument instrument, ClientOrderId clientOrderId) {
    Map<String, Object> wanted = Map.of("clientOrderId", clientOrderId.value());
    return openOne(instrument, wanted)
        .or(() -> past(instrument, wanted))
        .or(() -> exchangeIds.get(clientOrderId).flatMap(closed::get));
  }

  /**
   * The order a trade belongs to, showing at least that trade. The stream may tell of a trade
   * before WhiteBIT lists the order's new state.
   */
  Order ofTrade(Instrument instrument, String exchangeId, BigDecimal traded) {
    Map<String, Object> wanted = Map.of("orderId", Long.parseLong(exchangeId));
    return readBack
        .await(
            () ->
                closed
                    .get(exchangeId)
                    .or(() -> openOne(instrument, wanted))
                    .or(() -> past(instrument, wanted)),
            order -> order.filledQuantity().compareTo(traded) >= 0)
        .orElseThrow(
            () -> new IllegalStateException("WhiteBIT does not show order " + exchangeId + " yet"));
  }

  /** Keeps a closed order, for when WhiteBIT's history does not show it yet. */
  Order remembered(Order order) {
    if (!order.status().isOpen()) {
      closed.put(order.exchangeOrderId(), order);
      exchangeIds.put(order.clientOrderId(), order.exchangeOrderId());
    }
    return order;
  }

  @Override
  public List<Order> open(Instrument instrument) {
    return unexecuted(market(instrument)).stream()
        .map(node -> WhitebitOrderMapper.listed(node, instrument, false))
        .toList();
  }

  @Override
  public List<Order> open() {
    return unexecuted(Map.of()).stream()
        .map(
            node ->
                WhitebitOrderMapper.listed(
                    node, instruments.instrument(text(node, "market")), false))
        .toList();
  }

  private List<JsonNode> unexecuted(Map<String, Object> which) {
    List<JsonNode> unexecuted = new ArrayList<>();
    for (int offset = 0; ; offset += PAGE) {
      Map<String, Object> query = new LinkedHashMap<>(which);
      query.put("limit", PAGE);
      query.put("offset", offset);
      JsonNode page = api.query(OPEN, query, answer -> answer);
      page.forEach(unexecuted::add);
      if (page.size() < PAGE) {
        return unexecuted;
      }
    }
  }

  private Optional<Order> openOne(Instrument instrument, Map<String, Object> wanted) {
    Map<String, Object> query = market(instrument);
    query.putAll(wanted);
    try {
      return api.query(
          OPEN,
          query,
          answer ->
              answer.isEmpty()
                  ? Optional.empty()
                  : Optional.of(WhitebitOrderMapper.listed(answer.get(0), instrument, false)));
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  /** The newest of the past orders with this id: an id may be used again once an order closes. */
  private Optional<Order> past(Instrument instrument, Map<String, Object> wanted) {
    Map<String, Object> query = market(instrument);
    query.putAll(wanted);
    try {
      return api.query(
          HISTORY,
          query,
          answer -> {
            List<JsonNode> found = new ArrayList<>();
            answer.path(WhitebitOrderMapper.market(instrument)).forEach(found::add);
            return found.stream()
                .max(Comparator.comparing(node -> number(node, "ctime")))
                .map(node -> remembered(WhitebitOrderMapper.listed(node, instrument, true)));
          });
    } catch (UnknownOrderException e) {
      return Optional.empty();
    }
  }

  /** WhiteBIT does not say what it does with a trigger the price has passed already. */
  private void requireNotReached(NewOrder order) {
    String market = WhitebitOrderMapper.market(order.instrument());
    BigDecimal last =
        api.publicGet("/api/v4/public/ticker", answer -> number(answer.path(market), "last_price"));
    if (order.trigger().isReachedBy(last)) {
      throw new OrderRejectedException("The trigger is reached already, the price is " + last);
    }
  }

  private static Map<String, Object> market(Instrument instrument) {
    Map<String, Object> query = new LinkedHashMap<>();
    query.put("market", WhitebitOrderMapper.market(instrument));
    return query;
  }
}
