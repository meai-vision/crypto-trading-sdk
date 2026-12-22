package com.meaivision.trading.bybit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.contract.DirectScheduler;
import com.meaivision.trading.base.spot.contract.FakeVenueServer;
import com.meaivision.trading.base.spot.contract.FakeVenueServer.Answer;
import com.meaivision.trading.base.spot.contract.FakeVenueServer.Request;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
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
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.util.JsonUtils;
import com.meaivision.trading.simulator.Fees;
import com.meaivision.trading.simulator.SimulatedExchange;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Bybit's protocol, as its documentation describes it, in front of the simulated exchange. It shows
 * that the adapter speaks the documented protocol; it cannot show that the documentation is what
 * Bybit does.
 */
final class FakeBybit implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", null);

  private static final Capabilities NO_PAIRS = new Capabilities(true, true, false, false);

  final SimulatedExchange market =
      new SimulatedExchange(NO_PAIRS, Fees.STANDARD, Clock.systemUTC());
  private final BybitSigner signer = new BybitSigner(KEYS);
  private final Map<ClientOrderId, BigDecimal> placedAt = new ConcurrentHashMap<>();
  private final FakeVenueServer server;
  private BigDecimal price;
  private BigDecimal priceBeforeNextOrder;
  private boolean hideOrders;
  private boolean refuseLogin;

  FakeBybit(BigDecimal price) {
    this.price = price;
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

  BybitSpotExchange open() {
    BybitEndpoints endpoints = new BybitEndpoints(server.rest(), URI.create("ws://unused"));
    return BybitSpotExchange.open(
        endpoints, KEYS, server.connector(), new DirectScheduler(), pause -> {});
  }

  void move(BigDecimal to) {
    price = to;
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  /** The market moves between the adapter's look at the price and its order. */
  void moveBeforeNextOrder(BigDecimal to) {
    priceBeforeNextOrder = to;
  }

  /** Orders are taken but do not show in any list, as for a moment on the real exchange. */
  void hideOrders() {
    hideOrders = true;
  }

  void refuseLogin() {
    refuseLogin = true;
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
    String operation = message.path("op").asText();
    if ("auth".equals(operation)) {
      server.pushJson(Map.of("op", "auth", "success", loginIsGenuine(message.path("args"))));
    } else if ("subscribe".equals(operation)) {
      server.pushJson(Map.of("op", "subscribe", "success", true));
      stream();
    }
  }

  private boolean loginIsGenuine(JsonNode arguments) {
    long expires = arguments.path(1).asLong();
    return !refuseLogin
        && KEYS.apiKey().equals(arguments.path(0).asText())
        && expires > System.currentTimeMillis()
        && signer.hmac("GET/realtime" + expires).equals(arguments.path(2).asText());
  }

  private void stream() {
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                if (event instanceof OrderEvent.OrderUpdated updated) {
                  push("order.spot", describe(updated.order(), "lastPriceOnCreated"));
                } else if (event instanceof OrderEvent.Filled filled) {
                  push("execution.spot", execution(filled.fill(), filled.order()));
                }
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void push(String topic, Map<String, Object> item) {
    server.pushJson(Map.of("topic", topic, "data", List.of(item)));
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("X-BAPI-SIGN") != null) {
        verify(request);
      }
      return new Answer(200, envelope(0, "OK", handle(request)));
    } catch (SpotException e) {
      return new Answer(200, envelope(code(e), e.getMessage(), Map.of()));
    } catch (RuntimeException e) {
      return new Answer(200, envelope(10001, "fake: " + e, Map.of()));
    }
  }

  private static Map<String, Object> envelope(int code, String message, Object result) {
    return Map.of("retCode", code, "retMsg", message, "result", result);
  }

  private static int code(SpotException refusal) {
    return switch (refusal) {
      case DuplicateOrderException e -> 170141;
      case InsufficientBalanceException e -> 170131;
      case UnknownOrderException e -> 170213;
      default -> 170130;
    };
  }

  private void verify(Request request) {
    String timestamp = request.header().apply("X-BAPI-TIMESTAMP");
    String window = request.header().apply("X-BAPI-RECV-WINDOW");
    String sent = request.method().equals("GET") ? request.rawQuery() : request.body();
    long age = System.currentTimeMillis() - Long.parseLong(timestamp);
    if (!KEYS.apiKey().equals(request.header().apply("X-BAPI-API-KEY"))
        || !signer
            .hmac(timestamp + KEYS.apiKey() + window + sent)
            .equals(request.header().apply("X-BAPI-SIGN"))
        || Math.abs(age) > Long.parseLong(window)) {
      throw new IllegalStateException("bad signature, key or time stamp: " + sent);
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    return switch (request.method() + " " + request.path()) {
      case "GET /v5/market/time" -> Map.of("timeNano", System.currentTimeMillis() + "000000");
      case "GET /v5/market/instruments-info" -> Map.of("list", instruments(query.get("symbol")));
      case "GET /v5/market/tickers" ->
          Map.of("list", List.of(Map.of("lastPrice", price.toPlainString())));
      case "GET /v5/account/wallet-balance" -> wallet();
      case "GET /v5/order/realtime", "GET /v5/order/history" -> list(query);
      case "GET /v5/execution/list" -> executions(query);
      case "POST /v5/order/create" -> create(JsonUtils.convertToJsonTree(request.body()));
      case "POST /v5/order/cancel" -> cancel(JsonUtils.convertToJsonTree(request.body()));
      default -> throw new IllegalStateException("no such endpoint: " + request.path());
    };
  }

  private static List<Object> instruments(String symbol) {
    if (!"BTCUSDT".equals(symbol)) {
      return List.of();
    }
    return List.of(
        Map.of(
            "symbol", "BTCUSDT",
            "status", "Trading",
            "baseCoin", "BTC",
            "quoteCoin", "USDT",
            "priceFilter", Map.of("tickSize", "0.01"),
            "lotSizeFilter",
                Map.of("basePrecision", "0.001", "minOrderQty", "0.001", "minOrderAmt", "5")));
  }

  private Object wallet() {
    List<Object> coins =
        Stream.of("BTC", "USDT")
            .map(market.account()::balance)
            .<Object>map(
                balance ->
                    Map.of(
                        "coin", balance.asset(),
                        "walletBalance", balance.total().toPlainString(),
                        "locked", balance.locked().toPlainString()))
            .toList();
    return Map.of("list", List.of(Map.of("coin", coins)));
  }

  private Object list(Map<String, String> query) {
    List<Order> orders = new ArrayList<>();
    if (!hideOrders) {
      if (query.containsKey("orderLinkId")) {
        ClientOrderId id = new ClientOrderId(query.get("orderLinkId"));
        market.orders().find(BTC, id).ifPresent(orders::add);
      } else {
        orders.addAll(market.orders().open(BTC));
      }
    }
    return Map.of(
        "list",
        orders.stream().map(order -> describe(order, "basePrice")).toList(),
        "nextPageCursor",
        "");
  }

  private Object executions(Map<String, String> query) {
    long start = Long.parseLong(query.get("startTime"));
    long end = Long.parseLong(query.get("endTime"));
    if (end - start > 7L * 24 * 60 * 60 * 1000) {
      throw new IllegalStateException("more than seven days");
    }
    int from = Integer.parseInt(query.getOrDefault("cursor", "0"));
    int limit = Integer.parseInt(query.get("limit"));
    List<Fill> within =
        market.account().fills(BTC, Instant.EPOCH).stream()
            .filter(f -> f.time().toEpochMilli() >= start && f.time().toEpochMilli() <= end)
            .toList()
            .reversed();
    int to = Math.min(within.size(), from + limit);
    return Map.of(
        "list",
        within.subList(Math.min(from, to), to).stream().map(f -> execution(f, null)).toList(),
        "nextPageCursor",
        to < within.size() ? Integer.toString(to) : "");
  }

  private Object create(JsonNode body) {
    boolean plainMarket = "Market".equals(body.path("orderType").asText());
    if (plainMarket && !"baseCoin".equals(body.path("marketUnit").asText())) {
      throw new IllegalStateException("a market order not sized in the coin");
    }
    if (priceBeforeNextOrder != null) {
      move(priceBeforeNextOrder);
      priceBeforeNextOrder = null;
    }
    NewOrder order = newOrder(body);
    placedAt.put(order.clientOrderId(), price);
    Order placed = market.orders().place(order);
    return Map.of("orderId", placed.exchangeOrderId(), "orderLinkId", order.clientOrderId());
  }

  /** A spot trigger names no direction: it follows from where the price is, as on Bybit. */
  private NewOrder newOrder(JsonNode body) {
    boolean limit = "Limit".equals(body.path("orderType").asText());
    NewOrder order =
        new NewOrder(
            BTC,
            "Buy".equals(body.path("side").asText()) ? Side.BUY : Side.SELL,
            !limit
                ? SpotOrderType.MARKET
                : "PostOnly".equals(body.path("timeInForce").asText())
                    ? SpotOrderType.LIMIT_MAKER
                    : SpotOrderType.LIMIT,
            new BigDecimal(body.path("qty").asText()),
            limit ? new BigDecimal(body.path("price").asText()) : null,
            null,
            null,
            new ClientOrderId(body.path("orderLinkId").asText()));
    if (!body.has("triggerPrice")) {
      return order;
    }
    if (!"StopOrder".equals(body.path("orderFilter").asText())) {
      throw new IllegalStateException("a conditional order not marked as one");
    }
    BigDecimal trigger = new BigDecimal(body.path("triggerPrice").asText());
    return order.when(
        new Trigger(
            trigger,
            trigger.compareTo(price) > 0
                ? Trigger.Direction.RISES_TO
                : Trigger.Direction.FALLS_TO));
  }

  private Object cancel(JsonNode body) {
    ClientOrderId id = new ClientOrderId(body.path("orderLinkId").asText());
    Order order = market.orders().find(BTC, id).orElseThrow();
    String filter = order.trigger() == null ? "Order" : "StopOrder";
    if (!filter.equals(body.path("orderFilter").asText())) {
      throw new UnknownOrderException("Order does not exist.");
    }
    market.orders().cancel(BTC, id);
    return Map.of("orderId", order.exchangeOrderId(), "orderLinkId", id);
  }

  private Map<String, Object> describe(Order order, String priceField) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("category", "spot");
    item.put("symbol", "BTCUSDT");
    item.put("orderId", order.exchangeOrderId());
    item.put("orderLinkId", order.clientOrderId().value());
    item.put("side", order.side() == Side.BUY ? "Buy" : "Sell");
    item.put("orderType", order.type() == SpotOrderType.MARKET ? "Market" : "Limit");
    item.put("timeInForce", order.type() == SpotOrderType.LIMIT_MAKER ? "PostOnly" : "GTC");
    item.put("qty", order.quantity().toPlainString());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put(
        "triggerPrice", order.trigger() == null ? "" : order.trigger().price().toPlainString());
    item.put("triggerDirection", 0);
    item.put(priceField, placedAt.getOrDefault(order.clientOrderId(), price).toPlainString());
    item.put("cumExecQty", order.filledQuantity().toPlainString());
    item.put("orderStatus", word(order));
    item.put("updatedTime", Long.toString(order.updatedAt().toEpochMilli()));
    return item;
  }

  private static String word(Order order) {
    return switch (order.status()) {
      case NEW -> order.trigger() == null ? "New" : "Untriggered";
      case PARTIALLY_FILLED -> "PartiallyFilled";
      case FILLED -> "Filled";
      case CANCELED, EXPIRED -> "Cancelled";
      case REJECTED -> "Rejected";
    };
  }

  private Map<String, Object> execution(Fill fill, Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("category", "spot");
    item.put("symbol", "BTCUSDT");
    item.put("execType", "Trade");
    item.put("execId", fill.tradeId());
    item.put("orderId", fill.exchangeOrderId());
    item.put("orderLinkId", fill.clientOrderId().value());
    item.put("side", fill.side() == Side.BUY ? "Buy" : "Sell");
    item.put("execPrice", fill.price().toPlainString());
    item.put("execQty", fill.quantity().toPlainString());
    item.put("execFee", fill.fee().toPlainString());
    item.put("feeCurrency", fill.feeAsset());
    item.put("execTime", Long.toString(fill.time().toEpochMilli()));
    if (order != null) {
      item.put("orderType", order.type() == SpotOrderType.MARKET ? "Market" : "Limit");
      item.put("orderPrice", order.price() == null ? "0" : order.price().toPlainString());
      item.put("orderQty", order.quantity().toPlainString());
      item.put(
          "leavesQty",
          order.status() == SpotOrderStatus.FILLED
              ? "0"
              : order.remainingQuantity().toPlainString());
    }
    return item;
  }
}
