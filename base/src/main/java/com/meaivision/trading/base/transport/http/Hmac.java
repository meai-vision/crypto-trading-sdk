package com.meaivision.trading.base.transport.http;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The keyed hash exchanges sign requests with. */
public final class Hmac {

  private static final String SHA_256 = "HmacSHA256";
  private static final String SHA_512 = "HmacSHA512";

  private Hmac() {}

  /** HMAC SHA-256 of {@code payload} under {@code secret}, as lower case hexadecimal. */
  public static String sha256Hex(String secret, String payload) {
    return HexFormat.of().formatHex(sha256(secret, payload));
  }

  /** The same hash, as Base64. */
  public static String sha256Base64(String secret, String payload) {
    return Base64.getEncoder().encodeToString(sha256(secret, payload));
  }

  /** HMAC SHA-512 of {@code payload} under {@code secret}, as lower case hexadecimal. */
  public static String sha512Hex(String secret, String payload) {
    return HexFormat.of().formatHex(keyed(SHA_512, secret, payload));
  }

  private static byte[] sha256(String secret, String payload) {
    return keyed(SHA_256, secret, payload);
  }

  private static byte[] keyed(String algorithm, String secret, String payload) {
    try {
      Mac mac = Mac.getInstance(algorithm);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm));
      return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot sign with " + algorithm, e);
    }
  }
}
