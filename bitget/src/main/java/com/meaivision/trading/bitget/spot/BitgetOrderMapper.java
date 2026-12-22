package com.meaivision.trading.bitget.spot;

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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Between the SDK's orders and Bitget's words for them. */
final class BitgetOrderMapper {

  private BitgetOrderMapper() {}

  static String symbol(Instrument instrument) {
    return instrument.base() + instrument.quote();
  }

  static Side side(String word) {
    return switch (word) {
      case "buy" -> Side.BUY;
      case "sell" -> Side.SELL;
      default -> throw new IllegalStateException("Unknown side " + word);
    };
  }

  static Map<String, String> body(NewOrder order) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("symbol", symbol(order.instrument()));
    body.put("side", order.side() == Side.BUY ? "buy" : "sell");
    if (order.type() == SpotOrderType.MARKET) {
      body.put("orderType", "market");
    } else {
      body.put("orderType", "limit");
      body.put(
          "force",
          order.type() == SpotOrderType.LIMIT_MAKER
              ? "post_only"
              : order.timeInForce().getStringValue().toLowerCase(Locale.ROOT));
      body.put("price", order.price().toPlainString());
    }
    body.put("size", order.quantity().toPlainString());
    body.put("clientOid", order.clientOrderId().value());
    return body;
  }

  /**
   * An order as Bitget lists or pushes it. The size of a market buy counts money there, so its
   * quantity is what it bought.
   */
  static Order order(JsonNode node, Instrument instrument) {
    Side side = side(text(node, "side"));
    SpotOrderType type =
        "market".equals(text(node, "orderType"))
            ? SpotOrderType.MARKET
            : "post_only".equals(optional(node, "force"))
                ? SpotOrderType.LIMIT_MAKER
                : SpotOrderType.LIMIT;
    BigDecimal filled = decimal(node, node.has("accBaseVolume") ? "accBaseVolume" : "baseVolume");
    boolean sizedInMoney = type == SpotOrderType.MARKET && side == Side.BUY;
    return new Order(
        instrument,
        clientId(node),
        text(node, "orderId"),
        side,
        type,
        sizedInMoney ? filled : number(node, "size"),
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        null,
        filled,
        status(text(node, "status")),
        JsonFields.time(node, optional(node, "uTime").isEmpty() ? "cTime" : "uTime"));
  }

  /** Orders placed by hand may carry no id of their own. */
  static ClientOrderId clientId(JsonNode node) {
    String own = optional(node, "clientOid");
    return new ClientOrderId(own.isEmpty() ? "bitget-" + text(node, "orderId") : own);
  }

  private static BigDecimal decimal(JsonNode node, String field) {
    String value = optional(node, field);
    return value.isEmpty() ? BigDecimal.ZERO : new BigDecimal(value);
  }

  private static SpotOrderStatus status(String status) {
    return switch (status) {
      case "init", "new", "live" -> SpotOrderStatus.NEW;
      case "partially_filled", "partially_fill", "partial_fill" -> SpotOrderStatus.PARTIALLY_FILLED;
      case "filled", "full_fill" -> SpotOrderStatus.FILLED;
      case "cancelled", "canceled", "cancel" -> SpotOrderStatus.CANCELED;
      default -> throw new IllegalStateException("Unknown order status " + status);
    };
  }
}
