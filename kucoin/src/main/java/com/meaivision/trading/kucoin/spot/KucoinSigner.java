package com.meaivision.trading.kucoin.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.QueryString;
import com.meaivision.trading.base.transport.http.RequestSigner;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** KuCoin's signature over time stamp, method, path with query and body; keys of version 3. */
final class KucoinSigner implements RequestSigner {

  private final ApiCredentials credentials;

  KucoinSigner(ApiCredentials credentials) {
    if (credentials.passphrase() == null) {
      throw new IllegalArgumentException("KuCoin keys come with a passphrase");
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
    headers.put("KC-API-KEY", credentials.apiKey());
    headers.put("KC-API-TIMESTAMP", timestamp);
    // since version 2 the passphrase itself never travels
    headers.put("KC-API-PASSPHRASE", hmac(credentials.passphrase()));
    headers.put("KC-API-KEY-VERSION", "3");
    headers.put("KC-API-SIGN", hmac(timestamp + request.method() + path + body));
    return request.with(request.query(), headers);
  }

  String hmac(String payload) {
    return Hmac.sha256Base64(credentials.secretKey(), payload);
  }
}
