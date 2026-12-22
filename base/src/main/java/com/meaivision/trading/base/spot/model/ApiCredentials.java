package com.meaivision.trading.base.spot.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The keys of one account. They never appear in {@code toString} or JSON: whoever reads the secret
 * can trade the account.
 *
 * @param passphrase only some exchanges have one; null otherwise
 */
@JsonIgnoreProperties({"apiKey", "secretKey", "passphrase"})
public record ApiCredentials(String apiKey, String secretKey, String passphrase) {

  public ApiCredentials {
    if (apiKey == null || apiKey.isBlank() || secretKey == null || secretKey.isBlank()) {
      throw new IllegalArgumentException("An api key and a secret key are required");
    }
  }

  @Override
  public String toString() {
    return "ApiCredentials[hidden]";
  }
}
