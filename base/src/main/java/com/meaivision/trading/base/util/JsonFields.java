package com.meaivision.trading.base.util;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;

/** Reads fields of an exchange's answer; one that is missing is an error, never a default. */
public final class JsonFields {

  private JsonFields() {}

  public static String text(JsonNode node, String field) {
    String value = optional(node, field);
    if (value.isEmpty()) {
      throw new IllegalStateException("The answer has no " + field);
    }
    return value;
  }

  /** The field, or an empty text where the exchange sent none. */
  public static String optional(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value == null || value.isNull() ? "" : value.asText();
  }

  public static BigDecimal number(JsonNode node, String field) {
    return new BigDecimal(text(node, field));
  }

  /** Exchanges write an empty text or a zero where an order has no such price. */
  public static BigDecimal priceOrNone(JsonNode node, String field) {
    String value = optional(node, field);
    if (value.isEmpty()) {
      return null;
    }
    BigDecimal price = new BigDecimal(value);
    return price.signum() == 0 ? null : price;
  }

  /** A time in milliseconds since 1970. */
  public static Instant time(JsonNode node, String field) {
    return Instant.ofEpochMilli(Long.parseLong(text(node, field)));
  }
}
