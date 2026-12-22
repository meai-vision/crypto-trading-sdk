package com.meaivision.trading.base.transport.stream;

public interface StreamConnector {

  /** Blocks until the connection is open; throws if it cannot be opened. */
  StreamConnection connect(StreamHandler handler);
}
