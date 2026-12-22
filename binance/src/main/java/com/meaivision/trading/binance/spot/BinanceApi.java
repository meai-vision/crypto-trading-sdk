package com.meaivision.trading.binance.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Map;
import java.util.function.Function;

/** One REST call and the reading of its answer. */
final class BinanceApi {

  private final HttpTransport transport;

  BinanceApi(HttpTransport transport) {
    this.transport = transport;
  }

  <T> T publicGet(
      String path, Map<String, String> query, int weight, Function<JsonNode, T> reading) {
    return call(ApiRequest.publicGet(path, query, weight), reading);
  }

  <T> T signed(
      ApiRequest.Method method,
      String path,
      Map<String, String> query,
      int weight,
      Function<JsonNode, T> reading) {
    return call(ApiRequest.signed(method, path, query, weight), reading);
  }

  /** An answer that cannot be read leaves a change as unknown as no answer does. */
  private <T> T call(ApiRequest request, Function<JsonNode, T> reading) {
    String body = transport.send(request).body();
    try {
      return reading.apply(JsonUtils.convertToJsonTree(body));
    } catch (RuntimeException e) {
      String message = "Cannot read the answer to " + request.method() + " " + request.path();
      if (request.isWrite()) {
        throw new OutcomeUnknownException(message, e);
      }
      throw new ExchangeUnavailableException(message, e);
    }
  }
}
