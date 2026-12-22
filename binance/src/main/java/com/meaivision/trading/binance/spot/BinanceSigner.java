package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Binance's HMAC SHA-256 signature, for REST calls and for WebSocket API requests. */
final class BinanceSigner implements RequestSigner {

  /** How long after its time stamp Binance may still accept a request, in milliseconds. */
  private static final String RECEIVE_WINDOW = "5000";

  private final ApiCredentials credentials;

  BinanceSigner(ApiCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    Map<String, String> query = new LinkedHashMap<>(request.query());
    query.put("recvWindow", RECEIVE_WINDOW);
    query.put("timestamp", Long.toString(at.toEpochMilli()));
    query.put("signature", hmac(QueryString.encode(query)));
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("X-MBX-APIKEY", credentials.apiKey());
    return request.with(query, headers);
  }

  /** The parameters of a WebSocket API request: there they are signed in alphabetical order. */
  Map<String, String> webSocketParameters(Instant at) {
    Map<String, String> parameters = new TreeMap<>();
    parameters.put("apiKey", credentials.apiKey());
    parameters.put("recvWindow", RECEIVE_WINDOW);
    parameters.put("timestamp", Long.toString(at.toEpochMilli()));
    String signed =
        parameters.entrySet().stream()
            .map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining("&"));
    parameters.put("signature", hmac(signed));
    return parameters;
  }

  String hmac(String payload) {
    return Hmac.sha256Hex(credentials.secretKey(), payload);
  }
}
