package com.meaivision.trading.whitebit.spot;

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
import com.meaivision.trading.base.spot.model.Balance;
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
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.util.JsonUtils;
import com.meaivision.trading.simulator.Fees;
import com.meaivision.trading.simulator.SimulatedExchange;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * WhiteBIT's protocol, as its documentation and the ccxt library describe it, in front of the
 * simulated exchange. It shows that the adapter speaks that protocol; it cannot show that the
 * description is what WhiteBIT does.
 */
final class FakeWhitebit implements AutoCloseable {

  static final Instrument BTC = new Instrument("BTC", "USDT");
  static final ApiCredentials KEYS = new ApiCredentials("test-key", "test-secret", null);

  private static final Capabilities STOPS = new Capabilities(true, true, false, false);
  private static final String TOKEN = "stream-token";

  final SimulatedExchange market = new SimulatedExchange(STOPS, Fees.STANDARD, Clock.systemUTC());
  private final WhitebitSigner signer = new WhitebitSigner(KEYS);
  private final Set<ClientOrderId> placed = new CopyOnWriteArraySet<>();
  private final FakeVenueServer server;
  private BigDecimal last;
  private boolean refuseLogin;
  private boolean historyLags;
  private int subscriptions;
  private long lastNonce;

  FakeWhitebit(BigDecimal price) {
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
    last = price;
    server = new FakeVenueServer(this::serve, this::fromClient);
  }

  WhitebitSpotExchange open() {
    WhitebitEndpoints endpoints = new WhitebitEndpoints(server.rest(), server.rest());
    return WhitebitSpotExchange.open(
        endpoints, KEYS, server.connector(), new DirectScheduler(), pause -> {});
  }

  void move(BigDecimal to) {
    last = to;
    market.trade(BTC, to, new BigDecimal("1000"));
  }

  void refuseLogin() {
    refuseLogin = true;
  }

  /** WhiteBIT writes its history some time after the fact; here it never does. */
  void letHistoryLag() {
    historyLags = true;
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
    int id = message.path("id").asInt();
    switch (message.path("method").asText()) {
      case "authorize" -> {
        boolean genuine = !refuseLogin && TOKEN.equals(message.path("params").path(0).asText());
        answer(id, genuine ? null : Map.of("code", 6, "message", "require authentication"));
      }
      case "ordersPending_subscribe", "deals_subscribe" -> {
        answer(id, null);
        if (++subscriptions == 2) {
          stream();
        }
      }
      default -> throw new IllegalStateException("unexpected " + text);
    }
  }

  private void answer(int id, Object error) {
    Map<String, Object> answer = new LinkedHashMap<>();
    answer.put("id", id);
    answer.put("result", error == null ? Map.of("status", "success") : null);
    answer.put("error", error);
    server.pushJson(answer);
  }

  private void stream() {
    market
        .events()
        .subscribe(
            new OrderEventListener() {
              @Override
              public void onEvent(OrderEvent event) {
                if (event instanceof OrderEvent.Filled filled) {
                  push("deals_update", deal(filled.fill()));
                  push("ordersPending_update", List.of(3, pushed(filled.order())));
                } else if (event instanceof OrderEvent.OrderUpdated updated) {
                  Order order = updated.order();
                  int kind = order.status().isOpen() ? 1 : 3;
                  push("ordersPending_update", List.of(kind, pushed(order)));
                }
              }

              @Override
              public void onFailure(Throwable failure) {
                throw new IllegalStateException(failure);
              }
            });
  }

  private void push(String method, Object params) {
    Map<String, Object> message = new LinkedHashMap<>();
    message.put("method", method);
    message.put("params", params);
    message.put("id", null);
    server.pushJson(message);
  }

  private Answer serve(Request request) {
    try {
      if (request.method().equals("POST")) {
        verify(request);
      }
      return new Answer(200, handle(request));
    } catch (DuplicateOrderException e) {
      return refusal(36, e);
    } catch (InsufficientBalanceException e) {
      return refusal(10, e);
    } catch (UnknownOrderException e) {
      return new Answer(
          422, Map.of("code", 0, "message", "Validation failed: order was not found."));
    } catch (SpotException e) {
      return refusal(30, e);
    } catch (RuntimeException e) {
      return new Answer(422, Map.of("code", 30, "message", "fake: " + e));
    }
  }

  private static Answer refusal(int code, SpotException e) {
    return new Answer(422, Map.of("code", code, "message", String.valueOf(e.getMessage())));
  }

  private void verify(Request request) {
    String payload = request.header().apply("X-TXC-PAYLOAD");
    String sent = new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8);
    JsonNode body = JsonUtils.convertToJsonTree(sent);
    long nonce = body.path("nonce").asLong();
    boolean genuine =
        KEYS.apiKey().equals(request.header().apply("X-TXC-APIKEY"))
            && signer.signature(payload).equals(request.header().apply("X-TXC-SIGNATURE"))
            && sent.equals(request.body())
            && request.path().equals(body.path("request").asText())
            && Math.abs(System.currentTimeMillis() - nonce) < 6_000
            && nonce != lastNonce;
    lastNonce = nonce;
    if (!genuine) {
      throw new IllegalStateException("bad signature, key or nonce");
    }
  }

  private Object handle(Request request) {
    JsonNode body = request.body().isEmpty() ? null : JsonUtils.convertToJsonTree(request.body());
    return switch (request.path()) {
      case "/api/v4/public/time" -> Map.of("time", Instant.now().getEpochSecond());
      case "/api/v4/public/markets" -> markets();
      case "/api/v4/public/ticker" ->
          Map.of("BTC_USDT", Map.of("last_price", last.toPlainString()));
      case "/api/v4/profile/websocket_token" -> Map.of("websocket_token", TOKEN);
      case "/api/v4/trade-account/balance" -> balances();
      case "/api/v4/orders" -> open(body);
      case "/api/v4/trade-account/order/history" -> history(body);
      case "/api/v4/trade-account/executed-history" -> trades(body);
      case "/api/v4/order/cancel" -> cancel(body);
      case "/api/v4/order/new" -> place(body, "limit");
      case "/api/v4/order/stock_market" -> place(body, "stock market");
      case "/api/v4/order/stop_limit" -> place(body, "stop limit");
      case "/api/v4/order/stop_market" -> place(body, "stop market");
      default -> throw new IllegalStateException("no such endpoint: " + request.path());
    };
  }

  private static Object markets() {
    return List.of(
        Map.of(
            "name", "BTC_USDT",
            "stock", "BTC",
            "money", "USDT",
            "stockPrec", "3",
            "moneyPrec", "2",
            "minAmount", "0.001",
            "minTotal", "5",
            "tradesEnabled", true,
            "type", "spot"));
  }

  private Object balances() {
    return Stream.of("BTC", "USDT")
        .map(market.account()::balance)
        .collect(
            Collectors.toMap(
                Balance::asset,
                balance ->
                    Map.of(
                        "available", balance.free().toPlainString(),
                        "freeze", balance.locked().toPlainString())));
  }

  private List<Order> all() {
    return placed.stream().flatMap(id -> market.orders().find(BTC, id).stream()).toList();
  }

  private static boolean matches(Order order, JsonNode query) {
    return (!query.has("clientOrderId")
            || order.clientOrderId().value().equals(query.path("clientOrderId").asText()))
        && (!query.has("orderId") || number(order) == query.path("orderId").asLong());
  }

  private Object open(JsonNode query) {
    return all().stream()
        .filter(order -> order.status().isOpen() && matches(order, query))
        .map(this::describe)
        .toList();
  }

  private Object history(JsonNode query) {
    List<Map<String, Object>> found =
        historyLags
            ? List.of()
            : all().stream()
                .filter(order -> !order.status().isOpen() && matches(order, query))
                .map(this::past)
                .toList();
    if (found.isEmpty()) {
      throw new UnknownOrderException("OrderHistory was not found.");
    }
    return Map.of("BTC_USDT", found);
  }

  private Object cancel(JsonNode body) {
    ClientOrderId id = new ClientOrderId(body.path("clientOrderId").asText());
    return describe(market.orders().cancel(BTC, id));
  }

  private Object place(JsonNode body, String kind) {
    ClientOrderId id = new ClientOrderId(body.path("clientOrderId").asText());
    Side side = "buy".equals(body.path("side").asText()) ? Side.BUY : Side.SELL;
    boolean atMarket = kind.endsWith("market");
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : body.path("postOnly").asBoolean() ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
    Trigger trigger =
        kind.startsWith("stop")
            ? new Trigger(
                new BigDecimal(body.path("activation_price").asText()),
                side == Side.BUY ? Trigger.Direction.RISES_TO : Trigger.Direction.FALLS_TO)
            : null;
    // the events of a placement are pushed before it returns
    placed.add(id);
    Order order =
        market
            .orders()
            .place(
                new NewOrder(
                    BTC,
                    side,
                    type,
                    new BigDecimal(body.path("amount").asText()),
                    atMarket ? null : new BigDecimal(body.path("price").asText()),
                    trigger,
                    null,
                    id));
    return describe(order);
  }

  private static Map<String, Object> common(Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("clientOrderId", order.clientOrderId().value());
    item.put("side", order.side() == Side.BUY ? "buy" : "sell");
    String kind = order.type() == SpotOrderType.MARKET ? "market" : "limit";
    item.put(
        "type",
        order.trigger() != null ? "stop " + kind : "market".equals(kind) ? "stock market" : kind);
    item.put("amount", order.quantity().toPlainString());
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put("dealStock", order.filledQuantity().toPlainString());
    item.put("postOnly", order.type() == SpotOrderType.LIMIT_MAKER);
    return item;
  }

  private Map<String, Object> describe(Order order) {
    Map<String, Object> item = common(order);
    item.put("market", "BTC_USDT");
    item.put("orderId", number(order));
    item.put("timestamp", seconds(order.updatedAt()));
    item.put("left", order.remainingQuantity().toPlainString());
    item.put(
        "status",
        switch (order.status()) {
          case NEW -> "NEW";
          case PARTIALLY_FILLED -> "PARTIALLY_FILLED";
          case FILLED -> "FILLED";
          case CANCELED, EXPIRED, REJECTED -> "CANCELED";
        });
    if (order.trigger() != null) {
      item.put("activation_price", order.trigger().price().toPlainString());
      item.put("activated", order.status().isOpen() ? 0 : 1);
    }
    return item;
  }

  private Map<String, Object> past(Order order) {
    Map<String, Object> item = common(order);
    item.put("id", number(order));
    item.put("ctime", seconds(order.updatedAt()));
    item.put("ftime", seconds(order.updatedAt()));
    item.put("status", order.status().name().equals("FILLED") ? "FILLED" : "CANCELED");
    if (order.trigger() != null) {
      item.put("activationPrice", order.trigger().price().toPlainString());
    }
    return item;
  }

  private static Map<String, Object> pushed(Order order) {
    Map<String, Object> item = new LinkedHashMap<>();
    boolean atMarket = order.type() == SpotOrderType.MARKET;
    int kind = order.trigger() != null ? (atMarket ? 4 : 3) : (atMarket ? 6 : 1);
    item.put("id", number(order));
    item.put("market", "BTC_USDT");
    item.put("type", kind);
    item.put("side", order.side() == Side.BUY ? 2 : 1);
    item.put("post_only", order.type() == SpotOrderType.LIMIT_MAKER);
    item.put("ctime", seconds(order.updatedAt()));
    item.put("mtime", seconds(order.updatedAt()));
    item.put("price", order.price() == null ? "0" : order.price().toPlainString());
    item.put("amount", order.quantity().toPlainString());
    item.put("left", order.remainingQuantity().toPlainString());
    item.put("deal_stock", order.filledQuantity().toPlainString());
    item.put("client_order_id", order.clientOrderId().value());
    if (order.trigger() != null) {
      item.put("activation_price", order.trigger().price().toPlainString());
    }
    return item;
  }

  private static List<Object> deal(Fill fill) {
    return List.of(
        fill.tradeId(),
        seconds(fill.time()),
        "BTC_USDT",
        Long.parseLong(fill.exchangeOrderId().substring(1)),
        fill.price().toPlainString(),
        fill.quantity().toPlainString(),
        fill.fee().toPlainString(),
        fill.clientOrderId().value(),
        fill.side() == Side.BUY ? "2" : "1",
        "2",
        fill.feeAsset());
  }

  private Object trades(JsonNode query) {
    long from = query.path("startDate").asLong();
    long to = query.path("endDate").asLong();
    if (to - from > 31L * 24 * 3600) {
      throw new IllegalStateException("more than 31 days");
    }
    List<Fill> newestFirst =
        new ArrayList<>(
            market.account().fills(BTC, Instant.EPOCH).stream()
                .filter(f -> f.time().getEpochSecond() >= from && f.time().getEpochSecond() < to)
                .toList()
                .reversed());
    return newestFirst.stream()
        .skip(query.path("offset").asLong())
        .limit(query.path("limit").asLong())
        .map(FakeWhitebit::trade)
        .toList();
  }

  private static Map<String, Object> trade(Fill fill) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("id", fill.tradeId());
    item.put("orderId", Long.parseLong(fill.exchangeOrderId().substring(1)));
    item.put("clientOrderId", fill.clientOrderId().value());
    item.put("time", seconds(fill.time()));
    item.put("side", fill.side() == Side.BUY ? "buy" : "sell");
    item.put("amount", fill.quantity().toPlainString());
    item.put("price", fill.price().toPlainString());
    item.put("fee", fill.fee().toPlainString());
    item.put("feeAsset", fill.feeAsset());
    return item;
  }

  /** The simulator's ids are letters and a number; WhiteBIT's are the number. */
  private static long number(Order order) {
    return Long.parseLong(order.exchangeOrderId().substring(1));
  }

  private static BigDecimal seconds(Instant at) {
    return BigDecimal.valueOf(at.toEpochMilli()).movePointLeft(3);
  }
}
