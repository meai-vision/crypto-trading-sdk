package com.meaivision.trading.gate.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.DirectScheduler;
import com.meaivision.trading.base.spot.contract.FakeVenueServer;
import com.meaivision.trading.base.spot.contract.FakeVenueServer.Answer;
import com.meaivision.trading.base.spot.contract.FakeVenueServer.Request;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.Capabilities;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.util.JsonUtils;
import com.meaivision.trading.simulator.Fees;
import com.meaivision.trading.simulator.SimulatedExchange;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * Gate's protocol, as its documentation describes it, in front of the simulated exchange. It shows
 * that the adapter speaks the documented protocol; it cannot show that the documentation is what
 * Gate does.
 */
final class FakeGate implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", null);

  private static final Capabilities PLAIN_ORDERS = new Capabilities(false, false, false, false);

  final SimulatedExchange market =
      new SimulatedExchange(PLAIN_ORDERS, Fees.STANDARD, Clock.systemUTC());
  private final GateSigner signer = new GateSigner(KEYS);
  private final List<ClientOrderId> placed = new CopyOnWriteArrayList<>();
  private final FakeVenueServer server;
  private boolean refuseSubscription;
  private int subscriptions;

  FakeGate(BigDecimal price) {
    market.list(
        new InstrumentRules(
            BTC,
            new BigDecimal("0.01"),
            new BigDecimal("0.001"),
            new BigDecimal("0.001"),
            new BigDecimal("5"),
            TradingStatus.TRADING));
    market.deposit("USDT", new BigDecimal("1000"));
    market.trade(BTC, price, BigDecimal.ONE);
    server = new FakeVenueServer(this::serve, this::fromClient);
  }

  GateSpotExchange open() {
    GateEndpoints endpoints = new GateEndpoints(server.rest(), server.rest());
    return GateSpotExchange.open(endpoints, KEYS, server.connector(), new DirectScheduler());
  }

  void move(BigDecimal to) {
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  void refuseSubscription() {
    refuseSubscription = true;
  }

  void answerNextOrderWith(int status, String body) {
    server.answerNextWriteWith(status, body);
  }

  List<String> calls() {
    return server.calls();
  }

  @Override
  public void close() {
    server.close();
  }

  private void fromClient(String text) {
    JsonNode message = JsonUtils.convertToJsonTree(text);
    String channel = message.path("channel").asText();
    boolean genuine =
        !refuseSubscription
            && signer
                .subscription(channel, message.path("time").asLong())
                .get("SIGN")
                .equals(message.path("auth").path("SIGN").asText());
    Map<String, Object> answer = new LinkedHashMap<>();
    answer.put("channel", channel);
    answer.put("event", "subscribe");
    answer.put("error", genuine ? null : Map.of("code", 4, "message", "authentication fail"));
    server.pushJson(answer);
    if (genuine && ++subscriptions == 2) {
      stream();
    }
  }

  private void stream() {
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                if (event instanceof OrderEvent.Filled filled) {
                  push("spot.usertrades", trade(filled.fill()));
                  push("spot.orders", pushed(filled.order()));
                } else if (event instanceof OrderEvent.OrderUpdated updated) {
                  push("spot.orders", pushed(updated.order()));
                }
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void push(String channel, Map<String, Object> item) {
    server.pushJson(Map.of("channel", channel, "event", "update", "result", List.of(item)));
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("SIGN") != null) {
        verify(request);
      }
      int status = request.method().equals("POST") ? 201 : 200;
      return new Answer(status, handle(request));
    } catch (SpotException e) {
      return new Answer(400, Map.of("label", label(e), "message", String.valueOf(e.getMessage())));
    } catch (RuntimeException e) {
      return new Answer(400, Map.of("label", "INVALID_PARAM_VALUE", "message", "fake: " + e));
    }
  }

  private static String label(SpotException refusal) {
    return switch (refusal) {
      case InsufficientBalanceException e -> "BALANCE_NOT_ENOUGH";
      case UnknownOrderException e -> "ORDER_NOT_FOUND";
      default -> "INVALID_PARAM_VALUE";
    };
  }

  private void verify(Request request) {
    String timestamp = request.header().apply("Timestamp");
    String body = request.body().isEmpty() ? null : request.body();
    ApiRequest received =
        new ApiRequest(
            ApiRequest.Method.valueOf(request.method()),
            request.path(),
            request.query(),
            body,
            Map.of(),
            true,
            1);
    long age = Instant.now().getEpochSecond() - Long.parseLong(timestamp);
    if (!KEYS.apiKey().equals(request.header().apply("KEY"))
        || !signer
            .hmac(GateSigner.signed(received, timestamp))
            .equals(request.header().apply("SIGN"))
        || Math.abs(age) > 60) {
      throw new IllegalStateException("bad signature, key or time stamp");
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    String path = request.path().substring("/api/v4".length());
    if (path.startsWith("/spot/currency_pairs/")) {
      return pair(path.substring("/spot/currency_pairs/".length()));
    }
    if (path.startsWith("/spot/orders/")) {
      Order order = find(path.substring("/spot/orders/".length()));
      if (request.method().equals("DELETE")) {
        return describe(market.orders().cancel(BTC, order.clientOrderId()));
      }
      return describe(order);
    }
    return switch (request.method() + " " + path) {
      case "GET /spot/time" -> Map.of("server_time", System.currentTimeMillis());
      case "GET /spot/accounts" -> accounts();
      case "GET /spot/open_orders" -> openByPair();
      case "GET /spot/orders" -> list(query.get("status"));
      case "GET /spot/my_trades" -> trades(query);
      case "POST /spot/orders" -> place(JsonUtils.convertToJsonTree(request.body()));
      default -> throw new IllegalStateException("no such endpoint: " + path);
    };
  }

  private static Object pair(String pair) {
    if (!"BTC_USDT".equals(pair)) {
      throw new IllegalStateException("INVALID_CURRENCY_PAIR");
    }
    return Map.of(
        "id", "BTC_USDT",
        "base", "BTC",
        "quote", "USDT",
        "precision", 2,
        "amount_precision", 3,
        "min_base_amount", "0.001",
        "min_quote_amount", "5",
        "trade_status", "tradable");
  }

  private Object accounts() {
    return Stream.of("BTC", "USDT")
        .map(market.account()::balance)
        .map(
            balance ->
                Map.of(
                    "currency", balance.asset(),
                    "available", balance.free().toPlainString(),
                    "locked", balance.locked().toPlainString()))
        .toList();
  }

  private List<Order> all() {
    return placed.stream().flatMap(id -> market.orders().find(BTC, id).stream()).toList();
  }

  /** As on Gate, the caller's text finds only an order that is still open. */
  private Order find(String id) {
    return all().stream()
        .filter(
            order ->
                order.exchangeOrderId().equals(id)
                    || order.status().isOpen()
                        && GateOrderMapper.text(order.clientOrderId()).equals(id))
        .findFirst()
        .orElseThrow(() -> new UnknownOrderException("Order not found"));
  }

  private Object openByPair() {
    List<Object> open = list("open");
    return open.isEmpty()
        ? List.of()
        : List.of(Map.of("currency_pair", "BTC_USDT", "total", open.size(), "orders", open));
  }

  private List<Object> list(String status) {
    boolean open = "open".equals(status);
    return all().stream()
        .filter(order -> order.status().isOpen() == open)
        .<Object>map(this::describe)
        .toList();
  }

  private Object place(JsonNode body) {
    String text = body.path("text").asText();
    boolean atMarket = "market".equals(body.path("type").asText());
    boolean buy = "buy".equals(body.path("side").asText());
    if (!text.startsWith("t-") || atMarket && buy) {
      throw new IllegalStateException("an order Gate would refuse or misread");
    }
    ClientOrderId id = new ClientOrderId(text.substring(2));
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : "poc".equals(body.path("time_in_force").asText())
                ? SpotOrderType.LIMIT_MAKER
                : SpotOrderType.LIMIT;
    // the events of a placement are pushed before it returns
    placed.add(id);
    Order order =
        market
            .orders()
            .place(
                new NewOrder(
                    BTC,
                    buy ? Side.BUY : Side.SELL,
                    type,
                    new BigDecimal(body.path("amount").asText()),
                    atMarket ? null : new BigDecimal(body.path("price").asText()),
                    null,
                    null,
                    id));
    return describe(order);
  }

  private Map<String, Object> describe(Order order) {
    Map<String, Object> item = common(order);
    item.put(
        "status",
        switch (order.status()) {
          case NEW, PARTIALLY_FILLED -> "open";
          case FILLED -> "closed";
          case CANCELED, EXPIRED, REJECTED -> "cancelled";
        });
    return item;
  }

  private Map<String, Object> pushed(Order order) {
    Map<String, Object> item = common(order);
    item.put("event", order.status().isOpen() ? "update" : "finish");
    return item;
  }

  private static Map<String, Object> common(Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", order.exchangeOrderId());
    item.put("text", GateOrderMapper.text(order.clientOrderId()));
    item.put("currency_pair", "BTC_USDT");
    item.put("type", order.type() == SpotOrderType.MARKET ? "market" : "limit");
    item.put("time_in_force", order.type() == SpotOrderType.LIMIT_MAKER ? "poc" : "gtc");
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    item.put("amount", order.quantity().toPlainString());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put("filled_amount", order.filledQuantity().toPlainString());
    item.put("create_time_ms", order.updatedAt().toEpochMilli());
    item.put("update_time_ms", order.updatedAt().toEpochMilli());
    return item;
  }

  private Object trades(Map<String, String> query) {
    long from = Long.parseLong(query.get("from"));
    long to = Long.parseLong(query.get("to"));
    if (to - from > 30L * 24 * 3600 + 1) {
      throw new IllegalStateException("more than thirty days");
    }
    int limit = Integer.parseInt(query.get("limit"));
    int skip = (Integer.parseInt(query.get("page")) - 1) * limit;
    List<Fill> newestFirst =
        new ArrayList<>(
            market.account().fills(BTC, Instant.EPOCH).stream()
                .filter(f -> f.time().getEpochSecond() >= from && f.time().getEpochSecond() < to)
                .toList()
                .reversed());
    return newestFirst.stream().skip(skip).limit(limit).map(this::trade).toList();
  }

  private Map<String, Object> trade(Fill fill) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", fill.tradeId());
    item.put("order_id", fill.exchangeOrderId());
    item.put("currency_pair", "BTC_USDT");
    item.put("text", GateOrderMapper.text(fill.clientOrderId()));
    item.put("side", fill.side() == Side.BUY ? "buy" : "sell");
    item.put("amount", fill.quantity().toPlainString());
    item.put("price", fill.price().toPlainString());
    item.put("fee", fill.fee().toPlainString());
    item.put("fee_currency", fill.feeAsset());
    // with a fraction, as Gate writes it
    item.put("create_time_ms", fill.time().toEpochMilli() + ".000");
    return item;
  }
}
