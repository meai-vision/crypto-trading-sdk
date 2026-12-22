package com.meaivision.trading.okx.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** OKX's signature over time stamp, method, path with query and body. */
final class OkxSigner implements RequestSigner {

  private static final DateTimeFormatter TIMESTAMP =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private final ApiCredentials credentials;

  OkxSigner(ApiCredentials credentials) {
    if (credentials.passphrase() == null) {
      throw new IllegalArgumentException("OKX keys come with a passphrase");
    }
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    String timestamp = TIMESTAMP.format(at);
    String path =
        request.query().isEmpty()
            ? request.path()
            : request.path() + "?" + QueryString.encode(request.query());
    String body = request.body() == null ? "" : request.body();
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("OK-ACCESS-KEY", credentials.apiKey());
    headers.put("OK-ACCESS-TIMESTAMP", timestamp);
    headers.put("OK-ACCESS-PASSPHRASE", credentials.passphrase());
    headers.put("OK-ACCESS-SIGN", hmac(timestamp + request.method() + path + body));
    return request.with(request.query(), headers);
  }

  /** The login message of the private stream; unlike a request it counts time in seconds. */
  Map<String, String> login(Instant at) {
    String seconds = Long.toString(at.getEpochSecond());
    return Map.of(
        "apiKey", credentials.apiKey(),
        "passphrase", credentials.passphrase(),
        "timestamp", seconds,
        "sign", hmac(seconds + "GET/users/self/verify"));
  }

  String hmac(String payload) {
    return Hmac.sha256Base64(credentials.secretKey(), payload);
  }
}
