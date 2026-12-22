package com.meaivision.trading.mexc.spot;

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
import java.util.LinkedHashMap;
import java.util.Map;

/** Between the SDK's orders and MEXC's words for them. */
final class MexcOrderMapper {

  private MexcOrderMapper() {}

  static String symbol(Instrument instrument) {
    return instrument.base() + instrument.quote();
  }

  static Side side(String word) {
    return switch (word) {
      case "BUY" -> Side.BUY;
      case "SELL" -> Side.SELL;
      default -> throw new IllegalStateException("Unknown side " + word);
    };
  }

  static Map<String, String> parameters(NewOrder order) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", symbol(order.instrument()));
    parameters.put("side", order.side() == Side.BUY ? "BUY" : "SELL");
    parameters.put("type", type(order));
    parameters.put("quantity", order.quantity().toPlainString());
    if (order.type() != SpotOrderType.MARKET) {
      parameters.put("price", order.price().toPlainString());
    }
    parameters.put("newClientOrderId", order.clientOrderId().value());
    return parameters;
  }

  /** MEXC has no time in force: it is a kind of order there. */
  private static String type(NewOrder order) {
    if (order.type() == SpotOrderType.MARKET) {
      return "MARKET";
    }
    if (order.type() == SpotOrderType.LIMIT_MAKER) {
      return "LIMIT_MAKER";
    }
    return switch (order.timeInForce().getStringValue()) {
      case "IOC" -> "IMMEDIATE_OR_CANCEL";
      case "FOK" -> "FILL_OR_KILL";
      default -> "LIMIT";
    };
  }

  static Order order(JsonNode node, Instrument instrument) {
    SpotOrderType type =
        switch (text(node, "type")) {
          case "MARKET" -> SpotOrderType.MARKET;
          case "LIMIT_MAKER" -> SpotOrderType.LIMIT_MAKER;
          default -> SpotOrderType.LIMIT;
        };
    return new Order(
        instrument,
        clientId(node),
        text(node, "orderId"),
        side(text(node, "side")),
        type,
        number(node, "origQty"),
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        null,
        number(node, "executedQty"),
        status(text(node, "status")),
        JsonFields.time(node, optional(node, "updateTime").isEmpty() ? "time" : "updateTime"));
  }

  /** Orders placed by hand may carry no id of their own. */
  static ClientOrderId clientId(JsonNode node) {
    String own = optional(node, "clientOrderId");
    return new ClientOrderId(own.isEmpty() ? "mexc-" + text(node, "orderId") : own);
  }

  private static SpotOrderStatus status(String status) {
    return switch (status) {
      case "NEW" -> SpotOrderStatus.NEW;
      case "PARTIALLY_FILLED" -> SpotOrderStatus.PARTIALLY_FILLED;
      case "FILLED" -> SpotOrderStatus.FILLED;
      case "CANCELED", "PARTIALLY_CANCELED" -> SpotOrderStatus.CANCELED;
      default -> throw new IllegalStateException("Unknown order status " + status);
    };
  }
}
