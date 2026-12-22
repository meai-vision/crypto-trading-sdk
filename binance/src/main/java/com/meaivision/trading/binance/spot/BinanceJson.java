package com.meaivision.trading.binance.spot;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;

/** Reading Binance's JSON: a missing field is an error, never a silent zero. */
final class BinanceJson {

  private BinanceJson() {}

  static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      throw new IllegalStateException("Binance sent no " + field);
    }
    return value.asText();
  }

  static BigDecimal number(JsonNode node, String field) {
    return new BigDecimal(text(node, field));
  }

  static Instant time(JsonNode node, String field) {
    return Instant.ofEpochMilli(Long.parseLong(text(node, field)));
  }

  /** Binance writes a price that does not apply as zero. */
  static BigDecimal priceOrNone(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      return null;
    }
    BigDecimal price = new BigDecimal(value.asText());
    return price.signum() == 0 ? null : price;
  }
}
