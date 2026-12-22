package com.meaivision.trading.base.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.meaivision.trading.base.util.JsonUtils;
import org.junit.jupiter.api.Test;

class TradingClientSettingsTest {

  private final TradingClientSettings.TradingClientSettingsBuilder builder =
      TradingClientSettings.builder()
          .apiKey("the-api-key")
          .secretKey("the-secret-key")
          .passphrase("the-passphrase");

  private static void assertHoldsNoKey(String text) {
    assertFalse(text.contains("the-"), text);
  }

  @Test
  void theKeysAreNotPrinted() {
    assertHoldsNoKey(builder.build().toString());
  }

  @Test
  void theBuilderDoesNotPrintThemEither() {
    assertHoldsNoKey(builder.toString());
  }

  @Test
  void theKeysAreNotWrittenToJson() {
    assertHoldsNoKey(JsonUtils.convertToJson(builder.build()));
  }

  @Test
  void theKeysAreStillReadFromJson() {
    TradingClientSettings read =
        JsonUtils.convertToObject(
            JsonUtils.convertToJsonTree("{\"secretKey\":\"s\"}"), TradingClientSettings.class);

    assertEquals("s", read.getSecretKey());
  }
}
