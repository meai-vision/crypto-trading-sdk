package com.meaivision.trading.base.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * The keys of one exchange account. None of them may reach a log, an exception message or a JSON
 * dump by accident, so they are left out of every textual form of this object: whoever can read the
 * secret key can trade the account. JSON can still be read into it; written, it is {@code {}}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(
    value = {"apiKey", "secretKey", "passphrase"},
    allowSetters = true)
public class TradingClientSettings {

  @ToString.Exclude private String apiKey;

  @ToString.Exclude private String secretKey;

  @ToString.Exclude private String passphrase;

  /** Lombok's builder would otherwise print the values it holds. */
  public static class TradingClientSettingsBuilder {
    @Override
    public String toString() {
      return "TradingClientSettingsBuilder";
    }
  }
}
