package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Binance's HMAC SHA-256 signature, for REST calls and for WebSocket API requests. */
final class BinanceSigner implements RequestSigner {

  private static final String ALGORITHM = "HmacSHA256";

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
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(
          new SecretKeySpec(credentials.secretKey().getBytes(StandardCharsets.UTF_8), ALGORITHM));
      return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot sign with " + ALGORITHM, e);
    }
  }
}
