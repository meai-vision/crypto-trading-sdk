package com.meaivision.trading.base.transport.stream;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** {@link StreamConnector} on the JDK's WebSocket. */
public final class JdkStreamConnector implements StreamConnector {

  private final Supplier<URI> address;
  private final Duration connectTimeout;
  private final HttpClient client;

  public JdkStreamConnector(URI uri, Duration connectTimeout) {
    this(() -> uri, connectTimeout);
  }

  /** For an exchange that names a new address, with a fresh token, for every connection. */
  public JdkStreamConnector(Supplier<URI> address, Duration connectTimeout) {
    this.address = address;
    this.connectTimeout = connectTimeout;
    this.client = HttpClient.newHttpClient();
  }

  @Override
  public StreamConnection connect(StreamHandler handler) {
    URI uri = address.get();
    try {
      WebSocket socket =
          client
              .newWebSocketBuilder()
              .connectTimeout(connectTimeout)
              .buildAsync(uri, listenerOf(handler))
              .join();
      return connectionOf(socket);
    } catch (CompletionException e) {
      // the address may carry a token, so only the host is named
      throw new ExchangeUnavailableException("Cannot open a stream to " + uri.getHost(), e);
    }
  }

  private static StreamConnection connectionOf(WebSocket socket) {
    return new StreamConnection() {
      private CompletableFuture<?> sent = CompletableFuture.completedFuture(null);

      // the JDK allows one send at a time
      @Override
      public synchronized void send(String text) {
        sent = sent.thenCompose(ignored -> socket.sendText(text, true));
      }

      @Override
      public synchronized void ping() {
        sent = sent.thenCompose(ignored -> socket.sendPing(ByteBuffer.allocate(0)));
      }

      @Override
      public void close() {
        socket.abort();
      }
    };
  }

  private static WebSocket.Listener listenerOf(StreamHandler handler) {
    return new WebSocket.Listener() {
      private final StringBuilder text = new StringBuilder();
      private final ByteArrayOutputStream binary = new ByteArrayOutputStream();

      @Override
      public CompletionStage<?> onText(WebSocket socket, CharSequence part, boolean last) {
        text.append(part);
        if (last) {
          handler.onMessage(text.toString());
          text.setLength(0);
        }
        socket.request(1);
        return null;
      }

      @Override
      public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) {
        byte[] part = new byte[data.remaining()];
        data.get(part);
        binary.writeBytes(part);
        if (last) {
          handler.onBinary(binary.toByteArray());
          binary.reset();
        }
        socket.request(1);
        return null;
      }

      @Override
      public CompletionStage<?> onPing(WebSocket socket, ByteBuffer message) {
        handler.onAlive();
        socket.request(1);
        return null;
      }

      @Override
      public CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
        handler.onAlive();
        socket.request(1);
        return null;
      }

      @Override
      public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
        handler.onClosed("closed by the exchange: " + status + " " + reason);
        return null;
      }

      @Override
      public void onError(WebSocket socket, Throwable error) {
        handler.onClosed("error: " + error.getClass().getSimpleName());
      }
    };
  }
}
