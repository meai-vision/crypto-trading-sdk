package com.meaivision.trading.gate.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Map;
import java.util.function.Function;

/** Calls Gate's version 4 interface. */
final class GateApi {

  private static final String VERSION = "/api/v4";

  private static final Map<String, String> JSON =
      Map.of("Content-Type", "application/json", "Accept", "application/json");

  private final HttpTransport transport;

  GateApi(HttpTransport transport) {
    this.transport = transport;
  }

  <T> T publicGet(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(ApiRequest.publicGet(VERSION + path, query, 1), reading);
  }

  <T> T get(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(request(ApiRequest.Method.GET, path, query, null), reading);
  }

  <T> T delete(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(request(ApiRequest.Method.DELETE, path, query, null), reading);
  }

  <T> T post(String path, Object body, Function<JsonNode, T> reading) {
    String json = JsonUtils.convertToJson(body);
    return call(request(ApiRequest.Method.POST, path, Map.of(), json), reading);
  }

  private static ApiRequest request(
      ApiRequest.Method method, String path, Map<String, String> query, String body) {
    return new ApiRequest(method, VERSION + path, query, body, JSON, true, 1);
  }

  private <T> T call(ApiRequest request, Function<JsonNode, T> reading) {
    String body = transport.send(request).body();
    try {
      return reading.apply(JsonUtils.convertToJsonTree(body));
    } catch (RuntimeException e) {
      String message = "Cannot read the answer to " + request.method() + " " + request.path();
      throw request.isWrite()
          ? new OutcomeUnknownException(message, e)
          : new ExchangeUnavailableException(message, e);
    }
  }
}
