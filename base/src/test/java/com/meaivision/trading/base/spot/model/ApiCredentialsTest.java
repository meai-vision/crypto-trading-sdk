package com.meaivision.trading.base.spot.model;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.meaivision.trading.base.util.JsonUtils;
import org.junit.jupiter.api.Test;

class ApiCredentialsTest {

  private final ApiCredentials credentials =
      new ApiCredentials("the-api-key", "the-secret-key", "the-passphrase");

  @Test
  void theKeysAreNotPrinted() {
    assertFalse(credentials.toString().contains("the-"));
  }

  @Test
  void theKeysAreNotWrittenToJson() {
    String json = JsonUtils.convertToJson(credentials);

    assertFalse(json.contains("the-"), json);
  }
}
