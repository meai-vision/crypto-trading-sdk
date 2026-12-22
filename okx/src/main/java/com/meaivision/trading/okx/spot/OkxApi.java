package com.meaivision.trading.okx.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Calls OKX and reads the {@code data} of the answer, or says what went wrong. */
final class OkxApi {

  private final HttpTransport transport;
  private final OkxErrorMapper errors;
  private final Map<String, String> headers;

  OkxApi(HttpTransport transport, OkxErrorMapper errors, boolean demo) {
    this.transport = transport;
    this.errors = errors;
    this.headers = demo ? Map.of("x-simulated-trading", "1") : Map.of();
  }

  <T> T publicGet(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(request(ApiRequest.Method.GET, path, query, null, false), reading);
  }

  <T> T get(String path, Map<String, String> query, Function<JsonNode, T> reading) {
    return call(request(ApiRequest.Method.GET, path, query, null, true), reading);
  }

  <T> T post(String path, Object body, Function<JsonNode, T> reading) {
    String json = JsonUtils.convertToJson(body);
    return call(request(ApiRequest.Method.POST, path, Map.of(), json, true), reading);
  }

  private ApiRequest request(
      ApiRequest.Method method,
      String path,
      Map<String, String> query,
      String body,
      boolean signed) {
    Map<String, String> sent = new LinkedHashMap<>(headers);
    if (body != null) {
      sent.put("Content-Type", "application/json");
    }
    return new ApiRequest(method, path, query, body, sent, signed, 1);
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
    // a refused order says why beside its own entry; the outer code only says that one failed
    JsonNode entry = answer.path("data").path(0);
    int entryCode = entry.path("sCode").asInt(0);
    if (entryCode != 0) {
      throw errors.map(request.isWrite(), entryCode, entry.path("sMsg").asText());
    }
    int code = answer.path("code").asInt(-1);
    if (code != 0) {
      throw errors.map(request.isWrite(), code, answer.path("msg").asText());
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
