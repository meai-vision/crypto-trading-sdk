package com.meaivision.trading.bybit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;

/** Reads Bybit's fields; one that is missing is an error, never a default. */
final class BybitJson {

  private BybitJson() {}

  static String text(JsonNode node, String field) {
    String value = node.path(field).asText("");
    if (value.isEmpty()) {
      throw new IllegalStateException("Bybit sent no " + field);
    }
    return value;
  }

  static BigDecimal number(JsonNode node, String field) {
    return new BigDecimal(text(node, field));
  }

  /** Bybit writes an empty text or a zero where an order has no such price. */
  static BigDecimal priceOrNone(JsonNode node, String field) {
    String value = node.path(field).asText("");
    if (value.isEmpty()) {
      return null;
    }
    BigDecimal price = new BigDecimal(value);
    return price.signum() == 0 ? null : price;
  }

  static Instant time(JsonNode node, String field) {
    return Instant.ofEpochMilli(Long.parseLong(text(node, field)));
  }
}
