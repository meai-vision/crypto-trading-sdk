package com.meaivision.trading.binance.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.OrderEventListener;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Fill;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.spot.model.ProtectiveExit;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamHandler;
import com.meaivision.trading.base.util.JsonUtils;
import com.meaivision.trading.simulator.SimulatedExchange;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Binance's protocol, as its documentation describes it, in front of the simulated exchange. It
 * shows that the adapter speaks the documented protocol; it cannot show that the documentation is
 * what Binance does.
 */
final class FakeBinance implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", null);

  static {
    // without it every answer of the JDK's server waits for a delayed acknowledgement
    System.setProperty("sun.net.httpserver.nodelay", "true");
  }

  final SimulatedExchange market = new SimulatedExchange();
  final List<String> calls = new ArrayList<>();
  private final BinanceSigner signer = new BinanceSigner(KEYS);
  private final Map<String, ClientOrderId> orderIds = new ConcurrentHashMap<>();
  private final ExecutorService threads = Executors.newCachedThreadPool();
  private final HttpServer server;
  private final Map<ClientOrderId, ProtectiveExit> pairs = new ConcurrentHashMap<>();
  private StreamHandler stream;
  private int cancellations;

  /** When set, the next order call is carried out but answered with this instead. */
  private String lostAnswer;

  private int lostStatus;
  private boolean refuseSubscription;

  FakeBinance(BigDecimal price) {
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
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    server.createContext("/", this::serve);
    server.setExecutor(threads);
    server.start();
  }

  BinanceEndpoints endpoints() {
    URI rest = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    return new BinanceEndpoints(rest, URI.create("ws://unused"));
  }

  BinanceSpotExchange open() {
    return BinanceSpotExchange.open(endpoints(), KEYS, connector(), new DirectScheduler());
  }

  void answerNextOrderWith(int status, String body) {
    lostStatus = status;
    lostAnswer = body;
  }

  void refuseSubscriptions() {
    refuseSubscription = true;
  }

  /** A message as it is, to test what the adapter does with one it cannot read. */
  void sendRaw(String message) {
    stream.onMessage(message);
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private StreamConnector connector() {
    return handler -> {
      stream = handler;
      return new StreamConnection() {
        @Override
        public void send(String text) {
          subscribe(JsonUtils.convertToJsonTree(text));
        }

        @Override
        public void ping() {}

        @Override
        public void close() {}
      };
    };
  }

  private void subscribe(JsonNode request) {
    Map<String, String> signed = new TreeMap<>();
    request
        .path("params")
        .fields()
        .forEachRemaining(p -> signed.put(p.getKey(), p.getValue().asText()));
    String signature = signed.remove("signature");
    String payload =
        signed.entrySet().stream()
            .map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining("&"));
    boolean genuine =
        "userDataStream.subscribe.signature".equals(request.path("method").asText())
            && signer.hmac(payload).equals(signature)
            && request.path("params").path("timestamp").isIntegralNumber();
    if (refuseSubscription || !genuine) {
      stream.onMessage("{\"status\":401,\"error\":{\"code\":-2015,\"msg\":\"Invalid API-key.\"}}");
      return;
    }
    stream.onMessage("{\"status\":200,\"result\":{\"subscriptionId\":0}}");
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                report(event);
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void report(OrderEvent event) {
    if (event instanceof OrderEvent.OrderUpdated updated) {
      send(executionReport(updated.order(), null));
    } else if (event instanceof OrderEvent.Filled filled) {
      send(executionReport(filled.order(), filled.fill()));
    }
  }

  private Map<String, Object> executionReport(Order order, Fill fill) {
    boolean canceled = order.status() == SpotOrderStatus.CANCELED;
    Map<String, Object> event = new LinkedHashMap<>();
    event.put("e", "executionReport");
    event.put("s", "BTCUSDT");
    // a cancellation names the cancel request in "c" and the order in "C"
    event.put("c", canceled ? "cancel" + ++cancellations : order.clientOrderId().value());
    event.put("C", canceled ? order.clientOrderId().value() : "");
    event.put("i", number(order.exchangeOrderId()));
    event.put("S", order.side().name());
    event.put("o", type(order));
    event.put("q", order.quantity().toPlainString());
    event.put("p", price(order.price()));
    event.put("P", price(order.trigger() == null ? null : order.trigger().price()));
    event.put("x", fill != null ? "TRADE" : order.status().name());
    event.put("X", order.status().name());
    event.put("z", order.filledQuantity().toPlainString());
    event.put("T", order.updatedAt().toEpochMilli());
    event.put("t", fill == null ? -1 : number(fill.tradeId()));
    event.put("l", fill == null ? "0" : fill.quantity().toPlainString());
    event.put("L", fill == null ? "0" : fill.price().toPlainString());
    event.put("n", fill == null ? "0" : fill.fee().toPlainString());
    event.put("N", fill == null ? null : fill.feeAsset());
    return event;
  }

  private void send(Map<String, Object> event) {
    stream.onMessage(JsonUtils.convertToJson(Map.of("subscriptionId", 0, "event", event)));
  }

  private void serve(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    String method = exchange.getRequestMethod();
    String raw = exchange.getRequestURI().getRawQuery();
    synchronized (calls) {
      calls.add(method + " " + path);
    }
    int status = 200;
    Object answer;
    try {
      Map<String, String> query = parse(raw);
      if (query.containsKey("signature")) {
        verify(exchange, raw, query);
      }
      answer = handle(method, path, query);
    } catch (SpotException e) {
      status = 400;
      answer = refusal(e);
    } catch (RuntimeException e) {
      status = 400;
      answer = Map.of("code", -1100, "msg", "fake: " + e);
    }
    String body = JsonUtils.convertToJson(answer);
    if (lostAnswer != null && !method.equals("GET")) {
      status = lostStatus;
      body = lostAnswer;
      lostAnswer = null;
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private void verify(HttpExchange exchange, String raw, Map<String, String> query) {
    String payload = raw.substring(0, raw.indexOf("&signature="));
    long age = System.currentTimeMillis() - Long.parseLong(query.get("timestamp"));
    if (!KEYS.apiKey().equals(exchange.getRequestHeaders().getFirst("X-MBX-APIKEY"))
        || !signer.hmac(payload).equals(query.get("signature"))
        || Math.abs(age) > Long.parseLong(query.get("recvWindow"))) {
      throw new IllegalStateException("bad signature, key or time stamp: " + payload);
    }
  }

  private Object handle(String method, String path, Map<String, String> query) {
    return switch (method + " " + path) {
      case "GET /api/v3/time" -> Map.of("serverTime", System.currentTimeMillis());
      case "GET /api/v3/exchangeInfo" -> exchangeInfo(query.get("symbol"));
      case "GET /api/v3/account" -> account();
      case "GET /api/v3/myTrades" -> trades(query);
      case "GET /api/v3/order" -> describe(find(query));
      case "GET /api/v3/allOrders" -> allOrders(query);
      case "GET /api/v3/openOrders" ->
          market.orders().open(BTC).stream().map(this::describe).toList();
      case "POST /api/v3/order" -> describe(remember(market.orders().place(newOrder(query))));
      case "DELETE /api/v3/order" -> cancel(query);
      case "POST /api/v3/orderList/oco" -> pair(query);
      default -> throw new IllegalStateException("no such endpoint: " + method + " " + path);
    };
  }

  private Object exchangeInfo(String symbol) {
    if (!"BTCUSDT".equals(symbol)) {
      throw new UnknownSymbol();
    }
    return Map.of(
        "symbols",
        List.of(
            Map.of(
                "symbol", "BTCUSDT",
                "status", "TRADING",
                "baseAsset", "BTC",
                "quoteAsset", "USDT",
                "filters",
                    List.of(
                        Map.of("filterType", "PRICE_FILTER", "tickSize", "0.01000000"),
                        Map.of(
                            "filterType", "LOT_SIZE",
                            "minQty", "0.00100000",
                            "stepSize", "0.00100000"),
                        Map.of("filterType", "NOTIONAL", "minNotional", "5.00000000")))));
  }

  private static final class UnknownSymbol extends SpotException {
    UnknownSymbol() {
      super("Invalid symbol.");
    }
  }

  private Object account() {
    List<Object> balances = new ArrayList<>();
    for (String asset : List.of("BTC", "USDT")) {
      var balance = market.account().balance(asset);
      balances.add(
          Map.of(
              "asset", asset,
              "free", balance.free().toPlainString(),
              "locked", balance.locked().toPlainString()));
    }
    return Map.of("balances", balances);
  }

  private Object trades(Map<String, String> query) {
    long fromId = Long.parseLong(query.getOrDefault("fromId", "0"));
    Instant since = Instant.ofEpochMilli(Long.parseLong(query.getOrDefault("startTime", "0")));
    return market.account().fills(BTC, since).stream()
        .filter(fill -> number(fill.tradeId()) >= fromId)
        .limit(Long.parseLong(query.get("limit")))
        .map(
            fill ->
                Map.of(
                    "id", number(fill.tradeId()),
                    "orderId", number(fill.exchangeOrderId()),
                    "price", fill.price().toPlainString(),
                    "qty", fill.quantity().toPlainString(),
                    "commission", fill.fee().toPlainString(),
                    "commissionAsset", fill.feeAsset(),
                    "time", fill.time().toEpochMilli(),
                    "isBuyer", fill.side() == Side.BUY))
        .toList();
  }

  private Order find(Map<String, String> query) {
    ClientOrderId id = new ClientOrderId(query.get("origClientOrderId"));
    return market.orders().find(BTC, id).orElseThrow(NoSuchOrder::new);
  }

  /** Those placed past the protocol are known from the account's fills. */
  private Object allOrders(Map<String, String> query) {
    Map<Long, String> all = new TreeMap<>();
    market
        .account()
        .fills(BTC, Instant.EPOCH)
        .forEach(f -> all.put(number(f.exchangeOrderId()), f.clientOrderId().value()));
    orderIds.forEach((number, id) -> all.put(Long.valueOf(number), id.value()));
    long from = Long.parseLong(query.get("orderId"));
    return all.entrySet().stream()
        .filter(order -> order.getKey() >= from)
        .limit(Long.parseLong(query.get("limit")))
        .map(order -> Map.of("orderId", order.getKey(), "clientOrderId", order.getValue()))
        .toList();
  }

  private static final class NoSuchOrder extends SpotException {
    NoSuchOrder() {
      super("Order does not exist.");
    }
  }

  private Order remember(Order order) {
    orderIds.put(String.valueOf(number(order.exchangeOrderId())), order.clientOrderId());
    return order;
  }

  private Object cancel(Map<String, String> query) {
    ClientOrderId id = new ClientOrderId(query.get("origClientOrderId"));
    Order canceled = market.orders().cancel(BTC, id);
    ProtectiveExit pair = pairs.get(id);
    if (pair == null) {
      return cancellationReport(canceled);
    }
    // half of a pair takes the other with it, and the answer is about both: no order at the top
    List<Object> reports =
        Stream.of(pair.takeId(), pair.stopId())
            .map(leg -> cancellationReport(market.orders().find(BTC, leg).orElseThrow()))
            .toList();
    return Map.of("contingencyType", "OCO", "orderReports", reports);
  }

  private Object cancellationReport(Order canceled) {
    Map<String, Object> report = new LinkedHashMap<>(describe(canceled));
    report.put("origClientOrderId", canceled.clientOrderId().value());
    report.put("clientOrderId", "cancelRequest");
    return report;
  }

  private Object pair(Map<String, String> query) {
    if (!"SELL".equals(query.get("side"))
        || !"LIMIT_MAKER".equals(query.get("aboveType"))
        || !"STOP_LOSS".equals(query.get("belowType"))) {
      throw new IllegalStateException("unexpected pair " + query);
    }
    ProtectiveExit exit =
        new ProtectiveExit(
            BTC,
            new BigDecimal(query.get("quantity")),
            new BigDecimal(query.get("abovePrice")),
            new BigDecimal(query.get("belowStopPrice")),
            new ClientOrderId(query.get("aboveClientOrderId")),
            new ClientOrderId(query.get("belowClientOrderId")));
    List<Order> placed = market.protection().orElseThrow().place(exit);
    pairs.put(exit.takeId(), exit);
    pairs.put(exit.stopId(), exit);
    return Map.of("orderReports", placed.stream().map(o -> describe(remember(o))).toList());
  }

  /** Binance's table: which type waits for a price above or below the market. */
  private static NewOrder newOrder(Map<String, String> query) {
    String type = query.get("type");
    Side side = Side.valueOf(query.get("side"));
    boolean conditional = type.startsWith("STOP_LOSS") || type.startsWith("TAKE_PROFIT");
    SpotOrderType kind =
        type.equals("LIMIT_MAKER")
            ? SpotOrderType.LIMIT_MAKER
            : type.equals("LIMIT") || type.endsWith("_LIMIT")
                ? SpotOrderType.LIMIT
                : SpotOrderType.MARKET;
    Trigger trigger = null;
    if (conditional) {
      boolean above = type.startsWith("STOP_LOSS") ? side == Side.BUY : side == Side.SELL;
      trigger =
          new Trigger(
              new BigDecimal(query.get("stopPrice")),
              above ? Trigger.Direction.RISES_TO : Trigger.Direction.FALLS_TO);
    }
    if (type.equals("LIMIT") != query.containsKey("timeInForce") && !type.endsWith("_LIMIT")) {
      throw new IllegalStateException("time in force and type do not agree: " + query);
    }
    return new NewOrder(
        BTC,
        side,
        kind,
        new BigDecimal(query.get("quantity")),
        query.containsKey("price") ? new BigDecimal(query.get("price")) : null,
        trigger,
        null,
        new ClientOrderId(query.get("newClientOrderId")));
  }

  private Map<String, Object> describe(Order order) {
    Map<String, Object> answer = new LinkedHashMap<>();
    answer.put("symbol", "BTCUSDT");
    answer.put("orderId", number(order.exchangeOrderId()));
    answer.put("clientOrderId", order.clientOrderId().value());
    answer.put("side", order.side().name());
    answer.put("type", type(order));
    answer.put("origQty", order.quantity().toPlainString());
    answer.put("price", price(order.price()));
    answer.put("stopPrice", price(order.trigger() == null ? null : order.trigger().price()));
    answer.put("executedQty", order.filledQuantity().toPlainString());
    answer.put("status", order.status().name());
    answer.put("transactTime", order.updatedAt().toEpochMilli());
    return answer;
  }

  private static String type(Order order) {
    if (order.trigger() == null) {
      return order.type().name();
    }
    boolean above = order.trigger().direction() == Trigger.Direction.RISES_TO;
    boolean stop = above == (order.side() == Side.BUY);
    String name = stop ? "STOP_LOSS" : "TAKE_PROFIT";
    return order.type() == SpotOrderType.LIMIT ? name + "_LIMIT" : name;
  }

  private static String price(BigDecimal price) {
    return price == null ? "0.00000000" : price.toPlainString();
  }

  /** The simulator numbers orders and trades with a letter in front; Binance with numbers. */
  private static long number(String id) {
    return Long.parseLong(id.substring(1));
  }

  private static Object refusal(SpotException e) {
    if (e instanceof UnknownSymbol) {
      return Map.of("code", -1121, "msg", e.getMessage());
    }
    if (e instanceof NoSuchOrder) {
      return Map.of("code", -2013, "msg", e.getMessage());
    }
    if (e instanceof UnknownOrderException) {
      return Map.of("code", -2011, "msg", "Unknown order sent.");
    }
    if (e instanceof InsufficientBalanceException) {
      return Map.of("code", -2010, "msg", "Account has insufficient balance for requested action.");
    }
    if (e instanceof DuplicateOrderException) {
      return Map.of("code", -2010, "msg", "Duplicate order sent.");
    }
    return Map.of("code", -1013, "msg", "Filter failure: " + e.getMessage());
  }

  private static Map<String, String> parse(String raw) {
    Map<String, String> query = new LinkedHashMap<>();
    if (raw != null) {
      for (String pair : raw.split("&")) {
        int equals = pair.indexOf('=');
        query.put(
            pair.substring(0, equals),
            URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
      }
    }
    return query;
  }
}
