package com.meaivision.trading.base.transport.stream;

/** What an adapter does with a stream that keeps itself open. All calls come on one thread. */
public interface StreamListener {

  /**
   * A connection is open: subscribe or log in on it.
   *
   * @param again true after an earlier connection, when events may have been missed
   */
  void onConnected(StreamConnection connection, boolean again);

  void onMessage(String text);

  /** Whether {@link #onBinary} is read; a stream that sends it to anyone else is dropped. */
  default boolean readsBinary() {
    return false;
  }

  default void onBinary(byte[] data) {}

  void onDisconnected(String reason);

  /** A connection could not be opened, or a call of this listener threw. */
  void onFailure(Throwable failure);
}
