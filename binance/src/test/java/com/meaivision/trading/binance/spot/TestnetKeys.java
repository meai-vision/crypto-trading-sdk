package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;

/** The keys of a Binance test network account, taken from the environment. */
final class TestnetKeys {

  static final String API_KEY = "BINANCE_TESTNET_API_KEY";
  static final String SECRET_KEY = "BINANCE_TESTNET_SECRET_KEY";

  private TestnetKeys() {}

  static ApiCredentials read() {
    return new ApiCredentials(System.getenv(API_KEY), System.getenv(SECRET_KEY), null);
  }
}
