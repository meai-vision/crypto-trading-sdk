package com.meaivision.trading.bybit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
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
import com.meaivision.trading.base.spot.model.Trigger;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** Between the SDK's orders and Bybit's words for them. */
final class BybitOrderMapper {

  static final String CATEGORY = "spot";
  static final String PLAIN = "Order";
  static final String CONDITIONAL = "StopOrder";
  private static final String POST_ONLY = "PostOnly";

  private BybitOrderMapper() {}

  static String symbol(Instrument instrument) {
    return instrument.base() + instrument.quote();
  }

  static String word(Side side) {
    return side == Side.BUY ? "Buy" : "Sell";
  }

  static Side side(String word) {
    return switch (word) {
      case "Buy" -> Side.BUY;
      case "Sell" -> Side.SELL;
      default -> throw new IllegalStateException("Unknown side " + word);
    };
  }

  static Map<String, Object> body(NewOrder order) {
    boolean market = order.type() == SpotOrderType.MARKET;
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("category", CATEGORY);
    body.put("symbol", symbol(order.instrument()));
    body.put("side", word(order.side()));
    body.put("orderType", market ? "Market" : "Limit");
    body.put("qty", order.quantity().toPlainString());
    if (market) {
      // Bybit would otherwise read the quantity of a market buy as an amount of money
      body.put("marketUnit", "baseCoin");
    } else {
      body.put("price", order.price().toPlainString());
      body.put(
          "timeInForce",
          order.type() == SpotOrderType.LIMIT_MAKER
              ? POST_ONLY
              : order.timeInForce().getStringValue());
    }
    if (order.isConditional()) {
      body.put("orderFilter", CONDITIONAL);
      body.put("triggerPrice", order.trigger().price().toPlainString());
    }
    body.put("orderLinkId", order.clientOrderId().value());
    return body;
  }

  /**
   * An order as Bybit lists it. Bybit names no direction for a spot trigger: it is the side of the
   * price at placement on which the trigger lies.
   *
   * @param meant the direction the order was placed with here, or null
   */
  static Order order(JsonNode node, Instrument instrument, Trigger.Direction meant) {
    SpotOrderType type = type(node);
    BigDecimal trigger = priceOrNone(node, "triggerPrice");
    Trigger condition = null;
    if (trigger != null) {
      condition = new Trigger(trigger, direction(node, trigger, meant));
    }
    return new Order(
        instrument,
        clientId(node),
        text(node, "orderId"),
        side(text(node, "side")),
        type,
        number(node, "qty"),
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        condition,
        number(node, "cumExecQty"),
        status(text(node, "orderStatus")),
        JsonFields.time(node, "updatedTime"));
  }

  /**
   * What Bybit will actually do, which is what its own figures say; the direction the order was
   * meant to have is used only when Bybit sends none of them.
   */
  private static Trigger.Direction direction(
      JsonNode node, BigDecimal trigger, Trigger.Direction meant) {
    int named = node.path("triggerDirection").asInt(0);
    if (named != 0) {
      return named == 1 ? Trigger.Direction.RISES_TO : Trigger.Direction.FALLS_TO;
    }
    // the list calls the price at placement one thing, the stream another
    BigDecimal placedAt = priceOrNone(node, "basePrice");
    if (placedAt == null) {
      placedAt = priceOrNone(node, "lastPriceOnCreated");
    }
    if (placedAt != null) {
      return trigger.compareTo(placedAt) > 0
          ? Trigger.Direction.RISES_TO
          : Trigger.Direction.FALLS_TO;
    }
    if (meant != null) {
      return meant;
    }
    throw new IllegalStateException("Bybit sent nothing to tell the trigger's direction from");
  }

  /** Orders placed by hand carry no id of their own. */
  static ClientOrderId clientId(JsonNode node) {
    String linked = node.path("orderLinkId").asText("");
    return new ClientOrderId(linked.isEmpty() ? "bybit-" + text(node, "orderId") : linked);
  }

  private static SpotOrderType type(JsonNode node) {
    if ("Market".equals(text(node, "orderType"))) {
      return SpotOrderType.MARKET;
    }
    return POST_ONLY.equals(node.path("timeInForce").asText())
        ? SpotOrderType.LIMIT_MAKER
        : SpotOrderType.LIMIT;
  }

  static SpotOrderStatus status(String status) {
    return switch (status) {
      case "New", "Created", "Untriggered", "Triggered" -> SpotOrderStatus.NEW;
      case "PartiallyFilled" -> SpotOrderStatus.PARTIALLY_FILLED;
      case "Filled" -> SpotOrderStatus.FILLED;
      case "Cancelled", "PartiallyFilledCanceled", "Deactivated" -> SpotOrderStatus.CANCELED;
      case "Rejected" -> SpotOrderStatus.REJECTED;
      default -> throw new IllegalStateException("Unknown order status " + status);
    };
  }
}
