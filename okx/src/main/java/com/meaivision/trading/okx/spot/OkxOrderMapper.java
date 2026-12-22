package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.priceOrNone;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.NotSupportedException;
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
import java.util.Locale;
import java.util.Map;

/**
 * Between the SDK's orders and OKX's words for them. OKX keeps a conditional order apart, as an
 * "algo" order, which makes an ordinary order of its own once it triggers.
 */
final class OkxOrderMapper {

  static final String SPOT = "SPOT";
  static final String TRIGGER = "trigger";

  /** A market order's quantity counts coins; OKX would take a market buy's for money. */
  private static final String IN_COINS = "base_ccy";

  private static final String AT_MARKET = "-1";

  private OkxOrderMapper() {}

  static String instId(Instrument instrument) {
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

  /** An order that does not wait: {@code /trade/order}. */
  static Map<String, String> body(NewOrder order) {
    Map<String, String> body = common(order);
    body.put("clOrdId", order.clientOrderId().value());
    if (order.type() == SpotOrderType.MARKET) {
      body.put("ordType", "market");
      body.put("tgtCcy", IN_COINS);
    } else {
      body.put("ordType", limitType(order));
      body.put("px", order.price().toPlainString());
    }
    return body;
  }

  /** An order that waits for a price: {@code /trade/order-algo}. */
  static Map<String, String> algoBody(NewOrder order) {
    if (order.type() == SpotOrderType.LIMIT_MAKER) {
      throw new NotSupportedException("OKX has no post-only order that waits for a price");
    }
    Map<String, String> body = common(order);
    body.put("algoClOrdId", order.clientOrderId().value());
    body.put("ordType", TRIGGER);
    body.put("triggerPx", order.trigger().price().toPlainString());
    body.put("triggerPxType", "last");
    if (order.type() == SpotOrderType.MARKET) {
      body.put("orderPx", AT_MARKET);
      body.put("tgtCcy", IN_COINS);
    } else {
      body.put("orderPx", order.price().toPlainString());
    }
    return body;
  }

  private static Map<String, String> common(NewOrder order) {
    Map<String, String> body = new LinkedHashMap<>();
    body.put("instId", instId(order.instrument()));
    body.put("tdMode", "cash");
    body.put("side", word(order.side()));
    body.put("sz", order.quantity().toPlainString());
    return body;
  }

  private static String limitType(NewOrder order) {
    if (order.type() == SpotOrderType.LIMIT_MAKER) {
      return "post_only";
    }
    String timeInForce = order.timeInForce().getStringValue().toLowerCase(Locale.ROOT);
    return "gtc".equals(timeInForce) ? "limit" : timeInForce;
  }

  /**
   * An ordinary order as OKX lists it or pushes it.
   *
   * @param trigger what it waited for before it became an order, or null
   */
  static Order order(JsonNode node, Instrument instrument, Trigger trigger) {
    String ordType = text(node, "ordType");
    SpotOrderType type =
        switch (ordType) {
          case "market" -> SpotOrderType.MARKET;
          case "post_only" -> SpotOrderType.LIMIT_MAKER;
          default -> SpotOrderType.LIMIT;
        };
    return new Order(
        instrument,
        clientId(node),
        text(node, "ordId"),
        side(text(node, "side")),
        type,
        number(node, "sz"),
        type == SpotOrderType.MARKET ? null : priceOrNone(node, "px"),
        trigger,
        new BigDecimal(text(node, "accFillSz")),
        status(text(node, "state")),
        JsonFields.time(node, "uTime"));
  }

  /** A conditional order that has not made an ordinary one. */
  static Order waiting(JsonNode algo, Instrument instrument, Trigger trigger) {
    BigDecimal price = priceOrNone(algo, "ordPx");
    boolean market = price == null || price.signum() < 0;
    return new Order(
        instrument,
        clientId(algo),
        text(algo, "algoId"),
        side(text(algo, "side")),
        market ? SpotOrderType.MARKET : SpotOrderType.LIMIT,
        number(algo, "sz"),
        market ? null : price,
        trigger,
        BigDecimal.ZERO,
        algoStatus(text(algo, "state")),
        JsonFields.time(algo, optional(algo, "uTime").isEmpty() ? "cTime" : "uTime"));
  }

  /**
   * The caller's name of an order. An order made by a conditional one carries that one's name,
   * which comes first; orders placed by hand have neither.
   */
  static ClientOrderId clientId(JsonNode node) {
    String name = optional(node, "algoClOrdId");
    if (name.isEmpty()) {
      name = optional(node, "clOrdId");
    }
    return new ClientOrderId(name.isEmpty() ? "okx-" + text(node, "ordId") : name);
  }

  static SpotOrderStatus status(String state) {
    return switch (state) {
      case "live" -> SpotOrderStatus.NEW;
      case "partially_filled" -> SpotOrderStatus.PARTIALLY_FILLED;
      case "filled" -> SpotOrderStatus.FILLED;
      case "canceled", "mmp_canceled" -> SpotOrderStatus.CANCELED;
      default -> throw new IllegalStateException("Unknown order state " + state);
    };
  }

  private static SpotOrderStatus algoStatus(String state) {
    return switch (state) {
      case "live", "pause" -> SpotOrderStatus.NEW;
      case "canceled" -> SpotOrderStatus.CANCELED;
      case "order_failed" -> SpotOrderStatus.REJECTED;
      default -> throw new IllegalStateException("Unknown algo state " + state);
    };
  }
}
