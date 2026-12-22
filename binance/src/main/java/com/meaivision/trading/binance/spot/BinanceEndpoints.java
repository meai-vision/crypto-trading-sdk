package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.model.Environment;
import java.net.URI;

/** Where Binance spot is reached. */
public record BinanceEndpoints(URI rest, URI webSocket) {

  private static final BinanceEndpoints PRODUCTION =
      new BinanceEndpoints(
          URI.create("https://api.binance.com"),
          URI.create("wss://ws-api.binance.com:443/ws-api/v3"));
  private static final BinanceEndpoints TEST =
      new BinanceEndpoints(
          URI.create("https://testnet.binance.vision"),
          URI.create("wss://ws-api.testnet.binance.vision/ws-api/v3"));

  public static BinanceEndpoints of(Environment environment) {
    return switch (environment) {
      case PRODUCTION -> PRODUCTION;
      case TEST -> TEST;
    };
  }
}
