package com.meaivision.trading.bybit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Calls Bybit and reads the {@code result} of the answer, or says what went wrong. */
final class BybitApi {

  private final HttpTransport transport;
  private final BybitErrorMapper errors;

  BybitApi(HttpTransport transport, BybitErrorMapper errors) {
    this.transport = transport;
    this.errors = errors;
  }

  <T> T publicGet(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(ApiRequest.publicGet(path, query, 1), reading);
  }

  <T> T get(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(ApiRequest.signed(ApiRequest.Method.GET, path, query, 1), reading);
  }

  <T> T post(String path, Map<String, ?> body, Function<JsonNode, T> reading) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "application/json");
    ApiRequest request =
        new ApiRequest(
            ApiRequest.Method.POST,
            path,
            Map.of(),
            JsonUtils.convertToJson(body),
            headers,
            true,
            1);
    return call(request, reading);
  }

  private <T> T call(ApiRequest request, Function<JsonNode, T> reading) {
    String body = transport.send(request).body();
    JsonNode answer;
    try {
      answer = JsonUtils.convertToJsonTree(body);
    } catch (RuntimeException e) {
      throw unreadable(request, e);
    }
    int code = answer.path("retCode").asInt(-1);
    if (code != 0) {
      throw answer.has("retCode")
          ? errors.map(request.isWrite(), code, answer.path("retMsg").asText())
          : unreadable(request, null);
    }
    try {
      return reading.apply(answer.path("result"));
    } catch (RuntimeException e) {
      throw unreadable(request, e);
    }
  }

  private static RuntimeException unreadable(ApiRequest request, Exception cause) {
    String message = "Cannot read the answer to " + request.method() + " " + request.path();
    return request.isWrite()
        ? new OutcomeUnknownException(message, cause)
        : new ExchangeUnavailableException(message, cause);
  }
}
