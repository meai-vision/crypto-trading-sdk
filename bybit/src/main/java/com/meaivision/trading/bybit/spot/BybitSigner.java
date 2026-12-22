package com.meaivision.trading.bybit.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bybit's signature: time stamp, key, window and then what is sent, the query of a read or the body
 * of a write, exactly as it goes over the wire.
 */
final class BybitSigner implements RequestSigner {

  /** How long after its time stamp Bybit may still accept a request, in milliseconds. */
  private static final String RECEIVE_WINDOW = "5000";

  /** How far ahead the stream's login expires, in milliseconds. */
  private static final long LOGIN_LIFETIME = 10_000;

  private final ApiCredentials credentials;

  BybitSigner(ApiCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    String timestamp = Long.toString(at.toEpochMilli());
    String sent = request.body() == null ? QueryString.encode(request.query()) : request.body();
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("X-BAPI-API-KEY", credentials.apiKey());
    headers.put("X-BAPI-TIMESTAMP", timestamp);
    headers.put("X-BAPI-RECV-WINDOW", RECEIVE_WINDOW);
    headers.put("X-BAPI-SIGN", hmac(timestamp + credentials.apiKey() + RECEIVE_WINDOW + sent));
    return request.with(request.query(), headers);
  }

  /** The arguments of the login message of the private stream. */
  List<Object> loginArguments(Instant at) {
    long expires = at.toEpochMilli() + LOGIN_LIFETIME;
    return List.of(credentials.apiKey(), expires, hmac("GET/realtime" + expires));
  }

  String hmac(String payload) {
    return Hmac.sha256Hex(credentials.secretKey(), payload);
  }
}
