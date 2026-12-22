package com.meaivision.trading.base.spot.model;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The caller's own name of an order. It is how an order is found again when the answer to a request
 * was lost, so every order placed through the SDK has one.
 *
 * <p>Orders read from an exchange may carry any text (placed by hand, or by another program). Only
 * ids of the {@linkplain #isPortable() portable form}, which every supported exchange accepts, can
 * be used to place an order.
 */
public record ClientOrderId(String value) {

  /** Letters and digits, at most 28: the strictest of the exchanges' limits. */
  private static final Pattern PORTABLE = Pattern.compile("[A-Za-z0-9]{1,28}");

  private static final int MAX_LENGTH = 28;

  public ClientOrderId {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("A client order id must not be blank");
    }
  }

  public static ClientOrderId random() {
    return new ClientOrderId(
        UUID.randomUUID().toString().replace("-", "").substring(0, MAX_LENGTH));
  }

  public boolean isPortable() {
    return PORTABLE.matcher(value).matches();
  }

  @Override
  public String toString() {
    return value;
  }
}
