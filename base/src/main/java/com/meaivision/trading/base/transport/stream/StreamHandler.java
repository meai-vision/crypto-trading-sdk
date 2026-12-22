package com.meaivision.trading.base.transport.stream;

/** What a connection reports. */
public interface StreamHandler {

  void onMessage(String text);

  /** A binary message. A handler that reads none gives the connection up rather than drop it. */
  default void onBinary(byte[] data) {
    onClosed("binary frames are not supported");
  }

  /** A ping or pong arrived: the other side is there. */
  void onAlive();

  void onClosed(String reason);
}
