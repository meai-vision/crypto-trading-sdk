package com.meaivision.trading.bybit.spot;

import com.meaivision.trading.base.spot.model.Environment;
import java.net.URI;

/** Where Bybit answers, for real money and for its test network. */
record BybitEndpoints(URI rest, URI webSocket) {

  static BybitEndpoints of(Environment environment) {
    return switch (environment) {
      case PRODUCTION ->
          new BybitEndpoints(
              URI.create("https://api.bybit.com"), URI.create("wss://stream.bybit.com/v5/private"));
      case TEST ->
          new BybitEndpoints(
              URI.create("https://api-testnet.bybit.com"),
              URI.create("wss://stream-testnet.bybit.com/v5/private"));
    };
  }
}
