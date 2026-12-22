package com.meaivision.trading.bitget.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bitget's signature over time stamp, method, path with query and body. */
final class BitgetSigner implements RequestSigner {

  private final ApiCredentials credentials;

  BitgetSigner(ApiCredentials credentials) {
    if (credentials.passphrase() == null) {
      throw new IllegalArgumentException("Bitget keys come with a passphrase");
    }
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    String timestamp = Long.toString(at.toEpochMilli());
    String path =
        request.query().isEmpty()
            ? request.path()
            : request.path() + "?" + QueryString.encode(request.query());
    String body = request.body() == null ? "" : request.body();
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("ACCESS-KEY", credentials.apiKey());
    headers.put("ACCESS-TIMESTAMP", timestamp);
    headers.put("ACCESS-PASSPHRASE", credentials.passphrase());
    headers.put("ACCESS-SIGN", hmac(timestamp + request.method() + path + body));
    return request.with(request.query(), headers);
  }

  /** The login message of the private stream; unlike a request it counts time in seconds. */
  Map<String, String> login(Instant at) {
    String seconds = Long.toString(at.getEpochSecond());
    return Map.of(
        "apiKey", credentials.apiKey(),
        "passphrase", credentials.passphrase(),
        "timestamp", seconds,
        "sign", hmac(seconds + "GET/user/verify"));
  }

  String hmac(String payload) {
    return Hmac.sha256Base64(credentials.secretKey(), payload);
  }
}
