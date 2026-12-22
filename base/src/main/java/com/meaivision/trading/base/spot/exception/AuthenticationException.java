package com.meaivision.trading.base.spot.exception;

/** The keys, the signature or the permissions were refused; retrying will not help. */
public class AuthenticationException extends SpotException {
  public AuthenticationException(String message) {
    super(message);
  }

  public AuthenticationException(String message, Throwable cause) {
    super(message, cause);
  }
}
