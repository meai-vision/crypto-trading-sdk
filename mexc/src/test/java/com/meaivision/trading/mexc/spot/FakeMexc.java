package com.meaivision.trading.mexc.spot;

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

/**
 * MEXC's protocol, as its documentation describes it, in front of the simulated exchange. It shows
 * that the adapter speaks the documented protocol; it cannot show that the documentation is what
 * MEXC does.
 */
final class FakeMexc implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", null);

  private static final Capabilities PLAIN_ORDERS = new Capabilities(false, false, false, false);
  private static final String CHANNELS =
      "spot@private.orders.v3.api.pb,spot@private.deals.v3.api.pb";

  final SimulatedExchange market =
      new SimulatedExchange(PLAIN_ORDERS, Fees.STANDARD, Clock.systemUTC());
  private final MexcSigner signer = new MexcSigner(KEYS);
  private final List<ClientOrderId> placed = new ArrayList<>();
  private final FakeVenueServer server;
  private boolean hideOrders;
  private boolean refuseSubscription;
  private boolean namesInTrades;
  private String streamKey;

  FakeMexc(BigDecimal price) {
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

  MexcSpotExchange open() {
    return MexcSpotExchange.open(
        server.rest(),
        KEYS,
        address ->
            handler -> {
              streamKey = address.get().getQuery();
              return server.connector().connect(handler);
            },
        new DirectScheduler(),
        pause -> {});
  }

  void move(BigDecimal to) {
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  String streamKey() {
    return streamKey;
  }

  /** Orders are taken but cannot be looked up, as for a moment on the real exchange. */
  void hideOrders() {
    hideOrders = true;
  }

  /** The list of trades may or may not carry the caller's id. */
  void nameTrades() {
    namesInTrades = true;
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
    if (!"SUBSCRIPTION".equals(message.path("method").asText())) {
      return;
    }
    if (refuseSubscription) {
      server.pushJson(
          Map.of("id", 0, "code", 0, "msg", "Not Subscribed successfully! [" + CHANNELS + "]"));
      return;
    }
    server.pushJson(Map.of("id", 0, "code", 0, "msg", CHANNELS));
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                if (event instanceof OrderEvent.Filled filled) {
                  pushDeal(filled.fill());
                  pushOrder(filled.order());
                } else if (event instanceof OrderEvent.OrderUpdated updated) {
                  pushOrder(updated.order());
                }
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void pushOrder(Order order) {
    ProtoWriter body =
        new ProtoWriter()
            .text(1, order.exchangeOrderId())
            .text(2, order.clientOrderId().value())
            .text(3, order.price() == null ? "0" : order.price().toPlainString())
            .text(4, order.quantity().toPlainString())
            .number(
                7,
                order.type() == SpotOrderType.MARKET
                    ? 5
                    : order.type() == SpotOrderType.LIMIT_MAKER ? 2 : 1)
            .number(8, order.side() == Side.BUY ? 1 : 2)
            .text(13, order.filledQuantity().toPlainString())
            .number(
                15,
                switch (order.status()) {
                  case NEW -> 1;
                  case FILLED -> 2;
                  case PARTIALLY_FILLED -> 3;
                  case CANCELED, EXPIRED, REJECTED -> 4;
                });
    push(304, body, order.updatedAt());
  }

  private void pushDeal(Fill fill) {
    ProtoWriter body =
        new ProtoWriter()
            .text(1, fill.price().toPlainString())
            .text(2, fill.quantity().toPlainString())
            .number(4, fill.side() == Side.BUY ? 1 : 2)
            .text(7, fill.tradeId())
            .text(8, fill.clientOrderId().value())
            .text(9, fill.exchangeOrderId())
            .text(10, fill.fee().toPlainString())
            .text(11, fill.feeAsset())
            .number(12, fill.time().toEpochMilli());
    push(306, body, fill.time());
  }

  private void push(int field, ProtoWriter body, Instant sent) {
    server.pushBinary(
        new ProtoWriter()
            .text(1, "channel")
            .text(3, "BTCUSDT")
            .number(6, sent.toEpochMilli())
            .message(field, body)
            .toBytes());
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("X-MEXC-APIKEY") != null) {
        verify(request);
      }
      return new Answer(200, handle(request));
    } catch (SpotException e) {
      return new Answer(400, Map.of("code", code(e), "msg", String.valueOf(e.getMessage())));
    } catch (RuntimeException e) {
      return new Answer(400, Map.of("code", 33333, "msg", "fake: " + e));
    }
  }

  private static int code(SpotException refusal) {
    return switch (refusal) {
      case InsufficientBalanceException e -> 10101;
      case UnknownOrderException e -> -2011;
      default -> 30002;
    };
  }

  private void verify(Request request) {
    String raw = request.rawQuery();
    int at = raw.lastIndexOf("&signature=");
    long age = System.currentTimeMillis() - Long.parseLong(request.query().get("timestamp"));
    if (!KEYS.apiKey().equals(request.header().apply("X-MEXC-APIKEY"))
        || !signer.hmac(raw.substring(0, at)).equals(raw.substring(at + "&signature=".length()))
        || !"application/json".equals(request.header().apply("Content-Type"))
        || Math.abs(age) > 5000) {
      throw new IllegalStateException("bad signature, key, type or time stamp: " + raw);
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    return switch (request.method() + " " + request.path()) {
      case "GET /api/v3/time" -> Map.of("serverTime", System.currentTimeMillis());
      case "GET /api/v3/exchangeInfo" -> Map.of("symbols", symbols(query.get("symbol")));
      case "GET /api/v3/account" -> account();
      case "GET /api/v3/order" -> describe(find(query));
      case "GET /api/v3/openOrders" ->
          market.orders().open(BTC).stream().map(this::describe).toList();
      case "GET /api/v3/myTrades" -> trades(query);
      case "POST /api/v3/order" -> place(query);
      case "DELETE /api/v3/order" -> cancel(query);
      case "POST /api/v3/userDataStream" -> Map.of("listenKey", "key1");
      default -> throw new IllegalStateException("no such endpoint: " + request.path());
    };
  }

  private static List<Object> symbols(String symbol) {
    if (!"BTCUSDT".equals(symbol)) {
      return List.of();
    }
    return List.of(
        Map.of(
            "symbol", "BTCUSDT",
            "status", "1",
            "isSpotTradingAllowed", true,
            "baseAsset", "BTC",
            "quoteAsset", "USDT",
            "baseAssetPrecision", 8,
            "baseSizePrecision", "0.001",
            "quotePrecision", 2,
            "quoteAmountPrecision", "5"));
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

  private Order find(Map<String, String> query) {
    if (hideOrders) {
      throw new UnknownOrderException("Order does not exist.");
    }
    if (query.containsKey("orderId")) {
      return placed.stream()
          .map(id -> market.orders().find(BTC, id).orElseThrow())
          .filter(order -> order.exchangeOrderId().equals(query.get("orderId")))
          .findFirst()
          .orElseThrow(() -> new UnknownOrderException("Order does not exist."));
    }
    return market
        .orders()
        .find(BTC, new ClientOrderId(query.get("origClientOrderId")))
        .orElseThrow(() -> new UnknownOrderException("Order does not exist."));
  }

  private Object place(Map<String, String> query) {
    ClientOrderId id = new ClientOrderId(query.get("newClientOrderId"));
    SpotOrderType type =
        switch (query.get("type")) {
          case "MARKET" -> SpotOrderType.MARKET;
          case "LIMIT_MAKER" -> SpotOrderType.LIMIT_MAKER;
          default -> SpotOrderType.LIMIT;
        };
    Order order =
        market
            .orders()
            .place(
                new NewOrder(
                    BTC,
                    "BUY".equals(query.get("side")) ? Side.BUY : Side.SELL,
                    type,
                    new BigDecimal(query.get("quantity")),
                    type == SpotOrderType.MARKET ? null : new BigDecimal(query.get("price")),
                    null,
                    null,
                    id));
    placed.add(id);
    return Map.of("symbol", "BTCUSDT", "orderId", order.exchangeOrderId());
  }

  private Object cancel(Map<String, String> query) {
    ClientOrderId id = new ClientOrderId(query.get("origClientOrderId"));
    market.orders().cancel(BTC, id);
    return Map.of("symbol", "BTCUSDT", "origClientOrderId", id.value(), "status", "CANCELED");
  }

  private Map<String, Object> describe(Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("symbol", "BTCUSDT");
    item.put("orderId", order.exchangeOrderId());
    item.put("clientOrderId", order.clientOrderId().value());
    item.put(
        "type", order.type() == SpotOrderType.LIMIT_MAKER ? "LIMIT_MAKER" : order.type().name());
    item.put("side", order.side().name());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put("origQty", order.quantity().toPlainString());
    item.put("executedQty", order.filledQuantity().toPlainString());
    item.put(
        "status", order.status() == SpotOrderStatus.EXPIRED ? "CANCELED" : order.status().name());
    item.put("time", order.updatedAt().toEpochMilli());
    item.put("updateTime", order.updatedAt().toEpochMilli());
    return item;
  }

  private Object trades(Map<String, String> query) {
    long start = Long.parseLong(query.get("startTime"));
    long end = Long.parseLong(query.get("endTime"));
    return market.account().fills(BTC, Instant.EPOCH).stream()
        .filter(f -> f.time().toEpochMilli() >= start && f.time().toEpochMilli() <= end)
        .toList()
        .reversed()
        .stream()
        .limit(Long.parseLong(query.get("limit")))
        .map(this::trade)
        .toList();
  }

  private Object trade(Fill fill) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", fill.tradeId());
    item.put("orderId", fill.exchangeOrderId());
    // as the documented sample: no client id in the list of trades
    item.put("clientOrderId", namesInTrades ? fill.clientOrderId().value() : null);
    item.put("isBuyer", fill.side() == Side.BUY);
    item.put("price", fill.price().toPlainString());
    item.put("qty", fill.quantity().toPlainString());
    item.put("commission", fill.fee().toPlainString());
    item.put("commissionAsset", fill.feeAsset());
    item.put("time", fill.time().toEpochMilli());
    return item;
  }
}
