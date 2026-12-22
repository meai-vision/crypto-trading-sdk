package com.meaivision.trading.kucoin.spot;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * KuCoin's protocol, as its documentation describes it, in front of the simulated exchange. It
 * shows that the adapter speaks the documented protocol; it cannot show that the documentation is
 * what KuCoin does.
 */
final class FakeKucoin implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", "test-pass");

  private static final Capabilities PLAIN_ORDERS = new Capabilities(false, false, false, false);

  final SimulatedExchange market =
      new SimulatedExchange(PLAIN_ORDERS, Fees.STANDARD, Clock.systemUTC());
  private final KucoinSigner signer = new KucoinSigner(KEYS);

  /** Ids of every order placed, in the order they came. */
  private final List<ClientOrderId> placed = new ArrayList<>();

  private final Map<String, BigDecimal> sizes = new ConcurrentHashMap<>();
  private final FakeVenueServer server;
  private int addresses;
  private boolean hideOrders;
  private boolean hideTrades;
  private boolean refuseSubscription;

  FakeKucoin(BigDecimal price) {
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

  KucoinSpotExchange open() {
    return KucoinSpotExchange.open(
        server.rest(),
        KEYS,
        address ->
            handler -> {
              // as the real connector does: a fresh address, with its token, for every connection
              address.get();
              var connection = server.connector().connect(handler);
              server.pushJson(Map.of("id", "w", "type", "welcome"));
              return connection;
            },
        new DirectScheduler(),
        pause -> {});
  }

  void move(BigDecimal to) {
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  int streamAddressesGiven() {
    return addresses;
  }

  /** Orders are taken but cannot be looked up, as for a moment on the real exchange. */
  void hideOrders() {
    hideOrders = true;
  }

  /** The list of trades lags the stream. */
  void hideTrades() {
    hideTrades = true;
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
    if (!"subscribe".equals(message.path("type").asText())) {
      return;
    }
    if (refuseSubscription) {
      server.pushJson(Map.of("type", "error", "code", 401, "data", "token is invalid"));
      return;
    }
    server.pushJson(Map.of("id", message.path("id").asText(), "type", "ack"));
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                push(event);
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  /** KuCoin sends one push for a match, without the fee. */
  private void push(OrderEvent event) {
    Order order;
    Map<String, Object> data;
    if (event instanceof OrderEvent.Filled filled) {
      order = filled.order();
      data = push(order, "match");
      data.put("tradeId", filled.fill().tradeId());
      data.put("matchPrice", filled.fill().price().toPlainString());
      data.put("matchSize", filled.fill().quantity().toPlainString());
    } else if (event instanceof OrderEvent.OrderUpdated updated
        && updated.order().status() != SpotOrderStatus.PARTIALLY_FILLED) {
      order = updated.order();
      data =
          push(
              order,
              switch (order.status()) {
                case FILLED -> "filled";
                case CANCELED, EXPIRED, REJECTED -> "canceled";
                default -> "open";
              });
    } else {
      return;
    }
    server.pushJson(Map.of("type", "message", "topic", "/spotMarket/tradeOrdersV2", "data", data));
  }

  private Map<String, Object> push(Order order, String type) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("symbol", "BTC-USDT");
    data.put("clientOid", order.clientOrderId().value());
    data.put("orderId", order.exchangeOrderId());
    data.put("orderType", order.type() == SpotOrderType.MARKET ? "market" : "limit");
    data.put("side", order.side() == Side.BUY ? "buy" : "sell");
    data.put("type", type);
    data.put("size", order.quantity().toPlainString());
    data.put("price", order.price() == null ? "0" : order.price().toPlainString());
    data.put("filledSize", order.filledQuantity().toPlainString());
    data.put("ts", order.updatedAt().toEpochMilli() + "000000");
    return data;
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("KC-API-SIGN") != null) {
        verify(request);
      }
      return new Answer(200, Map.of("code", "200000", "data", handle(request)));
    } catch (NoSuchPair e) {
      return new Answer(200, Map.of("code", "900001", "msg", e.getMessage()));
    } catch (SpotException e) {
      return new Answer(200, Map.of("code", code(e), "msg", String.valueOf(e.getMessage())));
    } catch (RuntimeException e) {
      return new Answer(200, Map.of("code", "400100", "msg", "fake: " + e));
    }
  }

  private static final class NoSuchPair extends RuntimeException {
    NoSuchPair(String message) {
      super(message);
    }
  }

  private static String code(SpotException refusal) {
    return switch (refusal) {
      case DuplicateOrderException e -> "102426";
      case InsufficientBalanceException e -> "200004";
      // the real wording for a missing order is all KuCoin gives
      case UnknownOrderException e -> "400100";
      default -> "400100";
    };
  }

  private void verify(Request request) {
    String timestamp = request.header().apply("KC-API-TIMESTAMP");
    String path =
        request.rawQuery() == null || request.rawQuery().isEmpty()
            ? request.path()
            : request.path() + "?" + request.rawQuery();
    long age = System.currentTimeMillis() - Long.parseLong(timestamp);
    if (!KEYS.apiKey().equals(request.header().apply("KC-API-KEY"))
        || !signer.hmac(KEYS.passphrase()).equals(request.header().apply("KC-API-PASSPHRASE"))
        || !"3".equals(request.header().apply("KC-API-KEY-VERSION"))
        || !signer
            .hmac(timestamp + request.method() + path + request.body())
            .equals(request.header().apply("KC-API-SIGN"))
        || Math.abs(age) > 5000) {
      throw new IllegalStateException("bad signature, key or time stamp: " + path);
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    String path = request.path();
    String call = request.method() + " " + path;
    if (path.startsWith("/api/v2/symbols/")) {
      return symbol(path.substring("/api/v2/symbols/".length()));
    }
    if (path.startsWith("/api/v1/hf/orders/client-order/")) {
      ClientOrderId id = new ClientOrderId(path.substring(path.lastIndexOf('/') + 1));
      return request.method().equals("DELETE") ? cancel(id) : describe(find(id));
    }
    return switch (call) {
      case "GET /api/v1/timestamp" -> System.currentTimeMillis();
      case "GET /api/v1/accounts" -> accounts();
      case "GET /api/v1/hf/orders/active/symbols" -> activeSymbols();
      case "GET /api/v1/hf/orders/active" ->
          market.orders().open(BTC).stream().map(this::describe).toList();
      case "GET /api/v1/hf/fills" -> fills(query);
      case "POST /api/v1/hf/orders" -> place(JsonUtils.convertToJsonTree(request.body()));
      case "POST /api/v1/bullet-private" -> token();
      default -> {
        if (call.startsWith("GET /api/v1/hf/orders/")) {
          yield describe(byExchangeId(path.substring(path.lastIndexOf('/') + 1)));
        }
        throw new IllegalStateException("no such endpoint: " + path);
      }
    };
  }

  private Object token() {
    addresses++;
    return Map.of(
        "token",
        "t" + addresses,
        "instanceServers",
        List.of(Map.of("endpoint", "wss://unused", "pingInterval", 18000)));
  }

  private static Object symbol(String symbol) {
    if (!"BTC-USDT".equals(symbol)) {
      // the real answer, word for word
      throw new NoSuchPair("Trading pair " + symbol + " does not exist.");
    }
    return Map.of(
        "symbol", "BTC-USDT",
        "baseCurrency", "BTC",
        "quoteCurrency", "USDT",
        "priceIncrement", "0.01",
        "baseIncrement", "0.001",
        "baseMinSize", "0.001",
        "minFunds", "5",
        "enableTrading", true);
  }

  private Object activeSymbols() {
    List<String> symbols =
        market.orders().open().stream()
            .map(order -> order.instrument().base() + "-" + order.instrument().quote())
            .distinct()
            .toList();
    return Map.of("symbols", symbols);
  }

  private Object accounts() {
    return Stream.of("BTC", "USDT")
        .map(market.account()::balance)
        .map(
            balance ->
                Map.of(
                    "currency", balance.asset(),
                    "type", "trade",
                    "available", balance.free().toPlainString(),
                    "holds", balance.locked().toPlainString()))
        .toList();
  }

  private Order find(ClientOrderId id) {
    if (hideOrders) {
      throw new UnknownOrderException("order not exist");
    }
    return market
        .orders()
        .find(BTC, id)
        .orElseThrow(() -> new UnknownOrderException("order not exist"));
  }

  private Order byExchangeId(String orderId) {
    return placed.stream()
        .map(this::find)
        .filter(order -> order.exchangeOrderId().equals(orderId))
        .findFirst()
        .orElseThrow(() -> new UnknownOrderException("order not exist"));
  }

  private Object place(JsonNode body) {
    boolean atMarket = "market".equals(body.path("type").asText());
    ClientOrderId id = new ClientOrderId(body.path("clientOid").asText());
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : body.path("postOnly").asBoolean() ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
    Order order =
        market
            .orders()
            .place(
                new NewOrder(
                    BTC,
                    "buy".equals(body.path("side").asText()) ? Side.BUY : Side.SELL,
                    type,
                    new BigDecimal(body.path("size").asText()),
                    atMarket ? null : new BigDecimal(body.path("price").asText()),
                    null,
                    null,
                    id));
    placed.add(id);
    sizes.put(order.exchangeOrderId(), order.quantity());
    return Map.of("orderId", order.exchangeOrderId(), "clientOid", id);
  }

  private Object cancel(ClientOrderId id) {
    market.orders().cancel(BTC, id);
    return Map.of("clientOid", id);
  }

  private Map<String, Object> describe(Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", order.exchangeOrderId());
    item.put("clientOid", order.clientOrderId().value());
    item.put("symbol", "BTC-USDT");
    item.put("type", order.type() == SpotOrderType.MARKET ? "market" : "limit");
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    item.put("postOnly", order.type() == SpotOrderType.LIMIT_MAKER);
    item.put("size", order.quantity().toPlainString());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put("dealSize", order.filledQuantity().toPlainString());
    item.put("active", order.status().isOpen());
    item.put(
        "cancelExist",
        order.status() == SpotOrderStatus.CANCELED || order.status() == SpotOrderStatus.EXPIRED);
    item.put("createdAt", order.updatedAt().toEpochMilli());
    item.put("lastUpdatedAt", order.updatedAt().toEpochMilli());
    return item;
  }

  private Object fills(Map<String, String> query) {
    List<Fill> newestFirst =
        hideTrades
            ? List.of()
            : market.account().fills(BTC, Instant.EPOCH).stream()
                .filter(fill -> within(fill, query))
                .toList()
                .reversed();
    int from = Integer.parseInt(query.getOrDefault("lastId", "0"));
    int limit = Integer.parseInt(query.get("limit"));
    int to = Math.min(newestFirst.size(), from + limit);
    List<Object> items =
        newestFirst.subList(Math.min(from, to), to).stream().map(this::trade).toList();
    return Map.of("items", items, "lastId", to);
  }

  private static boolean within(Fill fill, Map<String, String> query) {
    if (query.containsKey("orderId")) {
      return fill.exchangeOrderId().equals(query.get("orderId"));
    }
    long start = Long.parseLong(query.get("startAt"));
    long end = Long.parseLong(query.get("endAt"));
    if (end - start > 7L * 24 * 60 * 60 * 1000) {
      throw new IllegalStateException("more than seven days");
    }
    return fill.time().toEpochMilli() >= start && fill.time().toEpochMilli() <= end;
  }

  private Object trade(Fill fill) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("symbol", "BTC-USDT");
    item.put("tradeId", fill.tradeId());
    item.put("orderId", fill.exchangeOrderId());
    item.put("side", fill.side() == Side.BUY ? "buy" : "sell");
    item.put("price", fill.price().toPlainString());
    item.put("size", fill.quantity().toPlainString());
    item.put("fee", fill.fee().toPlainString());
    item.put("feeCurrency", fill.feeAsset());
    item.put("createdAt", fill.time().toEpochMilli());
    return item;
  }
}
