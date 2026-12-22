package com.meaivision.trading.base.transport.http;

/** Sends calls to one exchange. */
public interface HttpTransport {

  /**
   * The answer of a successful call. Nothing is retried.
   *
   * @throws com.meaivision.trading.base.spot.exception.SpotException for every other outcome
   */
  ApiResponse send(ApiRequest request);
}
