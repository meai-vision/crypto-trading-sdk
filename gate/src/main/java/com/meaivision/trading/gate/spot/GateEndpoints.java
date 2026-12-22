package com.meaivision.trading.gate.spot;

import com.meaivision.trading.base.spot.model.Environment;
import java.net.URI;

/** Where Gate answers, for real money and for its test network. */
record GateEndpoints(URI rest, URI webSocket) {

  static GateEndpoints of(Environment environment) {
    return switch (environment) {
      case PRODUCTION ->
          new GateEndpoints(
              URI.create("https://api.gateio.ws"), URI.create("wss://api.gateio.ws/ws/v4/"));
      case TEST ->
          new GateEndpoints(
              URI.create("https://api-testnet.gateapi.io"),
              URI.create("wss://ws-testnet.gate.com/v4/ws/spot"));
    };
  }
}
