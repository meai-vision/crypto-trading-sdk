package com.meaivision.trading.whitebit.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.model.enums.TimeInForce;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.spot.model.Trigger;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Between the SDK's orders and WhiteBIT's words and numbers for them. */
final class WhitebitOrderMapper {

  private static final Set<Integer> PUSHED_MARKET_TYPES = Set.of(2, 4, 6, 10, 202);

  /** Pushed types of a market order and of a stop market order: their purchases count money. */
  private static final Set<Integer> PUSHED_MONEY_TYPES = Set.of(2, 4);

  private static final int FINISHED = 3;

  private WhitebitOrderMapper() {}

  static String market(Instrument instrument) {
    return instrument.base() + "_" + instrument.quote();
  }

  /** The endpoint that takes this order. */
  static String path(NewOrder order) {
    boolean atMarket = order.type() == SpotOrderType.MARKET;
    if (order.isConditional()) {
      return "/api/v4/order/" + (atMarket ? "stop_market" : "stop_limit");
    }
    // "stock market" counts coins both ways; plain "market" counts a purchase in money
    return "/api/v4/order/" + (atMarket ? "stock_market" : "new");
  }

  static Map<String, Object> body(NewOrder order) {
    requireOffered(order);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("market", market(order.instrument()));
    body.put("side", order.side() == Side.BUY ? "buy" : "sell");
    body.put("amount", order.quantity().toPlainString());
    body.put("clientOrderId", order.clientOrderId().value());
    if (order.type() != SpotOrderType.MARKET) {
      body.put("price", order.price().toPlainString());
      if (order.type() == SpotOrderType.LIMIT_MAKER) {
        body.put("postOnly", true);
      } else if (order.timeInForce() == TimeInForce.IOC) {
        body.put("ioc", true);
      }
    }
    if (order.isConditional()) {
      body.put("activation_price", order.trigger().price().toPlainString());
    }
    return body;
  }

  private static void requireOffered(NewOrder order) {
    if (order.timeInForce() == TimeInForce.FOK) {
      throw new NotSupportedException("WhiteBIT has no fill-or-kill orders");
    }
    if (!order.isConditional()) {
      return;
    }
    // the side decides the direction: a purchase waits for a rise, a sale for a fall
    if (order.trigger().direction() != direction(order.side())) {
      throw new NotSupportedException(
          "WhiteBIT triggers a " + order.side() + " only on " + direction(order.side()));
    }
    if (order.type() == SpotOrderType.MARKET && order.side() == Side.BUY) {
      throw new NotSupportedException("WhiteBIT sizes a triggered market buy in money");
    }
    if (order.type() == SpotOrderType.LIMIT_MAKER || order.timeInForce() == TimeInForce.IOC) {
      throw new NotSupportedException("A triggered limit order rests until it is filled");
    }
  }

  /** An order of a REST answer; {@code finished} says it came from the list of past orders. */
  static Order listed(JsonNode node, Instrument instrument, boolean finished) {
    String kind = text(node, "type");
    Side side = "buy".equals(text(node, "side")) ? Side.BUY : Side.SELL;
    boolean atMarket = kind.endsWith("market");
    SpotOrderType type =
        atMarket
            ? SpotOrderType.MARKET
            : node.path("postOnly").asBoolean() ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
    BigDecimal filled = decimal(node, "dealStock");
    boolean sizedInMoney =
        side == Side.BUY && ("market".equals(kind) || "stop market".equals(kind));
    String word = optional(node, "status");
    boolean gone = finished || atMarket && !isWaiting(node) || node.path("ioc").asBoolean();
    return new Order(
        instrument,
        clientId(optional(node, "clientOrderId"), id(node)),
        id(node),
        side,
        type,
        sizedInMoney ? filled : decimal(node, "amount"),
        atMarket ? null : decimal(node, "price"),
        trigger(node, side, "activation_price", "activationPrice"),
        filled,
        status(word, gone, filled),
        time(node, "mtime", "ftime", "ctime", "timestamp"));
  }

  /** An order as the stream pushes it; {@code event} 3 is its end. */
  static Order pushed(JsonNode node, Instrument instrument, int event) {
    int kind = node.path("type").asInt();
    Side side = pushedSide(node.path("side").asInt());
    boolean atMarket = PUSHED_MARKET_TYPES.contains(kind);
    BigDecimal filled = decimal(node, "deal_stock");
    BigDecimal quantity =
        side == Side.BUY && PUSHED_MONEY_TYPES.contains(kind) ? filled : decimal(node, "amount");
    SpotOrderStatus status;
    if (event == FINISHED) {
      status =
          filled.signum() > 0 && decimal(node, "left").signum() == 0
              ? SpotOrderStatus.FILLED
              : SpotOrderStatus.CANCELED;
    } else {
      status = filled.signum() > 0 ? SpotOrderStatus.PARTIALLY_FILLED : SpotOrderStatus.NEW;
    }
    return new Order(
        instrument,
        clientId(optional(node, "client_order_id"), id(node)),
        id(node),
        side,
        type(atMarket, node.path("post_only").asBoolean()),
        quantity,
        atMarket ? null : decimal(node, "price"),
        trigger(node, side, "activation_price"),
        filled,
        status,
        time(node, "mtime", "ctime"));
  }

  static Side pushedSide(int number) {
    return switch (number) {
      case 1 -> Side.SELL;
      case 2 -> Side.BUY;
      default -> throw new IllegalStateException("Unknown side " + number);
    };
  }

  /** Orders placed elsewhere may carry no id of their own. */
  static ClientOrderId clientId(String own, String exchangeId) {
    return new ClientOrderId(own.isEmpty() ? "whitebit-" + exchangeId : own);
  }

  /** WhiteBIT counts seconds, with a fraction. */
  static Instant seconds(String value) {
    return Instant.ofEpochMilli(new BigDecimal(value).movePointRight(3).longValue());
  }

  private static SpotOrderType type(boolean atMarket, boolean postOnly) {
    if (atMarket) {
      return SpotOrderType.MARKET;
    }
    return postOnly ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
  }

  private static SpotOrderStatus status(String word, boolean gone, BigDecimal filled) {
    if ("FILLED".equals(word)) {
      return SpotOrderStatus.FILLED;
    }
    if (gone || word.contains("CANCEL")) {
      return SpotOrderStatus.CANCELED;
    }
    return filled.signum() > 0 ? SpotOrderStatus.PARTIALLY_FILLED : SpotOrderStatus.NEW;
  }

  /** A stop market order is at market, yet waits until its trigger. */
  private static boolean isWaiting(JsonNode node) {
    return "stop market".equals(optional(node, "type")) && node.path("activated").asInt() == 0;
  }

  private static Trigger trigger(JsonNode node, Side side, String... fields) {
    for (String field : fields) {
      BigDecimal price = decimal(node, field);
      if (price.signum() > 0) {
        return new Trigger(price, direction(side));
      }
    }
    return null;
  }

  private static Trigger.Direction direction(Side side) {
    return side == Side.BUY ? Trigger.Direction.RISES_TO : Trigger.Direction.FALLS_TO;
  }

  private static String id(JsonNode node) {
    String id = optional(node, "orderId");
    return id.isEmpty() ? text(node, "id") : id;
  }

  private static BigDecimal decimal(JsonNode node, String field) {
    String value = optional(node, field);
    return value.isEmpty() ? BigDecimal.ZERO : new BigDecimal(value);
  }

  private static Instant time(JsonNode node, String... fields) {
    for (String field : fields) {
      String value = optional(node, field);
      if (!value.isEmpty()) {
        return seconds(value);
      }
    }
    throw new IllegalStateException("An order without a time");
  }
}
