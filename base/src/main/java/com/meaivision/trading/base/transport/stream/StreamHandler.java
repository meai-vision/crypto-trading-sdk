package com.meaivision.trading.base.transport.stream;

/** What a connection reports. */
public interface StreamHandler {

  void onMessage(String text);

  /** A ping or pong arrived: the other side is there. */
  void onAlive();

  void onClosed(String reason);
}
