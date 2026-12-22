package com.meaivision.trading.gate.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Gate's signature: method, path, query, the hash of the body and the time, one to a line. */
final class GateSigner implements RequestSigner {

  private final ApiCredentials credentials;

  GateSigner(ApiCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    String timestamp = Long.toString(at.getEpochSecond());
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("KEY", credentials.apiKey());
    headers.put("Timestamp", timestamp);
    headers.put("SIGN", hmac(signed(request, timestamp)));
    return request.with(request.query(), headers);
  }

  /** The text that is signed; the query holds nothing that encoding would change. */
  static String signed(ApiRequest request, String timestamp) {
    return String.join(
        "\n",
        request.method().name(),
        request.path(),
        QueryString.encode(request.query()),
        sha512(request.body() == null ? "" : request.body()),
        timestamp);
  }

  /** The signature of a subscription of the private stream. */
  Map<String, String> subscription(String channel, long time) {
    return Map.of(
        "method",
        "api_key",
        "KEY",
        credentials.apiKey(),
        "SIGN",
        hmac("channel=" + channel + "&event=subscribe&time=" + time));
  }

  String hmac(String payload) {
    return Hmac.sha512Hex(credentials.secretKey(), payload);
  }

  private static String sha512(String text) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-512").digest(text.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("No SHA-512", e);
    }
  }
}
