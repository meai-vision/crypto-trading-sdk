package com.meaivision.trading.bitget.spot;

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
import java.util.stream.Stream;

/**
 * Bitget's protocol, as far as it could be read, in front of the simulated exchange. It shows that
 * the adapter is consistent with that reading; it cannot show that Bitget behaves so.
 */
final class FakeBitget implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", "test-pass");

  private static final Capabilities PLAIN_ORDERS = new Capabilities(false, false, false, false);

  final SimulatedExchange market =
      new SimulatedExchange(PLAIN_ORDERS, Fees.STANDARD, Clock.systemUTC());
  private final BitgetSigner signer = new BitgetSigner(KEYS);
  private final List<ClientOrderId> placed = new ArrayList<>();
  private final FakeVenueServer server;
  private boolean hideOrders;
  private boolean refuseLogin;

  FakeBitget(BigDecimal price) {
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

  BitgetSpotExchange open() {
    return BitgetSpotExchange.open(
        server.rest(), KEYS, server.connector(), new DirectScheduler(), pause -> {});
  }

  void move(BigDecimal to) {
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  /** Orders are taken but cannot be looked up, as for a moment on the real exchange. */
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
              ? Map.of("event", "login", "code", 0)
              : Map.of("event", "error", "code", 40009, "msg", "sign signature error"));
    } else if ("subscribe".equals(operation)) {
      message
          .path("args")
          .forEach(channel -> server.pushJson(Map.of("event", "subscribe", "arg", channel)));
      stream();
    }
  }

  private boolean loginIsGenuine(JsonNode login) {
    String seconds = login.path("timestamp").asText();
    return !refuseLogin
        && KEYS.apiKey().equals(login.path("apiKey").asText())
        && KEYS.passphrase().equals(login.path("passphrase").asText())
        && Math.abs(Instant.now().getEpochSecond() - Long.parseLong(seconds)) < 30
        && signer.hmac(seconds + "GET/user/verify").equals(login.path("sign").asText());
  }

  private void stream() {
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                if (event instanceof OrderEvent.Filled filled) {
                  push("orders", describe(filled.order(), "accBaseVolume", "instId"));
                  push("fill", trade(filled.fill()));
                } else if (event instanceof OrderEvent.OrderUpdated updated) {
                  push("orders", describe(updated.order(), "accBaseVolume", "instId"));
                }
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void push(String channel, Map<String, Object> item) {
    server.pushJson(
        Map.of(
            "action", "snapshot",
            "arg", Map.of("instType", "SPOT", "channel", channel, "instId", "default"),
            "data", List.of(item)));
  }

  private Answer serve(Request request) {
    try {
      if (request.header().apply("ACCESS-SIGN") != null) {
        verify(request);
      }
      return new Answer(200, envelope("00000", "success", handle(request)));
    } catch (SpotException e) {
      return new Answer(400, envelope(code(e), String.valueOf(e.getMessage()), List.of()));
    } catch (RuntimeException e) {
      return new Answer(400, envelope("40099", "fake: " + e, List.of()));
    }
  }

  private static Map<String, Object> envelope(String code, String message, Object data) {
    return Map.of("code", code, "msg", message, "data", data);
  }

  private static String code(SpotException refusal) {
    return switch (refusal) {
      case InsufficientBalanceException e -> "43012";
      case UnknownOrderException e -> "43001";
      default -> "40017";
    };
  }

  private void verify(Request request) {
    String timestamp = request.header().apply("ACCESS-TIMESTAMP");
    String path =
        request.rawQuery() == null || request.rawQuery().isEmpty()
            ? request.path()
            : request.path() + "?" + request.rawQuery();
    long age = System.currentTimeMillis() - Long.parseLong(timestamp);
    if (!KEYS.apiKey().equals(request.header().apply("ACCESS-KEY"))
        || !KEYS.passphrase().equals(request.header().apply("ACCESS-PASSPHRASE"))
        || !signer
            .hmac(timestamp + request.method() + path + request.body())
            .equals(request.header().apply("ACCESS-SIGN"))
        || Math.abs(age) > 30_000) {
      throw new IllegalStateException("bad signature, key or time stamp: " + path);
    }
  }

  private Object handle(Request request) {
    Map<String, String> query = request.query();
    return switch (request.method() + " " + request.path()) {
      case "GET /api/v2/public/time" ->
          Map.of("serverTime", Long.toString(System.currentTimeMillis()));
      case "GET /api/v2/spot/public/symbols" -> symbols(query.get("symbol"));
      case "GET /api/v2/spot/account/assets" -> assets();
      case "GET /api/v2/spot/trade/orderInfo" -> List.of(describe(find(query)));
      case "GET /api/v2/spot/trade/unfilled-orders" ->
          market.orders().open().stream().map(this::describe).toList();
      case "GET /api/v2/spot/trade/fills" -> fills(query);
      case "POST /api/v2/spot/trade/place-order" ->
          place(JsonUtils.convertToJsonTree(request.body()));
      case "POST /api/v2/spot/trade/cancel-order" ->
          cancel(JsonUtils.convertToJsonTree(request.body()));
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
            "baseCoin", "BTC",
            "quoteCoin", "USDT",
            "pricePrecision", "2",
            "quantityPrecision", "3",
            "minTradeAmount", "0",
            "minTradeUSDT", "5",
            "status", "online"));
  }

  private Object assets() {
    return Stream.of("BTC", "USDT")
        .map(market.account()::balance)
        .map(
            balance ->
                Map.of(
                    "coin", balance.asset(),
                    "available", balance.free().toPlainString(),
                    "frozen", balance.locked().toPlainString(),
                    "locked", "0"))
        .toList();
  }

  private Order find(Map<String, String> query) {
    if (hideOrders) {
      throw new UnknownOrderException("The order does not exist");
    }
    return placed.stream()
        .flatMap(id -> market.orders().find(BTC, id).stream())
        .filter(
            order ->
                order.clientOrderId().value().equals(query.get("clientOid"))
                    || order.exchangeOrderId().equals(query.get("orderId")))
        .findFirst()
        .orElseThrow(() -> new UnknownOrderException("The order does not exist"));
  }

  private Object place(JsonNode body) {
    boolean atMarket = "market".equals(body.path("orderType").asText());
    boolean buy = "buy".equals(body.path("side").asText());
    if (atMarket && buy) {
      throw new IllegalStateException("a market buy would be read as an amount of money");
    }
    ClientOrderId id = new ClientOrderId(body.path("clientOid").asText());
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : "post_only".equals(body.path("force").asText())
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
                    new BigDecimal(body.path("size").asText()),
                    atMarket ? null : new BigDecimal(body.path("price").asText()),
                    null,
                    null,
                    id));
    return Map.of("orderId", order.exchangeOrderId(), "clientOid", id);
  }

  private Object cancel(JsonNode body) {
    ClientOrderId id = new ClientOrderId(body.path("clientOid").asText());
    market.orders().cancel(BTC, id);
    return Map.of("clientOid", id);
  }

  private Map<String, Object> describe(Order order) {
    return describe(order, "baseVolume", "symbol");
  }

  private Map<String, Object> describe(Order order, String filledField, String symbolField) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put(symbolField, "BTCUSDT");
    item.put("orderId", order.exchangeOrderId());
    item.put("clientOid", order.clientOrderId().value());
    item.put("orderType", order.type() == SpotOrderType.MARKET ? "market" : "limit");
    item.put("force", order.type() == SpotOrderType.LIMIT_MAKER ? "post_only" : "gtc");
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    item.put("size", order.quantity().toPlainString());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put(filledField, order.filledQuantity().toPlainString());
    item.put("status", word(order.status()));
    item.put("cTime", Long.toString(order.updatedAt().toEpochMilli()));
    item.put("uTime", Long.toString(order.updatedAt().toEpochMilli()));
    return item;
  }

  private static String word(SpotOrderStatus status) {
    return switch (status) {
      case NEW -> "live";
      case PARTIALLY_FILLED -> "partially_filled";
      case FILLED -> "filled";
      case CANCELED, EXPIRED, REJECTED -> "cancelled";
    };
  }

  private Object fills(Map<String, String> query) {
    long start = Long.parseLong(query.get("startTime"));
    int limit = Integer.parseInt(query.get("limit"));
    List<Fill> newestFirst =
        market.account().fills(BTC, Instant.EPOCH).stream()
            .filter(f -> f.time().toEpochMilli() >= start)
            .toList()
            .reversed();
    int from = 0;
    if (query.containsKey("idLessThan")) {
      while (!newestFirst.get(from).tradeId().equals(query.get("idLessThan"))) {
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
    item.put("symbol", "BTCUSDT");
    item.put("tradeId", fill.tradeId());
    item.put("orderId", fill.exchangeOrderId());
    item.put("side", fill.side() == Side.BUY ? "buy" : "sell");
    item.put("priceAvg", fill.price().toPlainString());
    item.put("size", fill.quantity().toPlainString());
    item.put(
        "feeDetail",
        Map.of("feeCoin", fill.feeAsset(), "totalFee", fill.fee().negate().toPlainString()));
    item.put("cTime", Long.toString(fill.time().toEpochMilli()));
    return item;
  }
}
