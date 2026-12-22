package com.meaivision.trading.mexc.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.HttpTransport;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Map;
import java.util.function.Function;

/** Calls MEXC, which takes every parameter in the query, and reads its answer. */
final class MexcApi {

  /** MEXC refuses the usual content type of a form. */
  private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");

  private final HttpTransport transport;
  private final MexcErrorMapper errors;

  MexcApi(HttpTransport transport, MexcErrorMapper errors) {
    this.transport = transport;
    this.errors = errors;
  }

  <T> T publicGet(String path, Map<String, String> query, int weight, Function<JsonNode, T> read) {
    return call(ApiRequest.publicGet(path, query, weight), read);
  }

  <T> T signed(
      ApiRequest.Method method,
      String path,
      Map<String, String> query,
      int weight,
      Function<JsonNode, T> read) {
    return call(new ApiRequest(method, path, query, null, JSON, true, weight), read);
  }

  private <T> T call(ApiRequest request, Function<JsonNode, T> read) {
    String body = transport.send(request).body();
    JsonNode answer;
    try {
      answer = JsonUtils.convertToJsonTree(body);
    } catch (RuntimeException e) {
      throw unreadable(request, e);
    }
    // a refusal can come with status 200; an answer that carries data has no code and message
    if (answer.has("code") && answer.has("msg")) {
      int code = answer.path("code").asInt();
      if (code != 0 && code != 200) {
        throw errors.map(code, answer.path("msg").asText());
      }
    }
    try {
      return read.apply(answer);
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
