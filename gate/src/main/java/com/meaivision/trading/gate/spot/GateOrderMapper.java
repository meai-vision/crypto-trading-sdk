package com.meaivision.trading.gate.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.priceOrNone;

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
import java.util.Locale;
import java.util.Map;

/** Between the SDK's orders and Gate's words for them. */
final class GateOrderMapper {

  /** What Gate requires in front of a caller's own id. */
  private static final String OWN = "t-";

  private GateOrderMapper() {}

  static String pair(Instrument instrument) {
    return instrument.base() + "_" + instrument.quote();
  }

  static String text(ClientOrderId id) {
    return OWN + id.value();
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
    body.put("text", text(order.clientOrderId()));
    body.put("currency_pair", pair(order.instrument()));
    body.put("account", "spot");
    body.put("side", order.side() == Side.BUY ? "buy" : "sell");
    body.put("amount", order.quantity().toPlainString());
    if (order.type() == SpotOrderType.MARKET) {
      body.put("type", "market");
      body.put("time_in_force", "ioc");
    } else {
      body.put("type", "limit");
      body.put("price", order.price().toPlainString());
      body.put(
          "time_in_force",
          order.type() == SpotOrderType.LIMIT_MAKER
              ? "poc"
              : order.timeInForce().getStringValue().toLowerCase(Locale.ROOT));
    }
    return body;
  }

  /**
   * An order as Gate lists it, or as its stream pushes it, where {@code event} says what happened
   * instead of {@code status}.
   */
  static Order order(JsonNode node, Instrument instrument) {
    Side side = side(required(node, "side"));
    SpotOrderType type =
        "market".equals(required(node, "type"))
            ? SpotOrderType.MARKET
            : "poc".equals(optional(node, "time_in_force"))
                ? SpotOrderType.LIMIT_MAKER
                : SpotOrderType.LIMIT;
    BigDecimal filled = decimal(node, "filled_amount");
    // the amount of a market buy counts money, so its quantity is what it bought
    boolean sizedInMoney = type == SpotOrderType.MARKET && side == Side.BUY;
    BigDecimal quantity = sizedInMoney ? filled : number(node, "amount");
    return new Order(
        instrument,
        clientId(node, "id"),
        required(node, "id"),
        side,
        type,
        quantity,
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "price"),
        null,
        filled,
        status(node, quantity, filled),
        time(
            node,
            optional(node, "update_time_ms").isEmpty() ? "create_time_ms" : "update_time_ms"));
  }

  /** Orders placed elsewhere carry Gate's name of where from, or nothing. */
  static ClientOrderId clientId(JsonNode node, String orderIdField) {
    String own = optional(node, "text");
    return new ClientOrderId(
        own.startsWith(OWN) ? own.substring(OWN.length()) : "gate-" + required(node, orderIdField));
  }

  /** Gate writes some times in milliseconds with a fraction. */
  static Instant time(JsonNode node, String field) {
    return Instant.ofEpochMilli(new BigDecimal(required(node, field)).longValue());
  }

  private static SpotOrderStatus status(JsonNode node, BigDecimal quantity, BigDecimal filled) {
    boolean open =
        "open".equals(optional(node, "status"))
            || "put".equals(optional(node, "event"))
            || "update".equals(optional(node, "event"));
    boolean whole = filled.signum() > 0 && filled.compareTo(quantity) >= 0;
    if (whole) {
      return SpotOrderStatus.FILLED;
    }
    if (!open) {
      return SpotOrderStatus.CANCELED;
    }
    return filled.signum() > 0 ? SpotOrderStatus.PARTIALLY_FILLED : SpotOrderStatus.NEW;
  }

  private static BigDecimal decimal(JsonNode node, String field) {
    String value = optional(node, field);
    return value.isEmpty() ? BigDecimal.ZERO : new BigDecimal(value);
  }

  private static String required(JsonNode node, String field) {
    return JsonFields.text(node, field);
  }
}
