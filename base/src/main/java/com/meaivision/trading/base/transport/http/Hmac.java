package com.meaivision.trading.base.transport.http;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The keyed hash exchanges sign requests with. */
public final class Hmac {

  private static final String SHA_256 = "HmacSHA256";

  private Hmac() {}

  /** HMAC SHA-256 of {@code payload} under {@code secret}, as lower case hexadecimal. */
  public static String sha256Hex(String secret, String payload) {
    try {
      Mac mac = Mac.getInstance(SHA_256);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), SHA_256));
      return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot sign with " + SHA_256, e);
    }
  }
}
