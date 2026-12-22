package com.meaivision.trading.bitget.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Map;
import java.util.function.Function;

/** Calls Bitget and reads the {@code data} of the answer, or says what went wrong. */
final class BitgetApi {

  private static final String SUCCESS = "00000";
  private static final Map<String, String> HEADERS =
      Map.of("Content-Type", "application/json", "locale", "en-US");

  private final HttpTransport transport;
  private final BitgetErrorMapper errors;

  BitgetApi(HttpTransport transport, BitgetErrorMapper errors) {
    this.transport = transport;
    this.errors = errors;
  }

  <T> T publicGet(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(ApiRequest.publicGet(path, query, 1), reading);
  }

  <T> T get(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(
        new ApiRequest(ApiRequest.Method.GET, path, query, null, HEADERS, true, 1), reading);
  }

  <T> T post(String path, Object body, Function<JsonNode, T> reading) {
    String json = JsonUtils.convertToJson(body);
    return call(
        new ApiRequest(ApiRequest.Method.POST, path, Map.of(), json, HEADERS, true, 1), reading);
  }

  private <T> T call(ApiRequest request, Function<JsonNode, T> reading) {
    String body = transport.send(request).body();
    JsonNode answer;
    try {
      answer = JsonUtils.convertToJsonTree(body);
    } catch (RuntimeException e) {
      throw unreadable(request, e);
    }
    if (!answer.has("code")) {
      throw unreadable(request, null);
    }
    if (!SUCCESS.equals(answer.path("code").asText())) {
      throw errors.map(request.isWrite(), answer.path("code").asInt(), answer.path("msg").asText());
    }
    try {
      return reading.apply(answer.path("data"));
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
