package com.meaivision.trading.okx.spot;

import com.meaivision.trading.base.spot.model.Environment;
import java.net.URI;

/**
 * Where OKX answers. Its demo trading shares the REST address with real money and is chosen by a
 * header, so {@code demo} travels with the addresses.
 *
 * <p>These are the global domains. Accounts registered in the EEA, the US or Australia are served
 * from other ones.
 */
record OkxEndpoints(URI rest, URI webSocket, boolean demo) {

  static OkxEndpoints of(Environment environment) {
    URI rest = URI.create("https://openapi.okx.com");
    return switch (environment) {
      case PRODUCTION ->
          new OkxEndpoints(rest, URI.create("wss://ws.okx.com/ws/v5/private"), false);
      case TEST -> new OkxEndpoints(rest, URI.create("wss://wspap.okx.com/ws/v5/private"), true);
    };
  }
}
