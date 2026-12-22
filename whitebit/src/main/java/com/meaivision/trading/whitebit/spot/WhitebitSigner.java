package com.meaivision.trading.whitebit.spot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.meaivision.trading.base.spot.model.ApiCredentials;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.Hmac;
import com.meaivision.trading.base.transport.http.RequestSigner;
import com.meaivision.trading.base.util.JsonUtils;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * WhiteBIT signs the body: the path and a number never used before go into it, and its Base64 form
 * travels, signed, in the headers.
 */
final class WhitebitSigner implements RequestSigner {

  private final ApiCredentials credentials;
  private final AtomicLong lastNonce = new AtomicLong();

  WhitebitSigner(ApiCredentials credentials) {
    this.credentials = credentials;
  }

  @Override
  public ApiRequest sign(ApiRequest request, Instant at) {
    ObjectNode body = (ObjectNode) JsonUtils.convertToJsonTree(request.body());
    body.put("request", request.path());
    body.put("nonce", nonce(at));
    // the number is checked against the time, so calls may arrive in any order
    body.put("nonceWindow", true);
    String json = JsonUtils.convertToJson(body);
    String payload = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    Map<String, String> headers = new LinkedHashMap<>(request.headers());
    headers.put("X-TXC-APIKEY", credentials.apiKey());
    headers.put("X-TXC-PAYLOAD", payload);
    headers.put("X-TXC-SIGNATURE", signature(payload));
    return new ApiRequest(
        request.method(),
        request.path(),
        request.query(),
        json,
        headers,
        request.signed(),
        request.weight());
  }

  String signature(String payload) {
    return Hmac.sha512Hex(credentials.secretKey(), payload);
  }

  private long nonce(Instant at) {
    return lastNonce.accumulateAndGet(at.toEpochMilli(), (last, now) -> Math.max(last + 1, now));
  }
}
