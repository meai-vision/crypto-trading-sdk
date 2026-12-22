package com.meaivision.trading.base.transport.http;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One call of an exchange's REST API.
 *
 * @param path without the host and the query
 * @param query in the order it is sent and signed
 * @param body null when there is none
 * @param signed whether the account's keys are needed
 * @param weight what the call costs against the exchange's rate limit
 */
public record ApiRequest(
    Method method,
    String path,
    Map<String, String> query,
    String body,
    Map<String, String> headers,
    boolean signed,
    int weight) {

  public enum Method {
    GET,
    POST,
    PUT,
    DELETE
  }

  public ApiRequest {
    query = Collections.unmodifiableMap(new LinkedHashMap<>(query));
    headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
  }

  public static ApiRequest publicGet(String path, Map<String, String> query, int weight) {
    return new ApiRequest(Method.GET, path, query, null, Map.of(), false, weight);
  }

  public static ApiRequest signed(
      Method method, String path, Map<String, String> query, int weight) {
    return new ApiRequest(method, path, query, null, Map.of(), true, weight);
  }

  /** Whether the call may change something at the exchange. */
  public boolean isWrite() {
    return method != Method.GET;
  }

  public ApiRequest with(Map<String, String> newQuery, Map<String, String> newHeaders) {
    return new ApiRequest(method, path, newQuery, body, newHeaders, signed, weight);
  }
}
