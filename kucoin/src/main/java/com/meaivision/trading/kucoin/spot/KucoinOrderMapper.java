package com.meaivision.trading.kucoin.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.priceOrNone;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.Side;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import com.meaivision.trading.base.spot.model.SpotOrderType;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Between the SDK's orders and KuCoin's words for them. */
final class KucoinOrderMapper {

  private KucoinOrderMapper() {}

  static String symbol(Instrument instrument) {
    return instrument.base() + "-" + instrument.quote();
  }

  static String word(Side side) {
    return side == Side.BUY ? "buy" : "sell";
  }

  static Side side(String word) {
    return switch (word) {
      case "buy" -> Side.BUY;
      case "sell" -> Side.SELL;
      default -> throw new IllegalStateException("Unknown side " + word);
    };
  }

  static Map<String, Object> body(NewOrder order) {
    boolean market = order.type() == SpotOrderType.MARKET;
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("clientOid", order.clientOrderId().value());
    body.put("symbol", symbol(order.instrument()));
    body.put("type", market ? "market" : "limit");
    body.put("side", word(order.side()));
    body.put("size", order.quantity().toPlainString());
    if (!market) {
      body.put("price", order.price().toPlainString());
      if (order.type() == SpotOrderType.LIMIT_MAKER) {
        body.put("postOnly", true);
      } else {
        body.put("timeInForce", order.timeInForce().getStringValue());
      }
    }
    return body;
  }

  /** An order as KuCoin's lookups and lists give it. */
  static Order order(JsonNode node, Instrument instrument) {
    SpotOrderType type = type(node, "type", node.path("postOnly").asBoolean());
    BigDecimal size = number(node, "size");
    BigDecimal filled = number(node, "dealSize");
    return new Order(
        instrument,
        clientId(node, "id"),
        text(node, "id"),
        side(text(node, "side")),
        type,
        size,
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        null,
        filled,
        status(node, size, filled),
        JsonFields.time(
            node, optional(node, "lastUpdatedAt").isEmpty() ? "createdAt" : "lastUpdatedAt"));
  }

  /** An order as a push of the stream describes it; its names and its time differ. */
  static Order pushed(JsonNode node, Instrument instrument) {
    SpotOrderType type = type(node, "orderType", false);
    BigDecimal filled = new BigDecimal(node.path("filledSize").asText("0"));
    BigDecimal size = number(node, optional(node, "size").isEmpty() ? "originSize" : "size");
    SpotOrderStatus status =
        "canceled".equals(text(node, "type")) ? SpotOrderStatus.CANCELED : progress(size, filled);
    // nanoseconds since 1970
    Instant time = Instant.ofEpochSecond(0, Long.parseLong(text(node, "ts")));
    return new Order(
        instrument,
        clientId(node, "orderId"),
        text(node, "orderId"),
        side(text(node, "side")),
        type,
        size,
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        null,
        filled,
        status,
        time);
  }

  /** The last match of an order arrives before the push that says it is filled. */
  private static SpotOrderStatus progress(BigDecimal size, BigDecimal filled) {
    if (filled.signum() == 0) {
      return SpotOrderStatus.NEW;
    }
    return filled.compareTo(size) >= 0 ? SpotOrderStatus.FILLED : SpotOrderStatus.PARTIALLY_FILLED;
  }

  /** Orders placed by hand may carry no id of their own. */
  static ClientOrderId clientId(JsonNode node, String orderIdField) {
    String own = optional(node, "clientOid");
    return new ClientOrderId(own.isEmpty() ? "kucoin-" + text(node, orderIdField) : own);
  }

  private static SpotOrderType type(JsonNode node, String field, boolean postOnly) {
    if ("market".equals(text(node, field))) {
      return SpotOrderType.MARKET;
    }
    return postOnly ? SpotOrderType.LIMIT_MAKER : SpotOrderType.LIMIT;
  }

  /** KuCoin says whether an order is still open, and whether anything of it was cancelled. */
  private static SpotOrderStatus status(JsonNode node, BigDecimal size, BigDecimal filled) {
    if (node.path("active").asBoolean()) {
      return filled.signum() > 0 ? SpotOrderStatus.PARTIALLY_FILLED : SpotOrderStatus.NEW;
    }
    boolean whole = filled.compareTo(size) >= 0;
    return node.path("cancelExist").asBoolean() || !whole
        ? SpotOrderStatus.CANCELED
        : SpotOrderStatus.FILLED;
  }
}
