package com.meaivision.trading.okx.spot;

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
 * OKX's protocol, as far as its documentation could be read, in front of the simulated exchange. It
 * shows that the adapter is consistent with that reading; it cannot show that OKX behaves so.
 *
 * <p>A conditional order is kept as an algo order and, as on OKX, the order it makes when it
 * triggers has a name of its own.
 */
final class FakeOkx implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", "test-pass");

  private static final Capabilities NO_PAIRS = new Capabilities(true, true, false, false);

  final SimulatedExchange market =
      new SimulatedExchange(NO_PAIRS, Fees.STANDARD, Clock.systemUTC());
  private final OkxSigner signer = new OkxSigner(KEYS);

  /** Names of the conditional orders among the simulator's. */
  private final List<ClientOrderId> algos = new ArrayList<>();

  private final Map<ClientOrderId, SpotOrderStatus> failedAlgos = new ConcurrentHashMap<>();
  private final FakeVenueServer server;
  private BigDecimal price;
  private BigDecimal priceBeforeNextOrder;
  private boolean hideOrders;
  private boolean refuseLogin;
  private boolean refuseAlgoCancel;

  FakeOkx(BigDecimal price) {
    this.price = price;
    market.list(
        new InstrumentRules(
            BTC,
            new BigDecimal("0.01"),
            new BigDecimal("0.001"),
            new BigDecimal("0.06"),
            BigDecimal.ZERO,
            TradingStatus.TRADING));
    market.deposit("USDT", new BigDecimal("1000"));
    market.trade(BTC, price, BigDecimal.ONE);
    server = new FakeVenueServer(this::serve, this::fromClient);
  }

  OkxSpotExchange open() {
    OkxEndpoints endpoints = new OkxEndpoints(server.rest(), URI.create("ws://unused"), true);
    return OkxSpotExchange.open(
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

  /** Orders are taken but cannot be looked up, as for a moment on the real exchange. */
  void hideOrders() {
    hideOrders = true;
  }

  void refuseLogin() {
    refuseLogin = true;
  }

  void refuseAlgoCancel() {
    refuseAlgoCancel = true;
  }

  void answerNextOrderWith(int status, String body) {
    server.answerNextWriteWith(status, body);
  }

  /** Makes a later look at a conditional order find that it could not be carried out. */
  void fail(ClientOrderId algo) {
    market.orders().cancel(BTC, algo);
    failedAlgos.put(algo, SpotOrderStatus.REJECTED);
  }

  void push(String text) {
    server.push(text);
  }

  List<String> calls() {
    return server.calls();
  }

  @Override
  public void close() {
    server.close();
  }

  private void fromClient(String text) {
    if ("ping".equals(text)) {
      server.push("pong");
      return;
    }
    JsonNode message = JsonUtils.convertToJsonTree(text);
    String operation = message.path("op").asText();
    if ("login".equals(operation)) {
      boolean genuine = loginIsGenuine(message.path("args").path(0));
      server.pushJson(
          genuine
              ? Map.of("event", "login", "code", "0")
              : Map.of("event", "error", "code", "60009", "msg", "Login failed."));
    } else if ("subscribe".equals(operation)) {
      server.pushJson(Map.of("event", "subscribe", "arg", message.path("args").path(0)));
      stream();
    }
  }

  private boolean loginIsGenuine(JsonNode login) {
    String seconds = login.path("timestamp").asText();
    return !refuseLogin
        && KEYS.apiKey().equals(login.path("apiKey").asText())
        && KEYS.passphrase().equals(login.path("passphrase").asText())
        && Math.abs(Instant.now().getEpochSecond() - Long.parseLong(seconds)) < 30
        && signer.hmac(seconds + "GET/users/self/verify").equals(login.path("sign").asText());
  }

  private void stream() {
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

  /** OKX sends one push for an order's change, carrying the trade where there was one. */
  private void push(OrderEvent event) {
    Map<String, Object> item;
    if (event instanceof OrderEvent.Filled filled) {
      item = describe(filled.order());
      Fill fill = filled.fill();
      item.put("tradeId", fill.tradeId());
      item.put("fillPx", fill.price().toPlainString());
      item.put("fillSz", fill.quantity().toPlainString());
      item.put("fillFee", fill.fee().negate().toPlainString());
      item.put("fillFeeCcy", fill.feeAsset());
      item.put("fillTime", Long.toString(fill.time().toEpochMilli()));
    } else if (event instanceof OrderEvent.OrderUpdated updated
        && updated.order().status() != SpotOrderStatus.FILLED
        && updated.order().status() != SpotOrderStatus.PARTIALLY_FILLED
        && !isWaitingAlgo(updated.order())) {
      item = describe(updated.order());
    } else {
      return;
    }
    server.pushJson(
        Map.of("arg", Map.of("channel", "orders", "instType", "SPOT"), "data", List.of(item)));
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("OK-ACCESS-SIGN") != null) {
        verify(request);
      }
      if (!"1".equals(request.header().apply("x-simulated-trading"))) {
        throw new IllegalStateException("a demo request without the demo header");
      }
      return new Answer(200, envelope("0", "", handle(request)));
    } catch (SpotException e) {
      String code = code(e);
      // a refused order answers with the reason beside its own entry
      return request.method().equals("POST")
          ? new Answer(
              200, envelope("1", "", List.of(Map.of("sCode", code, "sMsg", e.getMessage()))))
          : new Answer(200, envelope(code, e.getMessage(), List.of()));
    } catch (RuntimeException e) {
      return new Answer(200, envelope("50000", "fake: " + e, List.of()));
    }
  }

  private static Map<String, Object> envelope(String code, String message, Object data) {
    return Map.of("code", code, "msg", message, "data", data);
  }

  private static String code(SpotException refusal) {
    return switch (refusal) {
      case DuplicateOrderException e -> "51016";
      case InsufficientBalanceException e -> "51008";
      case UnknownOrderException e -> "51603";
      default -> "51000";
    };
  }

  private void verify(Request request) {
    String timestamp = request.header().apply("OK-ACCESS-TIMESTAMP");
    String path =
        request.rawQuery() == null || request.rawQuery().isEmpty()
            ? request.path()
            : request.path() + "?" + request.rawQuery();
    String body = request.body() == null ? "" : request.body();
    long age = System.currentTimeMillis() - Instant.parse(timestamp).toEpochMilli();
    if (!KEYS.apiKey().equals(request.header().apply("OK-ACCESS-KEY"))
        || !KEYS.passphrase().equals(request.header().apply("OK-ACCESS-PASSPHRASE"))
        || !signer
            .hmac(timestamp + request.method() + path + body)
            .equals(request.header().apply("OK-ACCESS-SIGN"))
        || Math.abs(age) > 30_000) {
      throw new IllegalStateException("bad signature, key or time stamp: " + path);
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    return switch (request.method() + " " + request.path()) {
      case "GET /api/v5/public/time" ->
          List.of(Map.of("ts", Long.toString(System.currentTimeMillis())));
      case "GET /api/v5/public/instruments" -> instruments(query.get("instId"));
      case "GET /api/v5/market/ticker" -> List.of(Map.of("last", price.toPlainString()));
      case "GET /api/v5/account/balance" -> balances();
      case "GET /api/v5/trade/order" -> List.of(ordinary(query));
      case "GET /api/v5/trade/orders-pending" -> pending(false);
      case "GET /api/v5/trade/order-algo" -> List.of(algo(query.get("algoClOrdId")));
      case "GET /api/v5/trade/orders-algo-pending" -> pending(true);
      case "GET /api/v5/trade/orders-algo-history" -> fired();
      case "GET /api/v5/trade/fills-history" -> fills(query);
      case "POST /api/v5/trade/order" -> place(JsonUtils.convertToJsonTree(request.body()));
      case "POST /api/v5/trade/order-algo" ->
          placeAlgo(JsonUtils.convertToJsonTree(request.body()));
      case "POST /api/v5/trade/cancel-order" -> cancel(JsonUtils.convertToJsonTree(request.body()));
      case "POST /api/v5/trade/cancel-algos" ->
          cancelAlgo(JsonUtils.convertToJsonTree(request.body()).path(0));
      default -> throw new IllegalStateException("no such endpoint: " + request.path());
    };
  }

  private static List<Object> instruments(String instId) {
    if (!"BTC-USDT".equals(instId)) {
      return List.of();
    }
    return List.of(
        Map.of(
            "instId", "BTC-USDT",
            "state", "live",
            "baseCcy", "BTC",
            "quoteCcy", "USDT",
            "tickSz", "0.01",
            "lotSz", "0.001",
            "minSz", "0.06"));
  }

  private Object balances() {
    List<Object> details =
        Stream.of("BTC", "USDT")
            .map(market.account()::balance)
            .<Object>map(
                balance ->
                    Map.of(
                        "ccy", balance.asset(),
                        "availBal", balance.free().toPlainString(),
                        "frozenBal", balance.locked().toPlainString()))
            .toList();
    return List.of(Map.of("details", details));
  }

  /** The name of the ordinary order a conditional one made: nobody gave it one. */
  private static boolean isWaiting(Order order) {
    return order.status() == SpotOrderStatus.NEW;
  }

  private boolean isWaitingAlgo(Order order) {
    return algos.contains(order.clientOrderId()) && isWaiting(order);
  }

  private boolean isFiredAlgo(Order order) {
    return algos.contains(order.clientOrderId())
        && (order.status() == SpotOrderStatus.FILLED
            || order.status() == SpotOrderStatus.PARTIALLY_FILLED);
  }

  private Order simulated(ClientOrderId id) {
    return market
        .orders()
        .find(BTC, id)
        .orElseThrow(() -> new UnknownOrderException("Order does not exist."));
  }

  private Object ordinary(Map<String, String> query) {
    if (hideOrders) {
      throw new UnknownOrderException("Order does not exist.");
    }
    if (query.containsKey("ordId")) {
      return describe(
          ids().stream()
              .map(this::simulated)
              .filter(order -> order.exchangeOrderId().equals(query.get("ordId")))
              .findFirst()
              .orElseThrow(() -> new UnknownOrderException("Order does not exist.")));
    }
    ClientOrderId id = new ClientOrderId(query.get("clOrdId"));
    if (algos.contains(id)) {
      throw new UnknownOrderException("Order does not exist.");
    }
    return describe(simulated(id));
  }

  private List<ClientOrderId> ids() {
    List<ClientOrderId> ids = new ArrayList<>(algos);
    market.orders().open(BTC).forEach(order -> ids.add(order.clientOrderId()));
    market.account().fills(BTC, Instant.EPOCH).forEach(fill -> ids.add(fill.clientOrderId()));
    return ids;
  }

  private Object pending(boolean conditional) {
    return market.orders().open().stream()
        .filter(order -> isWaitingAlgo(order) == conditional)
        .map(order -> conditional ? describeAlgo(order) : describe(order))
        .toList();
  }

  private Object algo(String name) {
    ClientOrderId id = new ClientOrderId(name);
    if (hideOrders || !algos.contains(id)) {
      throw new UnknownOrderException("Order does not exist.");
    }
    return describeAlgo(simulated(id));
  }

  private Object fired() {
    return algos.stream()
        .map(this::simulated)
        .filter(this::isFiredAlgo)
        .map(this::describeAlgo)
        .toList();
  }

  private Object fills(Map<String, String> query) {
    long begin = Long.parseLong(query.get("begin"));
    int limit = Integer.parseInt(query.get("limit"));
    List<Fill> newestFirst =
        market.account().fills(BTC, Instant.EPOCH).stream()
            .filter(f -> f.time().toEpochMilli() >= begin)
            .toList()
            .reversed();
    int from = 0;
    if (query.containsKey("after")) {
      while (!newestFirst.get(from).tradeId().equals(query.get("after"))) {
        from++;
      }
      from++;
    }
    return newestFirst.subList(from, Math.min(newestFirst.size(), from + limit)).stream()
        .map(this::trade)
        .toList();
  }

  private Map<String, Object> trade(Fill fill) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("instId", "BTC-USDT");
    item.put("billId", fill.tradeId());
    item.put("tradeId", fill.tradeId());
    item.put("ordId", fill.exchangeOrderId());
    item.put("clOrdId", algos.contains(fill.clientOrderId()) ? "" : fill.clientOrderId().value());
    item.put("side", fill.side() == Side.BUY ? "buy" : "sell");
    item.put("fillPx", fill.price().toPlainString());
    item.put("fillSz", fill.quantity().toPlainString());
    item.put("fee", fill.fee().negate().toPlainString());
    item.put("feeCcy", fill.feeAsset());
    item.put("ts", Long.toString(fill.time().toEpochMilli()));
    return item;
  }

  private Object place(JsonNode body) {
    boolean atMarket = "market".equals(body.path("ordType").asText());
    if (atMarket && !"base_ccy".equals(body.path("tgtCcy").asText())) {
      throw new IllegalStateException("a market order not sized in the coin");
    }
    ClientOrderId id = new ClientOrderId(body.path("clOrdId").asText());
    String ordType = body.path("ordType").asText();
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : "post_only".equals(ordType) ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
    Order placed =
        market.orders().place(order(body, type, atMarket ? null : body.path("px").asText(), id));
    return List.of(Map.of("ordId", placed.exchangeOrderId(), "clOrdId", id, "sCode", "0"));
  }

  private static NewOrder order(JsonNode body, SpotOrderType type, String limit, ClientOrderId id) {
    if (!"cash".equals(body.path("tdMode").asText())) {
      throw new IllegalStateException("not a cash order");
    }
    return new NewOrder(
        BTC,
        "buy".equals(body.path("side").asText()) ? Side.BUY : Side.SELL,
        type,
        new BigDecimal(body.path("sz").asText()),
        limit == null ? null : new BigDecimal(limit),
        null,
        null,
        id);
  }

  /** The direction follows from where the price is, as on OKX. */
  private Object placeAlgo(JsonNode body) {
    if (priceBeforeNextOrder != null) {
      move(priceBeforeNextOrder);
      priceBeforeNextOrder = null;
    }
    boolean atMarket = "-1".equals(body.path("orderPx").asText());
    ClientOrderId id = new ClientOrderId(body.path("algoClOrdId").asText());
    BigDecimal trigger = new BigDecimal(body.path("triggerPx").asText());
    NewOrder order =
        order(
                body,
                atMarket ? SpotOrderType.MARKET : SpotOrderType.LIMIT,
                atMarket ? null : body.path("orderPx").asText(),
                id)
            .when(
                new Trigger(
                    trigger,
                    trigger.compareTo(price) > 0
                        ? Trigger.Direction.RISES_TO
                        : Trigger.Direction.FALLS_TO));
    algos.add(id);
    Order placed = market.orders().place(order);
    return List.of(Map.of("algoId", "a" + placed.exchangeOrderId(), "sCode", "0"));
  }

  private Object cancel(JsonNode body) {
    String ordId = body.path("ordId").asText();
    Order order =
        market.orders().open(BTC).stream()
            .filter(open -> open.exchangeOrderId().equals(ordId))
            .findFirst()
            .orElseThrow(() -> new UnknownOrderException("Cancellation failed."));
    market.orders().cancel(BTC, order.clientOrderId());
    return List.of(Map.of("ordId", ordId, "sCode", "0"));
  }

  private Object cancelAlgo(JsonNode body) {
    ClientOrderId id = new ClientOrderId(body.path("algoClOrdId").asText());
    if (refuseAlgoCancel) {
      throw new UnknownOrderException("Cancellation failed.");
    }
    market.orders().cancel(BTC, id);
    return List.of(Map.of("algoClOrdId", id, "sCode", "0"));
  }

  private Map<String, Object> describe(Order order) {
    boolean madeByAlgo = algos.contains(order.clientOrderId());
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("instId", "BTC-USDT");
    item.put("ordId", order.exchangeOrderId());
    item.put("clOrdId", madeByAlgo ? "" : order.clientOrderId().value());
    item.put("algoClOrdId", madeByAlgo ? order.clientOrderId().value() : "");
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    item.put(
        "ordType",
        switch (order.type()) {
          case MARKET -> "market";
          case LIMIT_MAKER -> "post_only";
          case LIMIT -> "limit";
        });
    item.put("sz", order.quantity().toPlainString());
    item.put("px", order.price() == null ? "" : order.price().toPlainString());
    item.put("accFillSz", order.filledQuantity().toPlainString());
    item.put(
        "state",
        switch (order.status()) {
          case NEW -> "live";
          case PARTIALLY_FILLED -> "partially_filled";
          case FILLED -> "filled";
          case CANCELED, EXPIRED, REJECTED -> "canceled";
        });
    item.put("uTime", Long.toString(order.updatedAt().toEpochMilli()));
    return item;
  }

  private Map<String, Object> describeAlgo(Order order) {
    boolean fired = isFiredAlgo(order);
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("instId", "BTC-USDT");
    item.put("algoId", "a" + order.exchangeOrderId());
    item.put("algoClOrdId", order.clientOrderId().value());
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    item.put("sz", order.quantity().toPlainString());
    item.put("triggerPx", order.trigger().price().toPlainString());
    item.put("ordPx", order.price() == null ? "-1" : order.price().toPlainString());
    item.put("ordIdList", fired ? List.of(order.exchangeOrderId()) : List.of());
    item.put(
        "state",
        failedAlgos.containsKey(order.clientOrderId())
            ? "order_failed"
            : fired ? "effective" : order.status().isOpen() ? "live" : "canceled");
    item.put("uTime", Long.toString(order.updatedAt().toEpochMilli()));
    return item;
  }
}
