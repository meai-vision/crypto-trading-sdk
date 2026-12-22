package com.meaivision.trading.mexc.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** MEXC's signature over the query as it is sent. */
final class MexcSigner implements RequestSigner {

  /** How long after its time stamp MEXC may still accept a request, in milliseconds. */
  private static final String RECEIVE_WINDOW = "5000";

  private final ApiCredentials credentials;

  MexcSigner(ApiCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    Map<String, String> query = new LinkedHashMap<>(request.query());
    query.put("recvWindow", RECEIVE_WINDOW);
    query.put("timestamp", Long.toString(at.toEpochMilli()));
    query.put("signature", hmac(QueryString.encode(query)));
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("X-MEXC-APIKEY", credentials.apiKey());
    return request.with(query, headers);
  }

  String hmac(String payload) {
    return Hmac.sha256Hex(credentials.secretKey(), payload);
  }
}
