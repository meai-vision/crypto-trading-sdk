package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.ReadBack;
import com.meaivision.trading.base.spot.SpotOrders;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.util.RecentMap;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * KuCoin only acknowledges an order or a cancellation and carries it out afterwards, so what became
 * of it is read back. The order is never sent a second time for that.
 */
final class KucoinOrders implements SpotOrders {

  private static final String ORDERS = "/api/v1/hf/orders";

  private final KucoinApi api;
  private final KucoinInstruments instruments;
  private final ReadBack readBack;

  /** KuCoin's trades name an order only by KuCoin's id. */
  private final RecentMap<String, ClientOrderId> names = new RecentMap<>();

  KucoinOrders(KucoinApi api, KucoinInstruments instruments, Consumer<Duration> pause) {
    this.api = api;
    this.instruments = instruments;
    this.readBack = new ReadBack(pause);
  }

  @Override
  public Order place(NewOrder order) {
    if (order.isConditional()) {
      throw new NotSupportedException("Conditional orders are not offered on KuCoin yet");
    }
    String orderId = api.post(ORDERS, KucoinOrderMapper.body(order), data -> text(data, "orderId"));
    remember(orderId, order.clientOrderId());
    return readBack.placed(order, orderId, () -> find(order.instrument(), order.clientOrderId()));
  }

  @Override
  public Order cancel(Instrument instrument, ClientOrderId clientOrderId) {
    find(instrument, clientOrderId)
        .filter(order -> order.status().isOpen())
        .orElseThrow(() -> new UnknownOrderException("No open order " + clientOrderId));
    api.delete(byName(clientOrderId), symbol(instrument), data -> data);
    return readBack.cancelled(clientOrderId, () -> find(instrument, clientOrderId));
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
  /** KuCoin lists open orders by pair only, so it is first asked which pairs have any. */
  @Override
  public List<Order> open() {
    List<String> symbols =
        api.get(
            ORDERS + "/active/symbols",
            Map.of(),
            data -> {
              List<String> listed = new ArrayList<>();
              data.path("symbols").forEach(symbol -> listed.add(symbol.asText()));
              return listed;
            });
    return symbols.stream()
        .flatMap(symbol -> open(instruments.instrument(symbol)).stream())
        .toList();
  }

  ClientOrderId nameOf(String orderId, Instrument instrument) {
    Optional<ClientOrderId> known = names.get(orderId);
    if (known.isPresent()) {
      return known.get();
    }
    return lookUp(ORDERS + "/" + orderId, instrument)
        .map(Order::clientOrderId)
        .orElseGet(() -> new ClientOrderId("kucoin-" + orderId));
  }

  void remember(String orderId, ClientOrderId name) {
    names.put(orderId, name);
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

  private static String byName(ClientOrderId id) {
    return ORDERS + "/client-order/" + id.value();
  }

  private static Map<String, String> symbol(Instrument instrument) {
    return Map.of("symbol", KucoinOrderMapper.symbol(instrument));
  }
}
