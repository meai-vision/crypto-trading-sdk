package com.meaivision.trading.base.spot.model;

import java.util.regex.Pattern;

/**
 * A traded pair, independent of how an exchange writes it: each adapter turns it into {@code
 * BTCUSDT}, {@code BTC-USDT} or {@code BTC_USDT}.
 */
public record Instrument(String base, String quote) {

  private static final Pattern ASSET = Pattern.compile("[A-Z0-9]+");

  public Instrument {
    requireAsset(base);
    requireAsset(quote);
  }

  private static void requireAsset(String asset) {
    if (asset == null || !ASSET.matcher(asset).matches()) {
      throw new IllegalArgumentException("Not an asset code: " + asset);
    }
  }

  @Override
  public String toString() {
    return base + "/" + quote;
  }
}
