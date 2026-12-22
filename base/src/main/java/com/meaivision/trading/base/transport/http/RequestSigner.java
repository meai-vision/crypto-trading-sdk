package com.meaivision.trading.base.transport.http;

import java.time.Instant;

/** Adds an exchange's authentication to a request. */
public interface RequestSigner {

  /**
   * @param at the exchange's time now, see {@link ServerClock}
   */
  ApiRequest sign(ApiRequest request, Instant at);
}
