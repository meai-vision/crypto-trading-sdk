package com.meaivision.trading.whitebit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Map;
import java.util.function.Function;

/**
 * Calls WhiteBIT's version 4 interface. Every private call is a {@code POST}, reads included, so
 * the caller says which calls change something.
 */
final class WhitebitApi {

  private static final Map<String, String> JSON = Map.of("Content-type", "application/json");

  private final HttpTransport transport;

  WhitebitApi(HttpTransport transport) {
    this.transport = transport;
  }

  <T> T publicGet(String path, Function<JsonNode, T> reading) {
    ApiRequest request = ApiRequest.publicGet(path, Map.of(), 1);
    return read(request, transport.send(request).body(), reading);
  }

  /** A call that changes nothing: with no answer it has simply failed. */
  <T> T query(String path, Map<String, Object> params, Function<JsonNode, T> reading) {
    ApiRequest request = post(path, params);
    try {
      return read(request, transport.send(request).body(), reading);
    } catch (OutcomeUnknownException e) {
      throw new ExchangeUnavailableException(e.getMessage(), e);
    }
  }

  /** A call that places or cancels: an answer that cannot be read leaves the outcome open. */
  <T> T change(String path, Map<String, Object> params, Function<JsonNode, T> reading) {
    ApiRequest request = post(path, params);
    String body = transport.send(request).body();
    try {
      return reading.apply(JsonUtils.convertToJsonTree(body));
    } catch (RuntimeException e) {
      throw new OutcomeUnknownException("Cannot read the answer to " + path, e);
    }
  }

  private static ApiRequest post(String path, Map<String, Object> params) {
    return new ApiRequest(
        ApiRequest.Method.POST, path, Map.of(), JsonUtils.convertToJson(params), JSON, true, 1);
  }

  private static <T> T read(ApiRequest request, String body, Function<JsonNode, T> reading) {
    try {
      return reading.apply(JsonUtils.convertToJsonTree(body));
    } catch (RuntimeException e) {
      throw new ExchangeUnavailableException("Cannot read the answer to " + request.path(), e);
    }
  }
}
