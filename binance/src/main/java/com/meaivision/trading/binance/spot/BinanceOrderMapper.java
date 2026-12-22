package com.meaivision.trading.binance.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Orders between the SDK and Binance. Binance names a conditional order by what it is for: a
 * stop-loss fires when the price moves against the side (a buy above the market, a sale below it),
 * a take-profit when it moves in its favour.
 */
final class BinanceOrderMapper {

  private static final String STOP = "STOP_LOSS";
  private static final String TAKE = "TAKE_PROFIT";
  private static final String LIMIT_SUFFIX = "_LIMIT";

  private BinanceOrderMapper() {}

  static String symbol(Instrument instrument) {
    return instrument.base() + instrument.quote();
  }

  static Map<String, String> parameters(NewOrder order) {
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put("symbol", symbol(order.instrument()));
    parameters.put("side", order.side().name());
    parameters.put("type", type(order));
    parameters.put("quantity", order.quantity().toPlainString());
    if (order.price() != null) {
      parameters.put("price", order.price().toPlainString());
    }
    // a post-only order has no time in force at Binance
    if (order.type() == SpotOrderType.LIMIT) {
      parameters.put("timeInForce", order.timeInForce().getStringValue());
    }
    if (order.isConditional()) {
      parameters.put("stopPrice", order.trigger().price().toPlainString());
    }
    parameters.put("newClientOrderId", order.clientOrderId().value());
    parameters.put("newOrderRespType", "RESULT");
    return parameters;
  }

  private static String type(NewOrder order) {
    if (!order.isConditional()) {
      return order.type().name();
    }
    if (order.type() == SpotOrderType.LIMIT_MAKER) {
      throw new NotSupportedException("Binance has no conditional post-only order");
    }
    boolean against =
        (order.side() == Side.BUY) == (order.trigger().direction() == Trigger.Direction.RISES_TO);
    String name = against ? STOP : TAKE;
    return order.type() == SpotOrderType.LIMIT ? name + LIMIT_SUFFIX : name;
  }

  /** The answer to a placement, which repeats little of what was asked. */
  static Order placed(NewOrder asked, JsonNode answer, Instant now) {
    return new Order(
        asked.instrument(),
        asked.clientOrderId(),
        text(answer, "orderId"),
        asked.side(),
        asked.type(),
        asked.quantity(),
        asked.price(),
        asked.trigger(),
        answer.has("executedQty") ? number(answer, "executedQty") : BigDecimal.ZERO,
        answer.has("status") ? status(text(answer, "status")) : SpotOrderStatus.NEW,
        answer.has("transactTime") ? JsonFields.time(answer, "transactTime") : now);
  }

  /**
   * An order as Binance describes it.
   *
   * @param id the caller's id of it: the answer to a cancellation carries the cancellation's own
   */
  static Order order(JsonNode node, Instrument instrument, ClientOrderId id) {
    Side side = Side.valueOf(text(node, "side"));
    String type = text(node, "type");
    return new Order(
        instrument,
        id,
        text(node, "orderId"),
        side,
        sdkType(type),
        number(node, "origQty"),
        priceOrNone(node, "price"),
        trigger(type, side, priceOrNone(node, "stopPrice")),
        number(node, "executedQty"),
        status(text(node, "status")),
        JsonFields.time(node, node.has("updateTime") ? "updateTime" : "transactTime"));
  }

  static SpotOrderType sdkType(String type) {
    return switch (type) {
      case "LIMIT", STOP + LIMIT_SUFFIX, TAKE + LIMIT_SUFFIX -> SpotOrderType.LIMIT;
      case "LIMIT_MAKER" -> SpotOrderType.LIMIT_MAKER;
      case "MARKET", STOP, TAKE -> SpotOrderType.MARKET;
      default -> throw new IllegalStateException("Unknown order type " + type);
    };
  }

  static Trigger trigger(String type, Side side, BigDecimal price) {
    boolean stop = type.startsWith(STOP);
    if (price == null || !(stop || type.startsWith(TAKE))) {
      return null;
    }
    boolean rises = stop == (side == Side.BUY);
    return new Trigger(price, rises ? Trigger.Direction.RISES_TO : Trigger.Direction.FALLS_TO);
  }

  static SpotOrderStatus status(String status) {
    return switch (status) {
      case "NEW", "PENDING_NEW", "PENDING_CANCEL" -> SpotOrderStatus.NEW;
      case "PARTIALLY_FILLED" -> SpotOrderStatus.PARTIALLY_FILLED;
      case "FILLED" -> SpotOrderStatus.FILLED;
      case "CANCELED" -> SpotOrderStatus.CANCELED;
      case "REJECTED" -> SpotOrderStatus.REJECTED;
      case "EXPIRED", "EXPIRED_IN_MATCH" -> SpotOrderStatus.EXPIRED;
      default -> throw new IllegalStateException("Unknown order status " + status);
    };
  }
}
