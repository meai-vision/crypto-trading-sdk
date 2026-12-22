package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamHandler;

/** A real stream whose latest connection a test can break. */
final class InterruptibleConnector implements StreamConnector {

  private final StreamConnector real;
  private volatile Line latest;

  InterruptibleConnector(StreamConnector real) {
    this.real = real;
  }

  @Override
  public StreamConnection connect(StreamHandler handler) {
    Line line = new Line(handler);
    line.connection = real.connect(line);
    latest = line;
    return line.connection;
  }

  /** The socket breaks and says so. */
  void cut() {
    latest.connection.close();
    latest.handler.onClosed("cut by the test");
  }

  /** The socket stays open and nothing more arrives, the failure only a timeout can find. */
  void mute() {
    latest.muted = true;
  }

  private static final class Line implements StreamHandler {

    private final StreamHandler handler;
    private StreamConnection connection;
    private volatile boolean muted;

    private Line(StreamHandler handler) {
      this.handler = handler;
    }

    @Override
    public void onMessage(String text) {
      if (!muted) {
        handler.onMessage(text);
      }
    }

    @Override
    public void onAlive() {
      if (!muted) {
        handler.onAlive();
      }
    }

    @Override
    public void onClosed(String reason) {
      if (!muted) {
        handler.onClosed(reason);
      }
    }
  }
}
