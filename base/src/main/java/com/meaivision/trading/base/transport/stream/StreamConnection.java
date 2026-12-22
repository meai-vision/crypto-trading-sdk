package com.meaivision.trading.base.transport.stream;

/** An open WebSocket. */
public interface StreamConnection {

  void send(String text);

  /** Asks the other side to answer, to tell a quiet connection from a dead one. */
  void ping();

  void close();
}
