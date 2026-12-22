package com.meaivision.trading.whitebit.spot;

import com.meaivision.trading.base.spot.exception.NotSupportedException;
import com.meaivision.trading.base.spot.model.Environment;
import java.net.URI;

/** Where WhiteBIT answers. It has no test network. */
record WhitebitEndpoints(URI rest, URI webSocket) {

  static WhitebitEndpoints of(Environment environment) {
    if (environment != Environment.PRODUCTION) {
      throw new NotSupportedException("WhiteBIT has no test network");
    }
    return new WhitebitEndpoints(
        URI.create("https://whitebit.com"), URI.create("wss://wss.whitebit.com/ws"));
  }
}
